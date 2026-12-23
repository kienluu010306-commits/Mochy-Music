package com.mochyy.mochymusic.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.datastore.preferences.core.edit
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.GeminiClient
import com.mochyy.mochymusic.ai.GeminiFailure
import com.mochyy.mochymusic.constants.GeminiApiKey
import com.mochyy.mochymusic.constants.GeminiEnabledKey
import com.mochyy.mochymusic.constants.GeminiModelKey
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GeminiSettings(onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val (enabled, setEnabled) = rememberPreference(GeminiEnabledKey, false)
    val (model, setModel) = rememberPreference(GeminiModelKey, GeminiClient.models.first())
    val saved by rememberPreference(GeminiApiKey, "")
    // Never prefill the stored secret or put a draft in a saved instance state bundle.
    var draft by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }

    fun perform(test: Boolean, key: String) {
        if (busy) return
        if ((test || key.isNotEmpty()) && !GeminiClient.validKey(key)) {
            status = R.string.gemini_invalid
            return
        }
        busy = true
        status = null
        scope.launch {
            try {
                if (test) {
                    GeminiClient.test(context, key, model)
                    status = R.string.gemini_connected
                } else {
                    withContext(Dispatchers.IO) {
                        context.dataStore.edit {
                            if (key.isEmpty()) {
                                it.remove(GeminiApiKey)
                                it[GeminiEnabledKey] = false
                            } else {
                                it[GeminiApiKey] = key
                            }
                        }
                    }
                    draft = ""
                    visible = false
                    status = if (key.isEmpty()) R.string.gemini_deleted else R.string.gemini_saved
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeminiFailure) {
                status = e.label
            } catch (_: Exception) {
                status = if (test) R.string.gemini_error else R.string.gemini_storage_error
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.gemini_settings)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.gemini_enable), Modifier.weight(1f))
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            status = null
                            setEnabled(it)
                        },
                        enabled = !busy,
                    )
                }
                Text(stringResource(R.string.gemini_privacy), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        if (it.length <= 256) {
                            draft = it
                            status = null
                        }
                    },
                    enabled = !busy,
                    label = { Text("Gemini API Key") },
                    supportingText = { if (saved.isNotBlank()) Text(stringResource(R.string.gemini_saved)) },
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    trailingIcon = {
                        TextButton(onClick = { visible = !visible }) {
                            Text(stringResource(if (visible) R.string.gemini_hide else R.string.gemini_show))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { perform(false, draft.trim()) }, enabled = !busy && draft.isNotBlank()) {
                        Text(stringResource(R.string.save))
                    }
                    TextButton(onClick = { perform(false, "") }, enabled = !busy && saved.isNotBlank()) {
                        Text(stringResource(R.string.gemini_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(stringResource(R.string.gemini_model), style = MaterialTheme.typography.titleSmall)
                GeminiClient.models.forEach { option ->
                    val selected = model == option
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, enabled = !busy, role = Role.RadioButton) {
                            status = null
                            setModel(option)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected, onClick = null, enabled = !busy)
                        Text(option)
                    }
                }
                TextButton(
                    onClick = { perform(true, draft.trim().ifEmpty { saved }) },
                    enabled = enabled && !busy && (draft.isNotBlank() || saved.isNotBlank()),
                ) { Text(stringResource(R.string.gemini_test)) }
                if (busy) Text(stringResource(R.string.gemini_wait))
                else status?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}
