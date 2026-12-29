package de.fgna.pocketdev.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.R

/** The same on every page, so that the tabs below do not move. */
internal val HEADER_HEIGHT = 64.dp

internal const val NIGHTSHIFT_PAGE = "Nightshift"
internal const val MORE_PAGE = "More"

/** Nightshift has a main page of its own only if it was turned on in the settings. */
internal val LocalNightshiftShown = staticCompositionLocalOf { false }

/**
 * The main pages, always one tap away. The host owns destination changes. Each tab is as wide as its name needs. If a very
 * large font does not fit, all names shrink alike, so nothing is cut off or has to be scrolled into view.
 */
@Composable
fun PocketDevTabs(selected: String, onNavigate: (String) -> Unit) {
    val pages = listOfNotNull("Overview", "Workspace", NIGHTSHIFT_PAGE.takeIf { LocalNightshiftShown.current }, MORE_PAGE)
    val style = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    Surface(color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val widths = remember(pages, style, density) { pages.map { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width.toFloat() } }
            val available = constraints.maxWidth - with(density) { TAB_PADDING.toPx() } * 2 * pages.size
            // Slightly less than what fits, because glyph widths are rounded.
            val scale = (available / widths.sum() * 0.98f).coerceIn(0.1f, 1f)
            val spare = (constraints.maxWidth - widths.sum() * scale) / pages.size
            // Through pixels, because Android enlarges small text more than large text.
            val fitted = with(density) { style.copy(fontSize = (style.fontSize.toPx() * scale).toSp(), letterSpacing = (style.letterSpacing.toPx() * scale).toSp()) }
            Column {
                Row(modifier = Modifier.fillMaxWidth().height(48.dp).selectableGroup()) {
                    pages.forEachIndexed { index, page ->
                        val chosen = page == selected
                        val line = MaterialTheme.colorScheme.onSurfaceVariant
                        Box(
                            modifier = Modifier.weight(widths[index] * scale + spare).fillMaxHeight()
                                .selectable(selected = chosen, role = Role.Tab) { onNavigate(page) }
                                .drawBehind {
                                    if (!chosen) return@drawBehind
                                    val width = widths[index] * scale
                                    val height = 3.dp.toPx()
                                    drawRect(line, Offset((size.width - width) / 2, size.height - height), Size(width, height))
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                page, maxLines = 1, softWrap = false, style = fitted,
                                color = if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

private val TAB_PADDING = 6.dp

/**
 * A page of its own instead of a dialog. Pages with something to save have [buttons] and no main pages
 * ([onNavigate] is null), so that a stray tap cannot discard the input.
 */
@Composable
internal fun PocketDevPage(
    title: String,
    onBack: (() -> Unit)?,
    onNavigate: ((String) -> Unit)? = null,
    /** Why the input cannot be saved, shown above the [buttons]. */
    problem: String? = null,
    buttons: (@Composable RowScope.() -> Unit)? = null,
    feedback: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    onBack?.let { BackHandler(onBack = it) }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.statusBarsPadding()) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    onBack?.let {
                        IconButton(onClick = it) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                    }
                    Text(
                        title, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onNavigate != null) PocketDevTabs(MORE_PAGE, onNavigate) else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .then(if (buttons == null) Modifier.navigationBarsPadding() else Modifier).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
        )
        if (buttons != null) Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                feedback?.let { Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) { it() } }
                problem?.let { Text(it, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp), color = MaterialTheme.colorScheme.error) }
                Row(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically, content = buttons,
                )
            }
        }
    }
}
