@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.tommo1818.t3talkie

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon

/** The main thing to do on a screen. */
@Composable
fun Big(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val height = ButtonDefaults.MediumContainerHeight
    Button(
        onClick, ButtonDefaults.shapesFor(height), Modifier.fillMaxWidth().heightIn(min = height), enabled,
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) { Text(text, style = ButtonDefaults.textStyleFor(height), textAlign = TextAlign.Center) }
}

@Composable
fun Quiet(text: String, onClick: () -> Unit) =
    FilledTonalButton(onClick, ButtonDefaults.shapes(), Modifier.heightIn(min = 48.dp)) { Text(text, textAlign = TextAlign.Center) }

@Composable
fun Icon(picture: Int, name: String, onClick: () -> Unit) = Icon(picture, name, quiet = false, onClick)

@Composable
fun Icon(picture: Int, name: String, quiet: Boolean, onClick: () -> Unit) {
    val image = @Composable { Icon(painterResource(picture), name) }
    if (quiet) IconButton(onClick, IconButtonDefaults.shapes(), Modifier.size(48.dp), content = image)
    else FilledTonalIconButton(onClick, IconButtonDefaults.shapes(), Modifier.size(48.dp), content = image)
}

@Composable
fun Loading(text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    LoadingIndicator()
    Hint(text)
}

@Composable
fun Heading(text: String) = Text(
    text, Modifier.padding(start = 4.dp, bottom = 4.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMediumEmphasized,
)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, align: TextAlign? = null) =
    Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Problem(text: String) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.errorContainer) {
    Text(text, Modifier.padding(16.dp))
}

class Toggle(val title: String, val detail: String, val on: Boolean, val set: (Boolean) -> Unit)

/** Switches in one segmented list. */
@Composable
fun Toggles(vararg all: Toggle) = Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
    all.forEachIndexed { i, t ->
        SegmentedListItem(
            t.on, t.set, ListItemDefaults.segmentedShapes(i, all.size), Modifier.semantics { role = Role.Switch },
            // The switch already shows the state, so the row keeps one colour.
            colors = rowColours(highlight = false),
            supportingContent = { Text(t.detail) }, trailingContent = { Switch(t.on, null) },
        ) { Text(t.title) }
    }
}

/** Rows need to stand out from the page behind them in both light and dark. */
@Composable
fun rowColours(highlight: Boolean = true): ListItemColors {
    val c = MaterialTheme.colorScheme
    return if (highlight) ListItemDefaults.segmentedColors(containerColor = c.surfaceContainer)
    else ListItemDefaults.segmentedColors(
        containerColor = c.surfaceContainer, selectedContainerColor = c.surfaceContainer,
        selectedContentColor = c.onSurface, selectedSupportingContentColor = c.onSurfaceVariant,
    )
}

/** One choice from a few, as a connected button group. */
@Composable
fun <T> Pick(title: String, all: List<T>, now: T, name: (T) -> String, set: (T) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Heading(title)
    Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        all.forEachIndexed { i, v ->
            ToggleButton(
                v == now, { set(v) }, Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    all.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
            ) {
                // With large text, shrink a long word instead of breaking it in two.
                val style = LocalTextStyle.current
                Text(name(v), maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, style.fontSize, .5.sp))
            }
        }
    }
}

@Composable
fun PalettePick(now: Palette, set: (Palette) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Heading("Colours")
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), Arrangement.SpaceBetween) {
        Palette.entries.forEach { p ->
            val on = p == now
            val c = p.scheme(isSystemInDarkTheme())
            Column(
                Modifier.widthIn(min = 68.dp).clip(MaterialTheme.shapes.large).selectable(on, role = Role.RadioButton) { set(p) }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(52.dp).clip(morphing(if (on) MaterialShapes.Cookie9Sided else MaterialShapes.Circle)).background(c.primary), Alignment.Center) {
                    Box(Modifier.size(if (on) 22.dp else 0.dp).clip(MaterialShapes.Circle.toShape()).background(c.primaryContainer))
                }
                Text(p.name, style = if (on) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

/** A shape that springs into the next one when [to] changes. */
@Composable
fun morphing(to: RoundedPolygon): Shape {
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    var from by remember { mutableStateOf(to) }
    val progress = remember(to) { Animatable(0f) }
    LaunchedEffect(to) {
        progress.animateTo(1f, spec)
        from = to
    }
    val morph = remember(from, to) { Morph(from, to) }
    // Once `from` has caught up, both ends are the same shape and progress no longer matters.
    return MorphShape(morph, progress.value)
}

private data class MorphShape(val morph: Morph, val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress)
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

/** The one big button on a walk. It changes shape with what the app is doing, so a glance is enough. */
@Composable
fun TalkButton(label: String, shape: RoundedPolygon, live: Boolean, small: Boolean, onClick: () -> Unit) {
    val colours = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val size by animateDpAsState(if (small) 136.dp else 232.dp, motion.defaultSpatialSpec(), label = "size")
    val fill by animateColorAsState(if (live) colours.primary else colours.primaryContainer, motion.defaultEffectsSpec(), label = "fill")
    Box(
        Modifier.size(size).clip(morphing(shape)).background(fill).clickable(role = Role.Button, onClickLabel = "Talk", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (live) colours.onPrimary else colours.onPrimaryContainer,
            style = if (small) MaterialTheme.typography.headlineSmallEmphasized else MaterialTheme.typography.displaySmallEmphasized,
        )
    }
}
