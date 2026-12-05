package com.boom.harmix.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.EmberRed
import com.boom.harmix.ui.theme.MidnightBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.theme.SunsetGold

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongOptionsBottomSheet(
    item: StreamItem,
    isGuest: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    onRemoveFromQueue: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = com.boom.harmix.ui.theme.Charcoal
    ) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Text(
                text = item.title,
                color = Bone,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )

            OptionRow(
                icon = Icons.Filled.PlaylistPlay,
                label = "Play Next",
                onClick = { onPlayNext(item); onDismiss() }
            )
            OptionRow(
                icon = Icons.Filled.QueueMusic,
                label = "Add to Queue",
                onClick = { onAddToQueue(item); onDismiss() }
            )

            if (!isGuest) {
                OptionRow(
                    icon = Icons.Filled.PlaylistAdd,
                    label = "Add to Playlist",
                    onClick = { onAddToPlaylistRequest(item); onDismiss() }
                )
            }

            OptionRow(
                icon = Icons.Filled.Share,
                label = "Share",
                onClick = {
                    copyLinkToClipboard(context, item.url)
                    onDismiss()
                }
            )

            if (onRemoveFromPlaylist != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onRemoveFromPlaylist()
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Remove from playlist",
                        tint = EmberRed
                    )
                    Text(
                        text = "Remove from Playlist",
                        color = EmberRed,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 16.dp)
                    )
                }
            }

            if (onRemoveFromQueue != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onRemoveFromQueue()
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Remove from queue",
                        tint = EmberRed
                    )
                    Text(
                        text = "Remove from Queue",
                        color = EmberRed,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = SunsetGold)
        Text(
            text = label,
            color = Bone,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}

private fun copyLinkToClipboard(context: Context, url: String) {
    val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboardManager.setPrimaryClip(ClipData.newPlainText("Harmix song link", url))
    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
}

/** Options for a song that already lives inside a playlist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSongOptionsSheet(
    song: StreamItem,
    onDismiss: () -> Unit,
    onAddToQueue: () -> Unit,
    onRemove: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MidnightBlack) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Text(
                text = song.title,
                color = Bone,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )
            OptionRow(
                icon = Icons.Filled.QueueMusic,
                label = "Add to queue",
                onClick = onAddToQueue
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(imageVector = Icons.Filled.Delete, contentDescription = "Remove", tint = EmberRed)
                Text(
                    text = "Remove from playlist",
                    color = EmberRed,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
        }
    }
}

/**
 * Tailored options sheet for a song that is ALREADY in the playback queue.
 * Omits redundant "Add to Queue" and only shows queue-relevant actions:
 * Add to Playlist, Like/Unlike, Move to Play Next (when not current/already next),
 * Share, and Remove from Queue.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSongOptionsSheet(
    item: StreamItem,
    isGuest: Boolean,
    isLiked: Boolean,
    canMoveToNext: Boolean,
    canRemove: Boolean,
    onDismiss: () -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    onToggleLike: (StreamItem) -> Unit,
    onMoveToNext: () -> Unit,
    onRemoveFromQueue: () -> Unit
) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = com.boom.harmix.ui.theme.Charcoal
    ) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Text(
                text = item.title,
                color = Bone,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )

            if (!isGuest) {
                OptionRow(
                    icon = Icons.Filled.PlaylistAdd,
                    label = "Add to Playlist",
                    onClick = { onAddToPlaylistRequest(item); onDismiss() }
                )
                OptionRow(
                    icon = if (isLiked) androidx.compose.material.icons.Icons.Filled.Favorite
                    else androidx.compose.material.icons.Icons.Filled.FavoriteBorder,
                    label = if (isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                    onClick = { onToggleLike(item); onDismiss() }
                )
            }

            if (canMoveToNext) {
                OptionRow(
                    icon = Icons.Filled.PlaylistPlay,
                    label = "Move to Play Next",
                    onClick = { onMoveToNext(); onDismiss() }
                )
            }

            OptionRow(
                icon = Icons.Filled.Share,
                label = "Share",
                onClick = {
                    copyLinkToClipboard(context, item.url)
                    onDismiss()
                }
            )

            if (canRemove) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onRemoveFromQueue()
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "Remove from queue",
                        tint = EmberRed
                    )
                    Text(
                        text = "Remove from Queue",
                        color = EmberRed,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 16.dp)
                    )
                }
            }
        }
    }
}
