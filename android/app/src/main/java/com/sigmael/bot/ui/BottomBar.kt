package com.sigmael.bot.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp

class NavButton(val label: String, @DrawableRes val icon: Int)

/** Large navigation buttons held half a physical inch above the bottom edge of the screen. */
@Composable
fun BottomBar(buttons: List<NavButton>, selected: Int, onSelect: (Int) -> Unit) {
    val metrics = LocalContext.current.resources.displayMetrics
    // Some phones report a wrong ydpi, so the inch is kept within sensible limits.
    val inch = (metrics.ydpi / metrics.density).coerceIn(140f, 180f).dp
    // In landscape or split screen the lift would leave too little room for the page.
    val lift = if (LocalConfiguration.current.screenHeightDp < 600) 8.dp else inch / 2
    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = max(lift, systemBar))
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        buttons.forEachIndexed { index, button ->
            val on = index == selected
            val tint = if (on) Color(0xFF22D3EE) else Color(0xFF8B94A3)
            Column(
                Modifier.weight(1f)
                    .heightIn(min = 76.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (on) Color(0xFF1A2029) else Color(0xFF12161C))
                    .selectable(selected = on, role = Role.Tab) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(index)
                    }
                    .padding(horizontal = 2.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(painterResource(button.icon), contentDescription = null, tint = tint, modifier = Modifier.size(32.dp))
                Text(button.label, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
