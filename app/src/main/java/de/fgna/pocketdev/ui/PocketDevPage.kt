package de.fgna.pocketdev.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.R

/** The same on every page, so that the tabs below do not move. */
internal val HEADER_HEIGHT = 64.dp

internal const val NIGHTSHIFT_PAGE = "Nightshift"
internal const val MORE_PAGE = "More"

/** Nightshift has a main page of its own only if it was turned on in the settings. */
internal val LocalNightshiftShown = staticCompositionLocalOf { false }

/** The main pages, always one tap away. The host owns destination changes. */
@Composable
fun PocketDevTabs(selected: String, onNavigate: (String) -> Unit) {
    val mainPages = listOfNotNull("Overview", "Workspace", NIGHTSHIFT_PAGE.takeIf { LocalNightshiftShown.current }, MORE_PAGE)
    PrimaryTabRow(selectedTabIndex = mainPages.indexOf(selected), containerColor = MaterialTheme.colorScheme.surface, indicator = {
        TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(mainPages.indexOf(selected), matchContentSize = true), width = Dp.Unspecified, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }) {
        mainPages.forEach { page ->
            Tab(
                selected = page == selected, onClick = { onNavigate(page) }, text = { Text(page, maxLines = 1, softWrap = false) },
                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
