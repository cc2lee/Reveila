package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.ui.mascot.AeginCompanionSpecies
import com.reveila.aegin.ui.mascot.AeginMascotMode
import com.reveila.aegin.ui.mascot.AeginMascotPhase
import com.reveila.aegin.ui.mascot.AeginMascotState
import com.reveila.aegin.ui.mascot.AeginRobotDogMascot
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.delay
import com.reveila.aegin.ui.i18n.uiText

/**
 * Interactive Companion Selector Card for Settings -> General.
 * Lets personal users pick their favorite companion (Classic 3D Dog, Lumi Fox,
 * Nyx Owl, or A + Key) with an instant happy micro-celebration preview.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanionSelectorCard(
    selectedSpecies: AeginCompanionSpecies,
    onSelectSpecies: (AeginCompanionSpecies) -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = LocalAeginColors.current
    var celebratingSpecies by remember { mutableStateOf<AeginCompanionSpecies?>(null) }

    LaunchedEffect(celebratingSpecies) {
        if (celebratingSpecies != null) {
            delay(1600L)
            celebratingSpecies = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AeginIconLabel(
                    icon = AeginIconType.PAW,
                    text = uiText("Companion Personality"),
                    tint = theme.cyan,
                    textColor = theme.text,
                    iconSize = 15.dp,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = uiText("Pick your companion for chat, status & busy animations."),
                    color = theme.subText,
                    fontSize = 12.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(theme.cyan.copy(alpha = 0.14f))
                    .border(1.dp, theme.cyan.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = selectedSpecies.displayName,
                    color = theme.cyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AeginCompanionSpecies.entries.forEach { species ->
                val isSelected = species == selectedSpecies
                val previewPhase = if (celebratingSpecies == species) {
                    AeginMascotPhase.HAPPY_SUCCESS
                } else {
                    AeginMascotPhase.IDLE
                }
                Column(
                    modifier = Modifier
                        .widthIn(min = 104.dp, max = 148.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (isSelected) theme.cyan.copy(alpha = 0.14f) else theme.inputBg
                        )
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) theme.cyan else theme.glassBorder,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable {
                            celebratingSpecies = species
                            onSelectSpecies(species)
                        }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AeginRobotDogMascot(
                        state = AeginMascotState(
                            phase = previewPhase,
                            statusLabel = species.displayName,
                            species = species
                        ),
                        mode = AeginMascotMode.SMALL_BADGE,
                        size = 48.dp,
                        showTelemetryEffects = true
                    )
                    Text(
                        text = species.displayName,
                        color = if (isSelected) theme.cyan else theme.text,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = species.tagline,
                        color = theme.subText,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
