package dev.phoneagent.ui.companion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phoneagent.agent.VoicePhase
import dev.phoneagent.data.ProviderProfile
import dev.phoneagent.ui.components.CradelOrb
import dev.phoneagent.ui.theme.Cradel

/**
 * Home header: the circular settings button. The voice orb appears only while voice is
 * in use, and the status strip with STOP only while a task runs.
 */
@Composable
fun CompanionHeader(
    voicePhase: VoicePhase,
    voiceRms: Float,
    activeTask: String?,
    activeStatus: String,
    onStopTask: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp)) {
        Box(Modifier.fillMaxWidth()) {
            if (voicePhase != VoicePhase.IDLE) {
                CradelOrb(
                    modifier = Modifier.size(48.dp).align(Alignment.Center),
                    size = 48.dp,
                    phase = voicePhase,
                    level = voiceRms,
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.align(Alignment.CenterEnd).size(40.dp).clip(CircleShape)
                    .border(1.dp, Home.Hairline, CircleShape),
            ) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Home.Text, modifier = Modifier.size(20.dp))
            }
        }
        AnimatedVisibility(
            visible = activeTask != null,
            enter = fadeIn(tween(220)) + expandVertically(),
            exit = fadeOut(tween(160)) + shrinkVertically(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Home.Surface)
                    .border(1.dp, Home.Hairline, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Home.Live))
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(activeStatus.replaceFirstChar { it.uppercase() }, color = Home.Muted, fontSize = 11.sp)
                    Text(activeTask.orEmpty(), color = Home.Text, fontSize = 13.sp, maxLines = 1)
                }
                IconButton(onClick = onStopTask, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop task", tint = Cradel.Danger)
                }
            }
        }
    }
}

/** "Groq · gpt-oss-120b" for a hosted model, "Local" for an on-device endpoint. */
fun modelPillLabel(profile: ProviderProfile): String {
    if (profile.kind == ProviderProfile.Kind.LOCAL) return "Local"
    val url = profile.baseUrl.lowercase()
    val provider = when {
        "groq.com" in url -> "Groq"
        "openrouter.ai" in url -> "OpenRouter"
        "googleapis.com" in url -> "Gemini"
        "openai.com" in url -> "OpenAI"
        else -> profile.label
    }
    return "$provider · ${profile.modelName.substringAfterLast('/')}"
}

/** Model pill, the mic / input / send-or-stop capsule, and the readiness footer. */
@Composable
fun CompanionComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onVoice: () -> Unit,
    onStop: () -> Unit,
    busy: Boolean,
    running: Boolean,
    listening: Boolean,
    modelLabel: String,
    ready: Boolean,
    onModelClick: () -> Unit,
    /** Null when everything is granted; otherwise the warning to show. */
    warning: String?,
    onWarningClick: () -> Unit,
    focusRequester: FocusRequester,
) {
    val canSend = value.isNotBlank() && !busy
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    // Text set from outside (a chip, or cleared after send) puts the cursor at the end.
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))

    Column(
        Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.clip(CircleShape)
                .background(Home.Surface)
                .border(1.dp, Home.Hairline, CircleShape)
                .clickable(onClick = onModelClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (ready) Home.Live else Home.Warn))
            Text(
                modelLabel,
                color = Home.Text,
                fontFamily = Home.Font,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp, end = 4.dp).weight(1f, fill = false),
            )
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Change model", tint = Home.Muted, modifier = Modifier.size(16.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp)
                .clip(RoundedCornerShape(30.dp))
                .background(Home.Surface)
                .border(1.dp, if (listening) Home.Text else Home.Hairline, RoundedCornerShape(30.dp))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundButton(onClick = onVoice, filled = listening) {
                Icon(Icons.Filled.Mic, contentDescription = "Speak", tint = if (listening) Color.Black else Home.Text)
            }
            val style = TextStyle(
                color = Home.Text,
                fontFamily = Home.Font,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
            BasicTextField(
                value = field,
                onValueChange = {
                    field = it
                    if (it.text != value) onValueChange(it.text)
                },
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp).focusRequester(focusRequester),
                textStyle = style,
                cursorBrush = SolidColor(Home.Text),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                decorationBox = { input ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (value.isEmpty()) {
                            Text(
                                if (listening) "Listening…" else "Talk or type a command...",
                                style = style.copy(color = Home.Muted),
                            )
                        }
                        input()
                    }
                },
            )
            if (running) {
                RoundButton(onClick = onStop, filled = true) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = Color.Black)
                }
            } else {
                RoundButton(onClick = onSend, filled = canSend, enabled = canSend) {
                    Icon(
                        Icons.Filled.ArrowUpward,
                        contentDescription = "Send",
                        tint = if (canSend) Color.Black else Home.Muted,
                    )
                }
            }
        }
        Row(
            Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp))
                .clickable(enabled = warning != null, onClick = onWarningClick)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (warning == null) Home.Muted else Home.Warn
            Icon(
                if (warning == null) Icons.Filled.VerifiedUser else Icons.Outlined.Shield,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(13.dp),
            )
            Text(
                warning ?: "All permissions granted",
                color = tint,
                fontFamily = Home.Font,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun RoundButton(
    onClick: () -> Unit,
    filled: Boolean,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(42.dp).clip(CircleShape)
            .background(if (filled) Home.Text else Color.Transparent)
            .border(1.dp, Home.Hairline, CircleShape),
        content = content,
    )
}
