package com.mochyy.mochymusic.ui.player.menu

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.mochyy.mochymusic.App
import com.mochyy.mochymusic.LocalDatabase
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.LocalSyncUtils
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.api.OpenRouterService
import com.mochyy.mochymusic.api.TranslationProviders
import com.mochyy.mochymusic.constants.AiProviderKey
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.constants.OpenRouterApiKey
import com.mochyy.mochymusic.constants.OpenRouterBaseUrlKey
import com.mochyy.mochymusic.constants.OpenRouterModelKey
import com.mochyy.mochymusic.db.entities.Playlist
import com.mochyy.mochymusic.db.entities.SongEntity
import com.mochyy.mochymusic.playback.voice.SongCommand
import com.mochyy.mochymusic.playback.voice.parseSongCommand
import com.mochyy.mochymusic.playback.voice.uniquePlaylist
import com.mochyy.mochymusic.ui.menu.AddToPlaylistDialog
import com.mochyy.mochymusic.ui.menu.addToPlaylistKeepingSync
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SongAssistantButton(onSearch: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(painterResource(R.drawable.sparks), stringResource(R.string.song_assistant))
    }
    if (open) SongAssistantDialog(onDismiss = { open = false }, onSearch = onSearch)
}

@Composable
internal fun SongAssistantDialog(onDismiss: () -> Unit, onSearch: ((String) -> Unit)?) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val database = LocalDatabase.current
    val sync = LocalSyncUtils.current
    val connection = LocalPlayerConnection.current
    // Keep the song shown on opening, even if playback advances during dictation.
    val song = remember { connection?.mediaMetadata?.value }
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var suggestion by remember(text) { mutableStateOf<SongCommand?>(null) }
    val parsed = remember(text) { parseSongCommand(text) }
    val command = suggestion ?: parsed
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var pickerName by remember { mutableStateOf<String?>(null) }
    val offline by rememberPreference(OfflineModeKey, false)
    val engineId by rememberPreference(AiProviderKey, "OpenRouter")
    val apiKey by rememberPreference(OpenRouterApiKey, "")
    val model by rememberPreference(OpenRouterModelKey, "")
    val baseUrl by rememberPreference(OpenRouterBaseUrlKey, "")
    val provider = TranslationProviders.of(engineId)
    val canAsk = !offline && provider.id == engineId && provider.isAi &&
        (!provider.needsKey || apiKey.isNotBlank()) && (engineId != "Custom" || baseUrl.isNotBlank())

    fun change(value: String) {
        text = value.take(500)
        suggestion = null
        error = null
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(::change)
        }
    }

    // Confirmed writes must outlive the menu. No toggle on an already liked song.
    fun save(destination: Playlist?) {
        val track = song ?: return
        if (busy) return
        busy = true
        app.applicationScope.launch(Dispatchers.IO) {
            val message = try {
                if (destination == null) {
                    var liked: SongEntity? = null
                    database.withTransaction {
                        insert(track)
                        val stored = checkNotNull(getSongByIdBlocking(track.id)).song
                        if (!stored.liked) {
                            val updated = stored.toggleLike()
                            update(updated)
                            liked = updated
                        }
                    }
                    liked?.let { sync.likeSong(it) }
                    if (liked == null) R.string.assistant_already_liked else R.string.assistant_saved
                } else {
                    val ids = listOf(track.id)
                    if (database.playlistDuplicates(destination.id, ids).isNotEmpty()) {
                        R.string.assistant_already_added
                    } else {
                        database.withTransaction { insert(track) }
                        addToPlaylistKeepingSync(app, database, destination, ids)
                        null // The standard playlist toast includes Undo when available.
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                R.string.assistant_save_failed
            }
            if (message != null) withContext(Dispatchers.Main) {
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
        onDismiss()
    }

    val name = pickerName
    if (name != null && song != null) {
        AddToPlaylistDialog(
            isVisible = true,
            initialTextFieldValue = name,
            onGetSong = { listOf(song.id) },
            onChooseDestination = { save(it) },
            onDismiss = onDismiss,
            topSongId = song.id,
            topSongArtworkUrl = song.thumbnailUrl,
        )
        return
    }

    fun applyCommand() {
        if (busy) return
        when (command) {
            SongCommand.Favorite -> save(null)
            is SongCommand.Playlist -> {
                if (command.name.isEmpty()) {
                    pickerName = ""
                    return
                }
                busy = true
                scope.launch {
                    try {
                        val match = withContext(Dispatchers.IO) {
                            database.playlistsByCreateDateAsc().first().uniquePlaylist(command.name) { it.title }
                        }
                        busy = false
                        if (match == null) pickerName = command.name else save(match)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        busy = false
                        error = R.string.assistant_save_failed
                    }
                }
            }
            is SongCommand.Search -> {
                onDismiss()
                onSearch?.invoke(command.query)
            }
            null -> Unit
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.song_assistant)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    song?.let { it.title + " · " + it.artists.joinToString { artist -> artist.name } }
                        ?: stringResource(R.string.assistant_no_song),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                )
                OutlinedTextField(
                    value = text, onValueChange = ::change, enabled = !busy, maxLines = 4,
                    label = { Text(stringResource(R.string.assistant_request)) },
                    placeholder = { Text(stringResource(R.string.assistant_example)) },
                    trailingIcon = {
                        IconButton(enabled = !busy, onClick = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            runCatching { speech.launch(intent) }.onFailure { error = R.string.assistant_voice_failed }
                        }) {
                            Icon(painterResource(R.drawable.mic), stringResource(R.string.assistant_voice))
                        }
                    },
                )
                if (song != null) Row {
                    TextButton(enabled = !busy, onClick = { change("♥") }) {
                        Text(stringResource(R.string.liked_songs))
                    }
                    TextButton(enabled = !busy, onClick = { pickerName = "" }) {
                        Text(stringResource(R.string.playlists))
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                val description = when (command) {
                    SongCommand.Favorite -> stringResource(R.string.assistant_like)
                    is SongCommand.Playlist -> if (command.name.isBlank()) stringResource(R.string.add_to_playlist)
                        else stringResource(R.string.assistant_playlist, command.name)
                    is SongCommand.Search -> stringResource(R.string.assistant_find, command.query)
                    null -> stringResource(R.string.assistant_help)
                }
                Text(description, style = MaterialTheme.typography.bodyMedium)
                if (canAsk && text != "♥") {
                    TextButton(enabled = !busy && text.isNotBlank(), onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                suggestion = OpenRouterService.suggestCommand(text, engineId, apiKey, baseUrl, model)
                                if (suggestion == null) error = R.string.assistant_unknown
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                error = R.string.assistant_ai_failed
                            } finally {
                                busy = false
                            }
                        }
                    }) {
                        Text(stringResource(R.string.assistant_ask, provider.label))
                    }
                } else if (!canAsk && !offline) {
                    Text(stringResource(R.string.assistant_setup), style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && when (command) {
                    null -> false
                    is SongCommand.Search -> onSearch != null
                    else -> song != null
                },
                onClick = ::applyCommand,
            ) {
                Text(stringResource(if (command is SongCommand.Search) R.string.search else R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
