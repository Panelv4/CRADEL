package dev.phoneagent.ui.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Monochrome home palette: black surfaces and ~15% white hairlines, no glow. */
object Home {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF0A0A0A)
    val Hairline = Color.White.copy(alpha = 0.15f)
    val Text = Color(0xFFF2F2F2)
    val Muted = Color(0xFF8A8A8A)
    val Live = Color(0xFF34D399)
    val Warn = Color(0xFFF5B942)
    val Font = FontFamily.SansSerif
}

/** A chip either sends [command] at once or fills the input for the user to finish it. */
private data class QuickAction(val label: String, val icon: ImageVector, val command: String, val sendNow: Boolean)

private val QUICK_ACTIONS = listOf(
    QuickAction("Set alarm", Icons.Filled.Alarm, "Set an alarm for ", sendNow = false),
    QuickAction("Open WhatsApp", Icons.AutoMirrored.Filled.Chat, "Open WhatsApp", sendNow = true),
    QuickAction("Message someone", Icons.Filled.PersonAdd, "Send a WhatsApp message to ", sendNow = false),
)

@Composable
fun CompanionHome(
    ready: Boolean,
    onFill: (String) -> Unit,
    onRun: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "CRADEL",
                color = Home.Text,
                fontFamily = Home.Font,
                fontSize = 30.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 6.sp,
            )
            Box(
                Modifier.padding(start = 6.dp).size(8.dp).clip(CircleShape)
                    .background(if (ready) Home.Live else Home.Warn),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "YOUR COOL COMPANION",
            color = Home.Muted,
            fontFamily = Home.Font,
            fontSize = 11.sp,
            letterSpacing = 3.sp,
        )
        Spacer(Modifier.height(36.dp))
        Text(
            "What should I do?",
            color = Home.Text,
            fontFamily = Home.Font,
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        // Centred; scrolls sideways on narrow screens instead of wrapping or clipping.
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QUICK_ACTIONS.forEach { action ->
                Row(
                    Modifier.clip(CircleShape)
                        .background(Home.Surface)
                        .border(1.dp, Home.Hairline, CircleShape)
                        .clickable { if (action.sendNow) onRun(action.command) else onFill(action.command) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(action.icon, contentDescription = null, tint = Home.Muted, modifier = Modifier.size(15.dp))
                    Text(
                        action.label,
                        color = Home.Text,
                        fontFamily = Home.Font,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}

const val PERSONA_USER = "user"
const val PERSONA_JENT = "jent"

/** The persona line added to the conversational system prompt. */
fun personaPromptLine(persona: String): String = when (persona) {
    PERSONA_JENT ->
        "Persona: Jent — the user's cool companion. Be playful, upbeat, a little witty, " +
            "and concise; keep the same safety and task rules. Still reply in the same JSON intent format."
    else -> ""
}
