package dev.phoneagent.collab

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Crash-safe JSON store for coordinated tasks, inbound ids, and a raw
 * outbox used to replay after reconnect.
 */
class TaskStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private var tasks = LinkedHashMap<String, CoordinatedTask>()
    private var seen = LinkedHashSet<String>()
    private var outbox = ArrayList<String>()
    private var reviews = LinkedHashMap<String, DelegationLedger.Review>()
    private var loaded = false

    fun get(id: String): CoordinatedTask? = synchronized(lock) {
        ensureLoaded(); tasks[id]
    }

    fun all(): List<CoordinatedTask> = synchronized(lock) {
        ensureLoaded(); tasks.values.toList()
    }

    fun open(): List<CoordinatedTask> = all().filter { it.isOpen() }

    fun upsert(task: CoordinatedTask) = synchronized(lock) {
        ensureLoaded()
        tasks[task.id] = task
        persist()
    }

    fun markSeen(id: String) = synchronized(lock) {
        ensureLoaded()
        seen.add(id)
        while (seen.size > 2_000) {
            val first = seen.first()
            seen.remove(first)
        }
        persist()
    }

    fun seenIds(): Set<String> = synchronized(lock) {
        ensureLoaded(); seen.toSet()
    }

    fun enqueueOutbox(raw: String) = synchronized(lock) {
        ensureLoaded()
        outbox.add(raw)
        persist()
    }

    fun drainOutbox(): List<String> = synchronized(lock) {
        ensureLoaded()
        val copy = outbox.toList()
        outbox.clear()
        persist()
        copy
    }

    fun peekOutbox(): List<String> = synchronized(lock) {
        ensureLoaded(); outbox.toList()
    }

    fun seedReviews(): List<DelegationLedger.Review> = synchronized(lock) {
        ensureLoaded(); reviews.values.toList()
    }

    fun putReview(review: DelegationLedger.Review) = synchronized(lock) {
        ensureLoaded()
        reviews[review.id] = review
        persist()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        val root = json.parseToJsonElement(file.readText()).jsonObject
        root["tasks"]?.jsonArray?.forEach { el ->
            parseTask(el.jsonObject)?.let { tasks[it.id] = it }
        }
        root["seen"]?.jsonArray?.forEach { seen.add(it.jsonPrimitive.content) }
        root["outbox"]?.jsonArray?.forEach { outbox.add(it.jsonPrimitive.content) }
        root["reviews"]?.jsonArray?.forEach { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val state = o["state"]?.jsonPrimitive?.contentOrNull
                ?.let { runCatching { ReviewState.valueOf(it) }.getOrNull() }
                ?: ReviewState.REQUESTED
            reviews[id] = DelegationLedger.Review(
                id = id,
                subject = o["subject"]?.jsonPrimitive?.contentOrNull ?: "",
                state = state,
                updatedAtMs = o["updatedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    }

    private fun persist() {
        file.parentFile?.mkdirs()
        val body = buildJsonObject {
            put(
                "tasks",
                buildJsonArray {
                    tasks.values.forEach { t -> add(taskJson(t)) }
                },
            )
            put("seen", buildJsonArray { seen.forEach { add(JsonPrimitive(it)) } })
            put("outbox", buildJsonArray { outbox.forEach { add(JsonPrimitive(it)) } })
            put(
                "reviews",
                buildJsonArray {
                    reviews.values.forEach { r ->
                        add(
                            buildJsonObject {
                                put("id", r.id)
                                put("subject", r.subject)
                                put("state", r.state.name)
                                put("updatedAtMs", r.updatedAtMs)
                            },
                        )
                    }
                },
            )
        }.toString()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(body)
        if (file.exists()) file.delete()
        tmp.renameTo(file)
    }

    private fun taskJson(t: CoordinatedTask): JsonObject = buildJsonObject {
        put("id", t.id)
        put("originDeviceId", t.originDeviceId)
        put("assigneeDeviceId", t.assigneeDeviceId)
        put("title", t.title)
        put("status", t.status.name)
        put("verification", t.verification ?: "")
        put("createdAtMs", t.createdAtMs)
        put("updatedAtMs", t.updatedAtMs)
        t.jointId?.let { put("jointId", it) }
        t.reviewId?.let { put("reviewId", it) }
        put("evidence", buildJsonArray { t.evidence.forEach { add(JsonPrimitive(it)) } })
        put(
            "history",
            buildJsonArray {
                t.history.forEach { e ->
                    add(
                        buildJsonObject {
                            put("atMs", e.atMs)
                            put("status", e.status.name)
                            put("note", e.note)
                        },
                    )
                }
            },
        )
    }

    private fun parseTask(o: JsonObject): CoordinatedTask? {
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val status = o["status"]?.jsonPrimitive?.contentOrNull
            ?.let { runCatching { TaskStatus.valueOf(it) }.getOrNull() }
            ?: TaskStatus.CREATED
        val history = o["history"]?.jsonArray?.mapNotNull { el ->
            val h = el.jsonObject
            val st = h["status"]?.jsonPrimitive?.contentOrNull
                ?.let { runCatching { TaskStatus.valueOf(it) }.getOrNull() }
                ?: return@mapNotNull null
            TaskEvent(
                atMs = h["atMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                status = st,
                note = h["note"]?.jsonPrimitive?.contentOrNull ?: "",
            )
        } ?: emptyList()
        val evidence = o["evidence"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        return CoordinatedTask(
            id = id,
            originDeviceId = o["originDeviceId"]?.jsonPrimitive?.contentOrNull ?: "",
            assigneeDeviceId = o["assigneeDeviceId"]?.jsonPrimitive?.contentOrNull ?: "",
            title = o["title"]?.jsonPrimitive?.contentOrNull ?: "",
            status = status,
            history = history,
            evidence = evidence,
            verification = o["verification"]?.jsonPrimitive?.contentOrNull?.ifBlank { null },
            createdAtMs = o["createdAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            updatedAtMs = o["updatedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            jointId = o["jointId"]?.jsonPrimitive?.contentOrNull,
            reviewId = o["reviewId"]?.jsonPrimitive?.contentOrNull,
        )
    }
}
