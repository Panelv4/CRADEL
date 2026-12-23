package dev.phoneagent.ui.companion

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.phoneagent.ui.theme.Cradel

/**
 * The approved visual concept for CRADEL's main interface, centred and uncluttered:
 * "YOUR COOL COMPANION" in a soft orange-to-blue gradient, the "hola user!" greeting,
 * the "How can I help you today?" subtitle, and the User / Jent selector. The command
 * input (with microphone and Enter button) and "Press and speak" live in
 * [CompanionComposer] below this block; the emblem and settings icon live in
 * [CompanionHeader] above it. Pure pitch-black background, purple accents.
 */
@Composable
fun CompanionHome(
    userName: String,
    persona: String,
    onPersonaSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Centred branding — soft orange-to-blue gradient.
        Text(
            text = "YOUR COOL COMPANION",
            style = TextStyle(
                brush = Brush.linearGradient(
                    listOf(Color(0xFFFFA45C), Color(0xFFE88AB4), Color(0xFF66B2FF)),
                ),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 4.sp,
            ),
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(22.dp))

        // Greeting.
        Text(
            text = "hola $userName!",
            color = Color.White,
            fontSize = 34.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(10.dp))

        // Subtitle.
        Text(
            text = "How can I help you today?",
            color = Cradel.Muted,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(30.dp))

        // User / Jent selector.
        PersonaSelector(persona = persona, onPersonaSelected = onPersonaSelected)
    }
}

/**
 * The User / Jent pill. "User" keeps CRADEL's standard warm conversation style;
 * "Jent" is the cool-companion persona — livelier, playful, concise. The choice is
 * real: it is persisted in settings and steers the conversational system prompt.
 */
@Composable
private fun PersonaSelector(persona: String, onPersonaSelected: (String) -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xFF0D0A16))
            .border(1.dp, Cradel.PurpleLine, RoundedCornerShape(26.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonaOption(
            label = "User",
            selected = persona != PERSONA_JENT,
            onClick = { onPersonaSelected(PERSONA_USER) },
        )
        PersonaOption(
            label = "Jent",
            selected = persona == PERSONA_JENT,
            onClick = { onPersonaSelected(PERSONA_JENT) },
        )
    }
}

@Composable
private fun PersonaOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val background by animateColorAsState(
        targetValue = if (selected) Cradel.Purple else Color.Transparent,
        animationSpec = tween(180),
        label = "persona-bg",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) Color.White else Cradel.Muted,
        animationSpec = tween(180),
        label = "persona-text",
    )
    Text(
        text = label,
        color = textColor,
        fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 26.dp, vertical = 9.dp),
    )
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
