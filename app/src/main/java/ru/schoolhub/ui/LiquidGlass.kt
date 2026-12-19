package ru.schoolhub.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight

private val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun LiquidGlassRoot(content: @Composable BoxScope.() -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            drawRect(colors.background)
            val radius = size.maxDimension * 0.58f
            drawCircle(
                Brush.radialGradient(
                    listOf(
                        (if (dark) Color(0xFF638BEA) else Color(0xFF7DB5FF)).copy(alpha = 0.34f),
                        Color.Transparent
                    ),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.22f, size.height * 0.16f),
                    radius = radius
                ),
                radius = radius,
                center = androidx.compose.ui.geometry.Offset(size.width * 0.22f, size.height * 0.16f)
            )
            drawCircle(
                Brush.radialGradient(
                    listOf(
                        (if (dark) Color(0xFFB36FE4) else Color(0xFFB98CF5)).copy(alpha = 0.26f),
                        Color.Transparent
                    ),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.88f, size.height * 0.72f),
                    radius = radius
                ),
                radius = radius,
                center = androidx.compose.ui.geometry.Offset(size.width * 0.88f, size.height * 0.72f)
            )
        }
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            content()
        }
    }
}

@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color? = null
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val surface = tint ?: colors.surface.copy(alpha = if (dark) 0.42f else 0.58f)
    val backdrop = LocalGlassBackdrop.current
    return if (backdrop == null) {
        background(surface, shape)
    } else {
        drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                blur(6.dp.toPx())
                lens(12.dp.toPx(), 22.dp.toPx())
            },
            highlight = { Highlight.Default.copy(alpha = 0.62f) },
            onDrawSurface = { drawRect(surface) }
        ).border(1.dp, colors.outline.copy(alpha = if (dark) 0.32f else 0.23f), shape)
    }
}

@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.97f else 1f,
        animationSpec = spring(stiffness = 500f),
        label = "liquid-button-press"
    )
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val surfaceTint = when {
        !enabled -> colors.surface.copy(alpha = 0.30f)
        primary -> colors.primary.copy(alpha = if (dark) 0.68f else 0.76f)
        else -> colors.surface.copy(alpha = if (dark) 0.44f else 0.60f)
    }

    CompositionLocalProvider(
        LocalContentColor provides if (!enabled) colors.onSurfaceVariant
        else if (primary) colors.onPrimary else colors.onSurface
    ) {
        Row(
            modifier = modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(20.dp))
                .liquidGlass(RoundedCornerShape(20.dp), surfaceTint)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick
                )
                .drawBehind {
                    if (pressed && enabled) {
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.10f),
                            style = Stroke(width = 1.dp.toPx()),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx())
                        )
                    }
                }
                .padding(horizontal = 20.dp, vertical = 13.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
fun GlassTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.primary.copy(alpha = 0.22f) else colors.surface.copy(alpha = 0.18f)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .liquidGlass(RoundedCornerShape(18.dp), tint)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) colors.primary else colors.onSurface,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun GlassChoice(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .liquidGlass(
                RoundedCornerShape(18.dp),
                if (selected) colors.primary.copy(alpha = 0.20f) else colors.surface.copy(alpha = 0.18f)
            )
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (selected) "●" else "○",
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.padding(end = 10.dp)
        )
        Text(
            label,
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
fun LiquidTabBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .liquidGlass(RoundedCornerShape(24.dp), colors.surface.copy(alpha = 0.36f))
            .padding(5.dp)
    ) {
        labels.forEachIndexed { index, label ->
            val selected by animateFloatAsState(
                targetValue = if (index == selectedIndex) 1f else 0f,
                animationSpec = spring(stiffness = 420f),
                label = "liquid-tab-selection"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(19.dp))
                    .background(colors.primary.copy(alpha = selected * 0.20f))
                    .selectable(
                        selected = index == selectedIndex,
                        onClick = { onSelected(index) },
                        role = Role.Tab
                    )
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (index == selectedIndex) colors.primary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (index == selectedIndex) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
fun Modifier.glassTextField(): Modifier =
    liquidGlass(RoundedCornerShape(20.dp), MaterialTheme.colorScheme.surface.copy(alpha = 0.30f))

@Composable
fun glassTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent,
    errorContainerColor = Color.Transparent
)
