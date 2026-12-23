package dev.phoneagent.tools

import android.Manifest
import android.provider.AlarmClock
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SmsManager
import dev.phoneagent.actions.AppLauncher

/**
 * Tier-1 native tools for Android: run WITHOUT the Accessibility service through
 * OS APIs (ContactsContract, SmsManager), package resolution (AppLauncher) and
 * explicit intents (AlarmClock, smsto:, wa.me). Registered by AgentRuntime into
 * the shared [ToolRegistry]; the model sees their schemas in the prompt's
 * NATIVE TOOLS section.
 *
 * Honest verify semantics (carried in Success.data):
 *  - `handedOff = true` — another app opened; the loop re-observes and verifies.
 *  - no `handedOff` — the OS call completed in-process (silent SMS, alarm intent);
 *    there is nothing on a screen to verify, and the summary says so.
 */

/** One lookup row: display name, raw number, canonical form (Ambiguous candidate id). */
internal data class ContactMatch(val name: String, val rawNumber: String, val normalized: String)

/** Canonical phone form: digits, leading `+` preserved — used as candidate ids. */
private fun normalizeNumber(raw: String): String {
    val trimmed = raw.trim()
    val digits = trimmed.filter { it.isDigit() }
    return if (trimmed.startsWith("+")) "+$digits" else digits
}

/** A recipient is a number when it has no letters and at least 6 digits. */
private fun looksLikeNumber(raw: String): Boolean {
    val t = raw.trim()
    if (t.isEmpty() || t.any { it.isLetter() }) return false
    return t.count { it.isDigit() } >= 6
}

private fun Context.hasPermission(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

/** How many candidates an Ambiguous result may carry (dialog + chat stay usable). */
private const val CHOICE_LIMIT = 8

/**
 * Contact lookup by name OR number fragment. Deduped by normalized number so
 * duplicate rows for one number collapse while one person with two numbers
 * stays two dialable candidates. Sorted by name for a stable chooser order.
 */
private fun lookupContacts(context: Context, query: String): List<ContactMatch> {
    val byNumber = LinkedHashMap<String, ContactMatch>()
    for (row in NativeLookups.contacts(context)) {
        if (!row.name.contains(query, ignoreCase = true) &&
            !row.rawNumber.contains(query, ignoreCase = true)
        ) {
            continue
        }
        if (row.normalized !in byNumber) byNumber[row.normalized] = row
    }
    return byNumber.values.sortedBy { it.name.lowercase() }
}

/** Every phone row, or null when the provider cannot be read (never cached). */
private fun queryAllContacts(context: Context): List<ContactMatch>? {
    val projection = arrayOf(
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
    )
    val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
    return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        if (nameIndex < 0 || numberIndex < 0) return null
        val rows = ArrayList<ContactMatch>(cursor.count)
        while (cursor.moveToNext()) {
            val name = cursor.getString(nameIndex) ?: continue
            val raw = cursor.getString(numberIndex) ?: continue
            val normalized = normalizeNumber(raw)
            if (normalized.isNotEmpty()) rows.add(ContactMatch(name, raw, normalized))
        }
        rows
    }
}

/**
 * Process-wide contacts snapshot. A ContentObserver invalidates it and reloads in
 * the background. Without a registered observer nothing is cached, so a changed
 * number is never served stale; permission is re-checked on every read.
 */
internal object NativeLookups {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var observing = false

    private val cache = LookupCache { appContext?.let(::queryAllContacts) }

    private fun contactsSnapshot(context: Context): List<ContactMatch>? {
        val app = context.applicationContext
        appContext = app
        if (!app.hasPermission(Manifest.permission.READ_CONTACTS)) {
            cache.invalidate()
            return null
        }
        if (!observe(app)) return runCatching { queryAllContacts(app) }.getOrNull()
        return cache.get()
    }

    fun contacts(context: Context): List<ContactMatch> = contactsSnapshot(context).orEmpty()

    @Synchronized
    private fun observe(app: Context): Boolean {
        if (observing) return true
        observing = runCatching {
            app.contentResolver.registerContentObserver(
                ContactsContract.AUTHORITY_URI,
                true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        cache.invalidate()
                        warm(app)
                    }
                },
            )
        }.isSuccess
        return observing
    }

    /** Populate both lookup caches off the main thread. */
    fun warm(context: Context) {
        val app = context.applicationContext
        io.launch {
            runCatching { AppLauncher(app).installedApps() }
            runCatching { contactsSnapshot(app) }
        }
    }
}

/** Ambiguous result over contact matches; notes truncation when the list is capped. */
private fun contactAmbiguous(prompt: String, matches: List<ContactMatch>): ToolResult.Ambiguous {
    val shown = matches.take(CHOICE_LIMIT)
    val fullPrompt = if (matches.size > shown.size) {
        "$prompt (showing ${shown.size} of ${matches.size} — be more specific if yours isn't listed)"
    } else {
        prompt
    }
    return ToolResult.Ambiguous(
        prompt = fullPrompt,
        candidates = shown.map {
            ToolCandidate(id = it.normalized, displayLabel = it.name, secondaryDetail = it.rawNumber)
        },
    )
}

/** Two-outcome recipient resolution: a dialable number, or a result to return early. */
private sealed interface RecipientResolution {
    data class Resolved(val number: String) : RecipientResolution
    data class Refused(val result: ToolResult) : RecipientResolution
}

/**
 * selected_candidate_id (human picked from Ambiguous) wins, then a number-looking
 * recipient dials directly, then a name is looked up in the contacts provider.
 */
private fun resolveRecipient(
    context: Context,
    args: Map<String, Any?>,
    askPrompt: String,
): RecipientResolution {
    (args["selected_candidate_id"] as? String)?.let {
        return RecipientResolution.Resolved(it)
    }
    val recipient = (args["recipient"] as? String)?.trim().orEmpty()
    if (recipient.isEmpty()) {
        return RecipientResolution.Refused(
            ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS, "recipient must not be blank.", recoverable = false,
            ),
        )
    }
    if (looksLikeNumber(recipient)) return RecipientResolution.Resolved(normalizeNumber(recipient))
    val matches = lookupContacts(context, recipient)
    return when {
        matches.isEmpty() -> RecipientResolution.Refused(
            ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS,
                "No contact matches \"$recipient\".",
                recoverable = true,
            ),
        )
        matches.size == 1 -> RecipientResolution.Resolved(matches[0].normalized)
        else -> RecipientResolution.Refused(contactAmbiguous(askPrompt, matches))
    }
}

/**
 * search_contacts — read-only lookup; the only tool with no side effect.
 * Ambiguous ids are normalized numbers so a chosen candidate can be re-resolved.
 */
class SearchContactsTool(private val context: Context) : NativeTool {

    override val spec = ToolSpec(
        name = "search_contacts",
        description = "Look up a contact's phone number by name (no screen needed).",
        parametersSchema = """{"type":"object","properties":{"query":{"type":"string","description":"contact name or number fragment"}},"required":["query"]}""",
        requiredParams = listOf("query"),
        requiredPermissions = listOf("READ_CONTACTS"),
        sideEffect = false,
    )

    override suspend fun preflight(args: Map<String, Any?>): ToolResult? {
        if (!context.hasPermission(Manifest.permission.READ_CONTACTS)) {
            return ToolResult.PreconditionFailed(
                ToolCodes.PERMISSION_DENIED,
                "READ_CONTACTS is not granted — allow Contacts access in system settings to look up numbers.",
                recoverable = true,
            )
        }
        return null
    }

    override suspend fun invoke(args: Map<String, Any?>): ToolResult {
        val query = (args["query"] as? String)?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS, "query must not be blank.", recoverable = false,
            )
        }
        val matches = lookupContacts(context, query)
        // Human picked from the Ambiguous dialog: the id IS the normalized number.
        (args["selected_candidate_id"] as? String)?.let { selected ->
            val picked = matches.firstOrNull { it.normalized == selected }
                ?: return ToolResult.PreconditionFailed(
                    ToolCodes.INVALID_ARGUMENTS,
                    "The selected contact is no longer in the list — search again.",
                    recoverable = true,
                )
            return ToolResult.Success(
                data = mapOf("name" to picked.name, "number" to picked.rawNumber),
                summary = "Found ${picked.name} — ${picked.rawNumber}",
            )
        }
        return when {
            matches.isEmpty() -> ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS,
                "No contact matches \"$query\".",
                recoverable = true,
            )
            matches.size == 1 -> {
                val only = matches[0]
                ToolResult.Success(
                    data = mapOf("name" to only.name, "number" to only.rawNumber),
                    summary = "Found ${only.name} — ${only.rawNumber}",
                )
            }
            else -> contactAmbiguous("Which contact did you mean?", matches)
        }
    }
}

/**
 * send_sms — silent SmsManager send when SEND_SMS is granted (multipart split by
 * the OS), otherwise an ACTION_SENDTO handoff with the message prefilled. The
 * handoff Success carries handedOff=true so the loop re-observes and verifies;
 * the silent Success does not — there is no screen to verify.
 */
class SendSmsTool(private val context: Context) : NativeTool {

    override val spec = ToolSpec(
        name = "send_sms",
        description = "Send an SMS to a phone number or contact name (uses the SMS API when granted; otherwise opens the SMS app prefilled for the user to confirm).",
        parametersSchema = """{"type":"object","properties":{"recipient":{"type":"string","description":"contact name or phone number"},"message":{"type":"string"}},"required":["recipient","message"]}""",
        requiredParams = listOf("recipient", "message"),
        requiredPermissions = listOf("SEND_SMS", "READ_CONTACTS"),
        sideEffect = true,
    )

    override suspend fun preflight(args: Map<String, Any?>): ToolResult? {
        val recipient = (args["recipient"] as? String)?.trim().orEmpty()
        // Numbers dial directly; a NAME needs the contacts provider.
        if (recipient.isNotEmpty() && !looksLikeNumber(recipient) &&
            !context.hasPermission(Manifest.permission.READ_CONTACTS)
        ) {
            return ToolResult.PreconditionFailed(
                ToolCodes.PERMISSION_DENIED,
                "READ_CONTACTS is not granted — allow Contacts access to resolve \"$recipient\" by name (or send to a phone number instead).",
                recoverable = true,
            )
        }
        return null
    }

    override suspend fun invoke(args: Map<String, Any?>): ToolResult {
        val message = (args["message"] as? String) ?: ""
        val number = when (
            val resolution = resolveRecipient(context, args, "Which contact should get the message?")
        ) {
            is RecipientResolution.Resolved -> resolution.number
            is RecipientResolution.Refused -> return resolution.result
        }
        return if (context.hasPermission(Manifest.permission.SEND_SMS)) {
            sendSilently(number, message)
        } else {
            handoffSmsApp(number, message)
        }
    }

    @Suppress("DEPRECATION")
    private fun sendSilently(number: String, message: String): ToolResult = try {
        val sms = SmsManager.getDefault()
        val parts = sms.divideMessage(message)
        if (parts.size > 1) {
            sms.sendMultipartTextMessage(number, null, parts, null, null)
        } else {
            sms.sendTextMessage(number, null, message, null, null)
        }
        ToolResult.Success(
            data = mapOf("number" to number, "parts" to parts.size),
            summary = "SMS submitted to $number (${parts.size} part${if (parts.size == 1) "" else "s"}) — handed to the carrier, not yet verified.",
        )
    } catch (e: SecurityException) {
        ToolResult.PreconditionFailed(
            ToolCodes.PERMISSION_DENIED,
            "SEND_SMS was revoked before send: ${e.message}",
            recoverable = true,
        )
    }

    private fun handoffSmsApp(number: String, message: String): ToolResult {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ToolResult.Success(
                data = mapOf("handedOff" to true, "number" to number),
                summary = "SMS app opened with the message prefilled for $number — the user must tap send.",
            )
        } catch (e: ActivityNotFoundException) {
            ToolResult.PreconditionFailed(
                ToolCodes.UNSUPPORTED_ACTION,
                "No SMS app on this device can handle smsto:.",
                recoverable = false,
            )
        } catch (e: SecurityException) {
            ToolResult.PreconditionFailed(
                ToolCodes.PERMISSION_DENIED,
                "Could not open the SMS app: ${e.message}",
                recoverable = true,
            )
        }
    }
}

/**
 * send_whatsapp — wa.me deep link with the message prefilled; NEVER sends by
 * itself (handedOff=true, summary says the user must tap send). WhatsApp login
 * state is not detectable from outside the app, so NOT_LOGGED_IN is never emitted.
 */
class SendWhatsAppTool(private val context: Context) : NativeTool {

    override val spec = ToolSpec(
        name = "send_whatsapp",
        description = "Open a WhatsApp chat with a prefilled message (never sends by itself — the user confirms in WhatsApp).",
        parametersSchema = """{"type":"object","properties":{"recipient":{"type":"string","description":"contact name or phone number"},"message":{"type":"string"}},"required":["recipient","message"]}""",
        requiredParams = listOf("recipient", "message"),
        requiredPermissions = listOf("READ_CONTACTS"),
        requiredCapabilities = listOf("whatsapp-installed"),
        sideEffect = true,
    )

    private fun installedPackage(): String? =
        listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        }

    override suspend fun preflight(args: Map<String, Any?>): ToolResult? {
        if (installedPackage() == null) {
            return ToolResult.PreconditionFailed(
                ToolCodes.APP_NOT_INSTALLED,
                "WhatsApp is not installed on this device.",
                recoverable = true,
            )
        }
        val recipient = (args["recipient"] as? String)?.trim().orEmpty()
        if (recipient.isNotEmpty() && !looksLikeNumber(recipient) &&
            !context.hasPermission(Manifest.permission.READ_CONTACTS)
        ) {
            return ToolResult.PreconditionFailed(
                ToolCodes.PERMISSION_DENIED,
                "READ_CONTACTS is not granted — allow Contacts access to resolve \"$recipient\" by name (or use a phone number).",
                recoverable = true,
            )
        }
        return null
    }

    override suspend fun invoke(args: Map<String, Any?>): ToolResult {
        val pkg = installedPackage() ?: return ToolResult.PreconditionFailed(
            ToolCodes.APP_NOT_INSTALLED,
            "WhatsApp is not installed on this device.",
            recoverable = true,
        )
        val recipient = (args["recipient"] as? String)?.trim().orEmpty()
        val message = (args["message"] as? String) ?: ""
        val number = when (
            val resolution = resolveRecipient(context, args, "Which contact should get the message?")
        ) {
            is RecipientResolution.Resolved -> resolution.number
            is RecipientResolution.Refused -> return resolution.result
        }
        // wa.me wants bare digits: no plus, no formatting.
        val digits = number.filter { it.isDigit() }
        if (digits.length < 6) {
            return ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS,
                "\"$recipient\" does not resolve to a usable phone number.",
                recoverable = true,
            )
        }
        val url = "https://wa.me/$digits?text=${Uri.encode(message)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ToolResult.Success(
                data = mapOf("handedOff" to true, "number" to number, "package" to pkg),
                summary = "WhatsApp opened a chat with $number — message prefilled; the user must tap send.",
            )
        } catch (e: ActivityNotFoundException) {
            ToolResult.PreconditionFailed(
                ToolCodes.APP_NOT_INSTALLED,
                "WhatsApp could not be opened (removed or unable to handle the link).",
                recoverable = false,
            )
        }
    }
}

/**
 * open_app — resolves through [AppLauncher] (exact package, exact label, unique
 * prefix/contains) and launches. Ambiguous candidates carry the app LABEL as id
 * so the re-invoke resolves it exactly. NotFound is a precondition failure, not
 * a Tier-3 fallback: the Accessibility loop could not launch it either.
 */
class OpenAppTool(context: Context) : NativeTool {

    private val launcher = AppLauncher(context)

    override val spec = ToolSpec(
        name = "open_app",
        description = "Launch an installed app by package name or label (no screen needed).",
        parametersSchema = """{"type":"object","properties":{"app":{"type":"string","description":"app label or package id"}},"required":["app"]}""",
        requiredParams = listOf("app"),
        sideEffect = true,
    )

    override suspend fun invoke(args: Map<String, Any?>): ToolResult {
        val target = (args["app"] as? String)?.trim().orEmpty()
        if (target.isEmpty()) {
            return ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS, "app must not be blank.", recoverable = false,
            )
        }
        // Human picked from Ambiguous: the candidate id IS the app label.
        val query = (args["selected_candidate_id"] as? String) ?: target
        return when (val resolution = launcher.resolve(query)) {
            is AppLauncher.Resolution.Found -> {
                if (launcher.launch(resolution.packageName)) {
                    ToolResult.Success(
                        data = mapOf(
                            "handedOff" to true,
                            "package" to resolution.packageName,
                            "label" to resolution.label,
                        ),
                        summary = "Launched ${resolution.label} (${resolution.packageName}).",
                    )
                } else {
                    ToolResult.PreconditionFailed(
                        ToolCodes.UNSUPPORTED_ACTION,
                        "Found ${resolution.label} but could not launch it.",
                        recoverable = false,
                    )
                }
            }
            is AppLauncher.Resolution.Ambiguous -> ToolResult.Ambiguous(
                prompt = "Which app did you mean?",
                candidates = resolution.candidates.map { label ->
                    ToolCandidate(id = label, displayLabel = label)
                },
            )
            AppLauncher.Resolution.NotFound -> ToolResult.PreconditionFailed(
                ToolCodes.APP_NOT_INSTALLED,
                "No launchable app matches \"$query\".",
                recoverable = false,
            )
        }
    }
}

/**
 * set_alarm — AlarmClock intent with EXTRA_SKIP_UI (a hint: OEMs may still show
 * the Clock). The Success summary says "not yet verified" and carries no
 * handedOff: an intent dispatch is not proof the alarm exists. When no alarm app
 * handles ACTION_SET_ALARM the tool declines to Tier 3 so the failure surfaces
 * through the normal guarded path.
 */
class SetAlarmTool(private val context: Context) : NativeTool {

    override val spec = ToolSpec(
        name = "set_alarm",
        description = "Set an alarm via the system clock intent (skips the clock UI when supported).",
        parametersSchema = """{"type":"object","properties":{"hour":{"type":"integer","description":"0-23, 16 = 4 PM"},"minute":{"type":"integer"},"label":{"type":"string"}},"required":["hour","minute"]}""",
        requiredParams = listOf("hour", "minute"),
        sideEffect = true,
    )

    override suspend fun invoke(args: Map<String, Any?>): ToolResult {
        val hour = (args["hour"] as? Number)?.toInt()
        val minute = (args["minute"] as? Number)?.toInt()
        if (hour == null || minute == null || hour !in 0..23 || minute !in 0..59) {
            return ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS,
                "hour must be 0-23 and minute 0-59 (got $hour:$minute).",
                recoverable = false,
            )
        }
        val label = (args["label"] as? String)?.trim().orEmpty()
        if (Intent(AlarmClock.ACTION_SET_ALARM).resolveActivity(context.packageManager) == null) {
            return ToolResult.FallbackRequired("No alarm app on this device handles ACTION_SET_ALARM.")
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ToolResult.Success(
                data = mapOf("hour" to hour, "minute" to minute, "label" to label),
                summary = "Alarm intent sent for %02d:%02d (not yet verified).".format(hour, minute),
            )
        } catch (e: ActivityNotFoundException) {
            ToolResult.FallbackRequired("The alarm app disappeared while sending the intent.")
        } catch (e: SecurityException) {
            ToolResult.PreconditionFailed(
                ToolCodes.UNSUPPORTED_ACTION,
                "Alarm intent refused: ${e.message}",
                recoverable = false,
            )
        }
    }
}
