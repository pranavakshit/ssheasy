package `in`.pranavakshit.easyssh.ui.components

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val FocusRingColor = Color(0xFF58A6FF)

/**
 * Universal D-Pad + hardware remote + mouse hover focus ring applied across
 * ALL Android devices (phones connected to remotes/mice, foldables, tablets,
 * Samsung DeX, Chromebooks, and arbitrary TVs).
 */
fun Modifier.easySshFocusRing(
    shape: Shape = RoundedCornerShape(12.dp),
    strokeWidth: Dp = 2.5.dp,
    interactionSource: MutableInteractionSource? = null,
): Modifier = composed {
    val src = interactionSource ?: remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val hovered by src.collectIsHoveredAsState()
    this
        .hoverable(src)
        .then(
            if (focused) {
                Modifier.border(strokeWidth, FocusRingColor, shape)
            } else if (hovered) {
                Modifier.border(1.5.dp, FocusRingColor.copy(alpha = 0.65f), shape)
            } else {
                Modifier
            },
        )
}

fun isTvDevice(context: Context): Boolean {
    val mgr = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager ?: return false
    return mgr.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
}

/**
 * Percentage-based overscan safe margins for TVs of arbitrary size/aspect ratio
 * (e.g., Sony Bravia KD-65X7500F 65" 4K, 720p/1080p/4K, ultrawide/4:3 projectors).
 */
fun tvOverscanHorizontal(screenWidth: Dp): Dp = (screenWidth * 0.042f).coerceIn(16.dp, 56.dp)
fun tvOverscanVertical(screenHeight: Dp): Dp = (screenHeight * 0.038f).coerceIn(12.dp, 40.dp)
