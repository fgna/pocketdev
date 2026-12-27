package de.fgna.pocketdev

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ui.QuietButton

/** Saves the command in the field next to it. */
@Composable
internal fun FavoriteStar(project: ProjectConfig, command: String, onFavoriteChange: (String, String, Boolean) -> Unit) {
    val saved = command in project.commandFavorites
    IconToggleButton(checked = saved, onCheckedChange = { onFavoriteChange(project.id, command, it) }) {
        Icon(
            painter = painterResource(if (saved) R.drawable.ic_star else R.drawable.ic_star_border),
            contentDescription = if (saved) "Remove command from favorites" else "Save command to favorites",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Shows nothing while the project has no favorites. */
@Composable
internal fun CommandFavorites(
    project: ProjectConfig,
    canLoad: Boolean,
    onFavoriteChange: (String, String, Boolean) -> Unit,
    onLoad: (String, String) -> Unit,
) {
    var open by remember(project.id) { mutableStateOf(false) }
    if (project.commandFavorites.isNotEmpty()) {
        QuietButton(onClick = { open = true }) { Text("Favorites (${project.commandFavorites.size})") }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Project favorites") },
            text = {
                if (project.commandFavorites.isEmpty()) {
                    Text("Tap the star in the command field to save it for this project.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(project.commandFavorites, key = { it }) { favorite ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                TextButton(
                                    modifier = Modifier.weight(1f),
                                    enabled = canLoad,
                                    onClick = {
                                        onLoad(project.id, favorite)
                                        open = false
                                    },
                                ) {
                                    Text(favorite, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { onFavoriteChange(project.id, favorite, false) }) {
                                    Icon(painterResource(R.drawable.ic_star), contentDescription = "Remove favorite: $favorite")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}
