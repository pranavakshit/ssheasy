package `in`.pranavakshit.easyssh.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors

fun Modifier.shimmerEffect(shape: Shape = RoundedCornerShape(6.dp)): Modifier = composed {
    val base = MaterialTheme.colorScheme.surfaceVariant
    val highlight = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val transition = rememberInfiniteTransition(label = "easyssh_shimmer")
    val x by transition.animateFloat(
        initialValue = -320f,
        targetValue = 960f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer_x",
    )
    clip(shape).background(
        brush = Brush.linearGradient(
            colors = listOf(base.copy(alpha = 0.55f), highlight, base.copy(alpha = 0.55f)),
            start = Offset(x - 220f, 0f),
            end = Offset(x + 220f, 60f),
        ),
        shape = shape,
    )
}

@Composable
fun SkeletonBox(
    modifier: Modifier = Modifier,
    width: Dp? = null,
    height: Dp = 14.dp,
    shape: Shape = RoundedCornerShape(6.dp),
) {
    val sizeMod = if (width != null) modifier.width(width).height(height) else modifier.fillMaxWidth().height(height)
    Box(modifier = sizeMod.shimmerEffect(shape))
}

@Composable
fun SkeletonCard(lines: Int = 3, modifier: Modifier = Modifier) {
    val extra = LocalEasySSHColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extra.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SkeletonBox(width = 140.dp, height = 15.dp)
                SkeletonBox(width = 58.dp, height = 18.dp, shape = RoundedCornerShape(999.dp))
            }
            repeat(lines) { idx ->
                val frac = when {
                    idx == lines - 1 -> 0.55f
                    idx % 2 == 0 -> 0.92f
                    else -> 0.78f
                }
                SkeletonBox(modifier = Modifier.fillMaxWidth(frac), height = 12.dp)
            }
        }
    }
}
