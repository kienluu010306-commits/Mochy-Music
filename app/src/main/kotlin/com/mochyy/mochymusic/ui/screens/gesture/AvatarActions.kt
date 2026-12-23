package com.mochyy.mochymusic.ui.screens.gesture

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.constants.UsernameKey
import com.mochyy.mochymusic.ui.component.LocalZoomOutOverlayState
import com.mochyy.mochymusic.ui.screens.profile.ProfileStore
import com.mochyy.mochymusic.ui.screens.profile.showEditProfileSheet
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AvatarActions() {
    val popup = LocalZoomOutOverlayState.current
    val name by rememberPreference(UsernameKey, "")
    val photo by rememberPreference(ProfilePicUriKey, "")
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        TextButton(onClick = { popup.showEditProfileSheet(name, ProfileStore.toCoilModel(photo)) }) {
            Text(stringResource(R.string.avatar_edit), color = Color.White)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) PhotoShortcutButton()
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun PhotoShortcutButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun failed() = Toast.makeText(context, R.string.avatar_shortcut_failed, Toast.LENGTH_LONG).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val message = withContext(Dispatchers.IO) { setPhotoShortcut(context, uri) }
                if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed()
            } finally {
                busy = false
            }
        }
    }
    TextButton(
        enabled = !busy,
        onClick = {
            runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                .onFailure { failed() }
        },
    ) {
        Text(stringResource(R.string.avatar_shortcut), color = Color.White)
    }
    Text(stringResource(R.string.avatar_shortcut_hint), color = Color.White.copy(alpha = 0.72f))
}

// One stable shortcut per install. Never disable a launcher alias or retain access to the photo.
@RequiresApi(Build.VERSION_CODES.O)
private suspend fun setPhotoShortcut(context: Context, uri: Uri): Int? {
    val manager = context.getSystemService(ShortcutManager::class.java) ?: return R.string.avatar_shortcut_failed
    val id = "uikie_photo"
    val pinned = manager.pinnedShortcuts.any { it.id == id }
    if (!pinned && !manager.isRequestPinShortcutSupported) return R.string.avatar_shortcut_unsupported
    val size = minOf(manager.iconMaxWidth, manager.iconMaxHeight, 384).coerceAtLeast(1)
    val request = ImageRequest.Builder(context)
        .data(uri).size(size, size).scale(Scale.FILL).allowHardware(false).build()
    val source = context.imageLoader.execute(request).image?.toBitmap() ?: return R.string.avatar_shortcut_failed
    val square = ThumbnailUtils.extractThumbnail(source, size, size)
    val shortcut = ShortcutInfo.Builder(context, id)
        .setShortLabel(context.getString(R.string.app_name))
        .setIcon(Icon.createWithBitmap(square))
        .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        .build()
    return when {
        pinned && manager.updateShortcuts(listOf(shortcut)) -> R.string.avatar_shortcut_updated
        !pinned && manager.requestPinShortcut(shortcut, null) -> null // The launcher asks for confirmation.
        else -> R.string.avatar_shortcut_failed
    }
}
