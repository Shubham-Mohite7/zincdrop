package com.example.zincdrop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.zincdrop.ui.theme.ZincPalette
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Minimal ambient white-dot starfield with occasional delicate shooting stars on pure OLED black,
 * matching SplashActivity without cluttering or reducing readability.
 */
@Composable
fun MinimalStarfieldBackground(modifier: Modifier = Modifier) {
    data class StarSpec(
        val x: Float,
        val y: Float,
        val radiusDp: Float,
        val baseAlpha: Float,
        val twinklePhase: Float,
        val twinkleWeight: Float,
    )

    data class ShootingPath(
        val windowStart: Float,
        val windowEnd: Float,
        val startX: Float,
        val startY: Float,
        val dx: Float,
        val dy: Float,
    )

    val stars = remember {
        val rng = Random(71776L)
        List(68) { idx ->
            StarSpec(
                x = rng.nextFloat(),
                y = rng.nextFloat(),
                radiusDp = 0.55f + rng.nextFloat() * 0.9f,
                baseAlpha = 0.14f + rng.nextFloat() * 0.42f,
                twinklePhase = rng.nextFloat() * (2f * PI.toFloat()),
                twinkleWeight = if (idx % 3 == 0) 0.2f else 0.06f,
            )
        }
    }

    val shootingPaths = remember {
        listOf(
            ShootingPath(0.06f, 0.12f, 0.15f, 0.12f, 0.34f, 0.17f),
            ShootingPath(0.40f, 0.46f, 0.78f, 0.16f, -0.32f, 0.16f),
            ShootingPath(0.74f, 0.80f, 0.24f, 0.22f, 0.30f, 0.14f),
        )
    }

    val transition = rememberInfiniteTransition(label = "ambientStars")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Restart),
        label = "starPhase",
    )
    val meteorProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(15000, easing = LinearEasing), RepeatMode.Restart),
        label = "shootingStar",
    )

    Canvas(modifier = modifier.fillMaxSize().background(ZincPalette.Canvas)) {
        val w = size.width
        val h = size.height
        stars.forEach { star ->
            val twinkle = sin((phase + star.twinklePhase).toDouble()).toFloat() * star.twinkleWeight
            val alpha = (star.baseAlpha + twinkle).coerceIn(0.06f, 0.68f)
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = star.radiusDp.dp.toPx(),
                center = Offset(star.x * w, star.y * h),
            )
        }

        for (path in shootingPaths) {
            if (meteorProgress in path.windowStart..path.windowEnd) {
                val u = (meteorProgress - path.windowStart) / (path.windowEnd - path.windowStart)
                val eased = FastOutSlowInEasing.transform(u)
                val envelope = sin(u * PI).toFloat().coerceIn(0f, 1f)
                val head = Offset(
                    x = (path.startX + path.dx * eased) * w,
                    y = (path.startY + path.dy * eased) * h,
                )
                val tail = Offset(
                    x = (path.startX + path.dx * (eased - 0.16f).coerceAtLeast(0f)) * w,
                    y = (path.startY + path.dy * (eased - 0.16f).coerceAtLeast(0f)) * h,
                )
                if (head != tail) {
                    drawLine(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.55f * envelope)),
                            start = tail,
                            end = head,
                        ),
                        start = tail,
                        end = head,
                        strokeWidth = 1.0.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.72f * envelope),
                        radius = 1.3.dp.toPx(),
                        center = head,
                    )
                }
            }
        }
    }
}

@Composable
fun MonochromeCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    backgroundColor: Color = ZincPalette.Surface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && onClick != null) 0.975f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "cardScale",
    )

    val clickMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(cornerRadius))
            .then(clickMod),
        color = backgroundColor,
        shape = RoundedCornerShape(cornerRadius),
        border = BorderStroke(0.5.dp, ZincPalette.Hairline),
    ) {
        Column(content = content)
    }
}

@Composable
fun MonochromeActionButton(
    text: String,
    icon: ImageVector? = null,
    primary: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "buttonScale",
    )

    val bg = when {
        !enabled -> ZincPalette.SurfaceMuted
        primary -> ZincPalette.Accent
        else -> ZincPalette.SurfaceElevated
    }
    val fg = when {
        !enabled -> ZincPalette.LabelTertiary
        primary -> ZincPalette.OnAccent
        else -> ZincPalette.LabelPrimary
    }
    val border = if (!primary) BorderStroke(0.5.dp, ZincPalette.Hairline) else null

    Surface(
        modifier = modifier
            .scale(scale)
            .height(52.dp)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        color = bg,
        shape = CircleShape,
        border = border,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleMedium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Centered compact monochrome pill button used for secondary quick actions.
 */
@Composable
fun MonochromeSecondaryPill(
    text: String,
    icon: ImageVector? = null,
    accentColor: Color = ZincPalette.LabelPrimary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        shape = RoundedCornerShape(14.dp),
        color = ZincPalette.Surface,
        border = BorderStroke(0.5.dp, ZincPalette.Hairline),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Restrained monochrome AirDrop-style concentric radar rings (zero gradients).
 */
@Composable
fun MonochromeRadar(
    active: Boolean,
    centerIcon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "monochromeRadar")
    val p1 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "r1",
    )
    val p2 by transition.animateFloat(
        initialValue = 0.33f,
        targetValue = 1.33f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "r2",
    )
    val p3 by transition.animateFloat(
        initialValue = 0.66f,
        targetValue = 1.66f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "r3",
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val maxR = size.minDimension / 2f
            val baseR = maxR * 0.34f
            if (active) {
                listOf(p1, p2, p3).forEach { raw ->
                    val p = raw % 1f
                    val radius = baseR + (maxR - baseR) * p
                    drawCircle(
                        color = Color.White.copy(alpha = (1f - p) * 0.24f),
                        radius = radius,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            } else {
                listOf(0.56f, 0.78f, 1.0f).forEach { factor ->
                    drawCircle(
                        color = ZincPalette.Hairline,
                        radius = maxR * factor,
                        style = Stroke(width = 0.75.dp.toPx()),
                    )
                }
            }
        }
        Surface(
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            color = if (active) Color.White else ZincPalette.SurfaceElevated,
            border = if (active) null else BorderStroke(0.5.dp, ZincPalette.Hairline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = centerIcon,
                    contentDescription = null,
                    tint = if (active) Color.Black else Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

/**
 * Pure monochrome solid arc throughput gauge with tabular numerals.
 */
@Composable
fun MonochromeSpeedGauge(
    mbPerSec: Double?,
    progress: Float,
    statusText: String,
    modifier: Modifier = Modifier,
) {
    val sweepTarget = (mbPerSec?.div(180.0) ?: progress.toDouble()).toFloat().coerceIn(0f, 1f) * 240f
    val animatedSweep by animateFloatAsState(
        targetValue = sweepTarget,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "monoGaugeSweep",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(228.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(208.dp)) {
            val stroke = 10.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(inset, inset)

            drawArc(
                color = ZincPalette.SurfaceMuted,
                startAngle = 150f,
                sweepAngle = 240f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (animatedSweep > 0.5f) {
                drawArc(
                    color = Color.White,
                    startAngle = 150f,
                    sweepAngle = animatedSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "THROUGHPUT",
                style = MaterialTheme.typography.labelSmall,
                color = ZincPalette.LabelSecondary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = mbPerSec?.let { String.format(Locale.US, "%.1f", it) } ?: "0.0",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = ZincPalette.LabelPrimary,
            )
            Text(
                text = "MB/s",
                style = MaterialTheme.typography.titleMedium,
                color = ZincPalette.LabelSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = ZincPalette.LabelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}

/**
 * Authentic iOS-style solid monochrome segmented control with spring thumb.
 */
@Composable
fun MonochromeSegmentedControl(
    options: List<Int>,
    selected: Int,
    label: (Int) -> String,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ZincPalette.SurfaceMuted)
            .padding(2.dp),
    ) {
        val segmentWidth = maxWidth / options.size
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "thumbSlide",
        )

        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEach { option ->
                val isSelected = option == selected
                val fg by animateColorAsState(
                    targetValue = if (isSelected) Color.Black else ZincPalette.LabelSecondary,
                    animationSpec = tween(160),
                    label = "segFg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(option)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
        }
    }
}

@Composable
fun GroupedSection(
    title: String,
    footer: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title.uppercase(Locale.US),
            style = MaterialTheme.typography.labelSmall,
            color = ZincPalette.LabelSecondary,
            modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
        )
        MonochromeCard(cornerRadius = 16.dp) {
            content()
        }
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.labelMedium,
                color = ZincPalette.LabelTertiary,
                modifier = Modifier.padding(start = 16.dp, top = 6.dp, end = 16.dp),
            )
        }
    }
}

@Composable
fun GroupedRow(
    label: String,
    value: String? = null,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    valueColor: Color = ZincPalette.LabelSecondary,
    showChevron: Boolean = false,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val clickMod = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(clickMod)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = ZincPalette.LabelPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ZincPalette.LabelPrimary,
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = ZincPalette.LabelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (value != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    color = valueColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showChevron) {
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = ZincIcons.ChevronRight,
                    contentDescription = null,
                    tint = ZincPalette.LabelTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = if (leadingIcon != null) 48.dp else 16.dp),
                thickness = 0.5.dp,
                color = ZincPalette.Hairline,
            )
        }
    }
}

@Composable
fun <T> AppleTabBar(
    items: List<T>,
    selected: T,
    iconFor: (T) -> ImageVector,
    labelFor: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ZincPalette.Canvas.copy(alpha = 0.90f))
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = ZincPalette.Hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val isSelected = item == selected
                val color by animateColorAsState(
                    targetValue = if (isSelected) Color.White else ZincPalette.LabelTertiary,
                    animationSpec = tween(150),
                    label = "tabColor",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(item)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = iconFor(item),
                        contentDescription = labelFor(item),
                        tint = color,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = labelFor(item),
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = color,
                    )
                }
            }
        }
    }
}
