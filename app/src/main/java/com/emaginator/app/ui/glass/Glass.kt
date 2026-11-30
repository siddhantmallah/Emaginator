package com.emaginator.app.ui.glass

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.emaginator.app.ui.theme.Palette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/** The backdrop that glass surfaces on the current screen blur. */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * Frosted glass: real backdrop blur (Android 12+), a soft white sheen and a light-catching rim.
 * Older Android versions get a translucent tinted fallback that keeps the same look.
 */
@Composable
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = Palette.GlassFill,
    blur: Dp = 28.dp,
    rim: Boolean = true,
): Modifier {
    val state = LocalHazeState.current
    var m = this.clip(shape)
    m = if (state != null) {
        m.hazeEffect(
            state = state,
            style = HazeStyle(
                backgroundColor = Palette.Ink,
                tints = listOf(HazeTint(tint)),
                blurRadius = blur,
                noiseFactor = 0.06f,
                fallbackTint = HazeTint(Palette.GlassDark),
            ),
        )
    } else {
        m.background(Palette.GlassDark)
    }
    m = m.background(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.015f)))
    )
    if (rim) {
        m = m.border(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.05f), Color.White.copy(alpha = 0.16f))
            ),
            shape = shape,
        )
    }
    return m
}

/** Springy press feedback shared by every tappable glass element. */
@Composable
fun Modifier.pressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    haptic: Boolean = true,
    role: Role = Role.Button,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(dampingRatio = 0.55f, stiffness = 900f), label = "press")
    val hf = LocalHapticFeedback.current
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role) {
            if (haptic) hf.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
}

@Composable
fun LucideIcon(
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = Palette.Text,
) {
    Icon(painterResource(icon), contentDescription, modifier.size(size), tint = tint)
}

@Composable
fun GlassIconButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    val tint by animateColorAsState(
        when {
            !enabled -> Palette.TextFaint
            active -> Palette.Accent
            else -> Palette.Text
        }, label = "tint"
    )
    Box(
        modifier
            .size(size)
            .glass(CircleShape, tint = if (active) Palette.Accent.copy(alpha = 0.16f) else Palette.GlassFill)
            .pressable(onClick, enabled = enabled),
        contentAlignment = Alignment.Center,
    ) {
        LucideIcon(icon, contentDescription, size = iconSize, tint = tint)
    }
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .glass(RoundedCornerShape(50))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
) {
    val bg by animateColorAsState(if (selected) Palette.Text else Color.Transparent, label = "chipBg")
    val fg by animateColorAsState(if (selected) Palette.Ink else Palette.TextDim, label = "chipFg")
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .pressable(onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) LucideIcon(icon, null, size = 15.dp, tint = fg)
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg)
    }
}
