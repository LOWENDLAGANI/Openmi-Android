// Adapted from Orion-Store (GPL-3.0) Material 3 Expressive design system components for Openmi
package com.minetallest.openmi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.minetallest.openmi.data.AppSettings
import kotlinx.coroutines.launch

val LocalSettings = compositionLocalOf { AppSettings() }
val LocalSheetClose = staticCompositionLocalOf<() -> Unit> { {} }

enum class WidthClass { COMPACT, MEDIUM, EXPANDED; val wide get() = this != COMPACT }

val LocalWidthClass = compositionLocalOf { WidthClass.COMPACT }

fun widthClassOf(w: Dp) = when {
    w < 600.dp -> WidthClass.COMPACT
    w < 840.dp -> WidthClass.MEDIUM
    else -> WidthClass.EXPANDED
}

val Pill = CircleShape

/** Orion-style press-squash tactile click modifier. */
@Composable
fun Modifier.springClick(
    shape: Shape = RoundedCornerShape(20.dp),
    onLongClick: (() -> Unit)? = null,
    src: MutableInteractionSource = remember { MutableInteractionSource() },
    onClick: () -> Unit,
): Modifier {
    val pressed by src.collectIsPressedAsState()
    val calm = LocalSettings.current.disableAnimations
    val scale by animateFloatAsState(
        targetValue = if (pressed && !calm) 0.96f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "spring_click",
    )
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(shape)
        .combinedClickable(
            interactionSource = src,
            indication = ripple(),
            onClick = onClick,
            onLongClick = onLongClick,
        )
}

/** Orion-style staggered list reveal animation. */
@Composable
fun Modifier.reveal(index: Int = 0): Modifier {
    val calm = LocalSettings.current.disableAnimations
    val alpha = remember { Animatable(if (calm) 1f else 0f) }
    val offset = remember { Animatable(if (calm) 0f else 18f) }
    val fxSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val spSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(calm) {
        if (calm) {
            alpha.snapTo(1f)
            offset.snapTo(0f)
        } else {
            kotlinx.coroutines.delay((index.coerceAtMost(8) * 24).toLong())
            launch { alpha.animateTo(1f, fxSpec) }
            launch { offset.animateTo(0f, spSpec) }
        }
    }
    return graphicsLayer {
        this.alpha = alpha.value
        translationY = offset.value
    }
}

/** Segmented list item: 20dp outer corners, 4dp inner corners, 2dp gap; selected row morphs fully round. */
@Composable
fun GroupItem(
    i: Int,
    n: Int,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val top by animateDpAsState(if (i == 0 || selected) 20.dp else 4.dp, spec, label = "gt")
    val bottom by animateDpAsState(if (i == n - 1 || selected) 20.dp else 4.dp, spec, label = "gb")
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val m = modifier.fillMaxWidth().padding(bottom = 2.dp)
    if (onClick != null) {
        Surface(onClick = onClick, modifier = m, shape = shape, color = color) { content() }
    } else {
        Surface(modifier = m, shape = shape, color = color) { content() }
    }
}

/** Side-by-side segmented corners. */
fun rowShape(i: Int, n: Int) = RoundedCornerShape(
    topStart = if (i == 0) 20.dp else 4.dp,
    topEnd = if (i == n - 1) 20.dp else 4.dp,
    bottomEnd = if (i == n - 1) 20.dp else 4.dp,
    bottomStart = if (i == 0) 20.dp else 4.dp,
)

@Composable
fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        action?.invoke()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.onSurface)
        if (!body.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

@Composable
fun SheetTitle(title: String, icon: ImageVector? = null, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            TonalIcon(icon, MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, color = MaterialTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun OpenmiSheet(
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: () -> Unit = {
        scope.launch {
            runCatching { state.hide() }
            onDismiss()
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (dismissible) onDismiss() },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        CompositionLocalProvider(LocalSheetClose provides close) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .navigationBarsPadding(),
                content = content,
            )
        }
    }
}

/** Medium (56dp) Material 3 Expressive CTA button. */
@Composable
fun CtaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    tonal: Boolean = false,
    loading: Boolean = false,
) {
    val h = ButtonDefaults.MediumContainerHeight
    val content: @Composable RowScope.() -> Unit = {
        if (loading) {
            LoadingIndicator(Modifier.size(ButtonDefaults.iconSizeFor(h) + 8.dp), color = LocalContentColor.current)
        } else {
            icon?.let { Icon(it, null, Modifier.size(ButtonDefaults.iconSizeFor(h))) }
        }
        if (loading || icon != null) Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(h)))
        Text(text, style = ButtonDefaults.textStyleFor(h), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val m = modifier.fillMaxWidth().heightIn(min = h)
    if (tonal) {
        FilledTonalButton(
            onClick = onClick,
            modifier = m,
            enabled = enabled && !loading,
            shapes = ButtonDefaults.shapesFor(h),
            contentPadding = ButtonDefaults.contentPaddingFor(h),
            content = content,
        )
    } else {
        Button(
            onClick = onClick,
            modifier = m,
            enabled = enabled && !loading,
            shapes = ButtonDefaults.shapesFor(h),
            contentPadding = ButtonDefaults.contentPaddingFor(h),
            content = content,
        )
    }
}

class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = morph.toPath(progress)
        p.transform(android.graphics.Matrix().apply { setScale(size.width, size.height) })
        return Outline.Generic(p.asComposePath())
    }
}

@Composable
fun MorphBlob(
    shapes: List<RoundedPolygon>,
    index: Int,
    size: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var from by remember { mutableIntStateOf(index) }
    var to by remember { mutableIntStateOf(index) }
    val prog = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(index) {
        if (index != to) {
            from = to
            to = index
            prog.snapTo(0f)
            prog.animateTo(1f, spec)
        }
    }
    val morph = remember(from, to) { Morph(shapes[from % shapes.size], shapes[to % shapes.size]) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val mShape = MorphShape(morph, prog.value)
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { rotationZ = (to + prog.value - 1) * 90f }
                .background(color, mShape),
        )
        content()
    }
}

@Composable
fun tonal(c: Color): Pair<Color, Color> {
    val hsl = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(c.toArgb(), it) }
    val light = MaterialTheme.colorScheme.isLight
    return Color.hsl(hsl[0], (hsl[1] * .7f).coerceAtMost(.75f), if (light) .88f else .26f) to
        Color.hsl(hsl[0], hsl[1].coerceAtMost(.8f), if (light) .3f else .82f)
}

@Composable
fun TonalIcon(icon: ImageVector, c: Color, size: Dp = 40.dp) {
    val (bg, fg) = tonal(c)
    Box(Modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.55f), tint = fg)
    }
}

@Composable
fun SettingRow(
    i: Int,
    n: Int,
    icon: ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    GroupItem(i, n, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TonalIcon(icon, iconColor)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(10.dp))
                trailing()
            } else if (onClick != null) {
                Icon(Sym.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun OpenmiSnackbar(data: SnackbarData) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
            data.visuals.actionLabel?.let { label ->
                Spacer(Modifier.width(12.dp))
                TextButton(onClick = { data.performAction() }) {
                    Text(label, color = MaterialTheme.colorScheme.inversePrimary)
                }
            }
        }
    }
}
