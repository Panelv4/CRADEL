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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phoneagent.agent.VoicePhase
import dev.phoneagent.ui.components.CradelOrb
import dev.phoneagent.ui.theme.Cradel

/**
 * Companion-interface header, per the approved visual concept: the CRADEL emblem at the
 * top (the living orb — it still reacts to voice phase and level), a settings icon in
 * the top-right corner, and NO "CRADEL" text in the header. Agent control is preserved:
 * while a real task runs, the status strip with its STOP button is shown beneath.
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
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp)) {
        Box(Modifier.fillMaxWidth()) {
            // CRADEL emblem at the top, centred. No "CRADEL" text in the header.
            CradelOrb(
                modifier = Modifier.size(64.dp).align(Alignment.Center),
                size = 64.dp,
                phase = voicePhase,
                level = voiceRms,
            )
            // Settings icon in the top-right corner.
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.align(Alignment.CenterEnd).size(44.dp),
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = "Settings",
                    tint = Cradel.PurpleSoft,
                )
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
                    .background(Color(0xFF120E20))
                    .border(1.dp, Cradel.PurpleLine, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Cradel.Purple))
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(
                        activeStatus.replaceFirstChar { it.uppercase() },
                        color = Cradel.PurpleSoft,
                        fontSize = 11.sp,
                    )
                    Text(activeTask.orEmpty(), color = Cradel.Text, fontSize = 13.sp, maxLines = 1)
                }
                IconButton(onClick = onStopTask, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop task", tint = Cradel.Danger)
                }
            }
        }
    }
}

/**
 * Command input with microphone and Enter button, and "Press and speak" below the
 * input — exactly the approved concept. Same callbacks as the classic composer, so
 * existing text and voice functionality is preserved 1:1.
 */
@Composable
fun CompanionComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onVoice: () -> Unit,
    busy: Boolean,
    listening: Boolean,
) {
    val canSend = value.isNotBlank() && !busy
    Column(Modifier.fillMaxWidth().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xFF0E0E13))
                .border(1.dp, if (listening) Cradel.Purple else Cradel.PurpleLine, RoundedCornerShape(26.dp))
                .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onVoice, modifier = Modifier.size(42.dp)) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = "Speak",
                    tint = if (listening) Cradel.PurpleSoft else Cradel.Muted,
                )
            }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        if (listening) "Listening…" else "Type a command…",
                        color = Cradel.Muted,
                        fontSize = 15.sp,
                    )
                },
                maxLines = 4,
                singleLine = false,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                shape = RoundedCornerShape(20.dp),
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = Cradel.Text,
                    unfocusedTextColor = Cradel.Text,
                    cursorColor = Cradel.PurpleSoft,
                ),
            )
            // Enter button.
            IconButton(
                onClick = { if (canSend) onSend() },
                enabled = canSend,
                modifier = Modifier.size(42.dp).clip(CircleShape)
                    .background(if (canSend) Cradel.Purple else Color(0xFF17141F)),
            ) {
                Icon(
                    Icons.Filled.KeyboardReturn,
                    contentDescription = "Enter",
                    tint = if (canSend) Color.White else Cradel.Muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        // "Press and speak" below the input — the voice affordance, per the concept.
        Text(
            text = if (listening) "Listening…" else "Press and speak",
            color = if (listening) Cradel.PurpleSoft else Cradel.Muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onVoice)
                .padding(vertical = 8.dp, horizontal = 12.dp),
        )
        Spacer(Modifier.height(6.dp))
    }
}
