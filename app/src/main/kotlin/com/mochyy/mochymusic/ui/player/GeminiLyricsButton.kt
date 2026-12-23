package com.mochyy.mochymusic.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.GeminiClient
import com.mochyy.mochymusic.ai.GeminiFailure
import com.mochyy.mochymusic.constants.GeminiEnabledKey
import com.mochyy.mochymusic.lyrics.LyricsEntry
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GeminiLyricsButton(song: MediaMetadata?, lines: List<LyricsEntry>, modifier: Modifier = Modifier) {
    val enabled by rememberPreference(GeminiEnabledKey, false)
    if (!enabled || song == null || lines.isEmpty()) return
    val context = LocalContext.current.applicationContext
    var showing by remember(song.id) { mutableStateOf(false) }
    FilledTonalButton(onClick = { showing = true }, modifier = modifier.heightIn(min = 48.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.sparks), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.gemini_translate))
        }
    }
    if (!showing) return

    var result by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(song.id) {
        try {
            result = withContext(Dispatchers.IO) { GeminiClient.forSong(context, song, lines).lines() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeminiFailure) {
            error = e.label
        } catch (_: Exception) {
            error = R.string.gemini_error
        }
    }
    AlertDialog(
        onDismissRequest = { showing = false },
        title = { Text(song.title, maxLines = 2) },
        text = {
            val translation = result
            val problem = error
            when {
                problem != null -> Text(stringResource(problem))
                translation != null -> LazyColumn {
                    itemsIndexed(translation, key = { index, _ -> index }) { _, line -> Text(line) }
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.gemini_wait))
                }
            }
        },
        confirmButton = { TextButton(onClick = { showing = false }) { Text(stringResource(R.string.done)) } },
    )
}
