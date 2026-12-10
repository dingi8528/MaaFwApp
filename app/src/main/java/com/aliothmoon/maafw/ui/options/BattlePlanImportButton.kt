package com.aliothmoon.maafw.ui.options

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.i18n.UiText
import com.aliothmoon.maafw.i18n.asString
import com.aliothmoon.maafw.i18n.uiTextOf
import com.aliothmoon.maafw.project.BattlePlanImport
import com.aliothmoon.maafw.project.BattlePlanImportException
import com.aliothmoon.maafw.ui.components.MaaOutlinedButton
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
internal fun BattlePlanImportButton(enabled: Boolean, onImported: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val importer = remember(context) { BattlePlanImport(context) }
    val currentOnImported by rememberUpdatedState(onImported)
    val currentEnabled by rememberUpdatedState(enabled)
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<BattlePlanImport.Plan?>(null) }
    var error by remember { mutableStateOf<UiText?>(null) }

    suspend fun importOperation(fallback: Int, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: BattlePlanImportException) {
            error = uiTextOf(e.messageId, *e.args)
        } catch (_: IOException) {
            error = uiTextOf(fallback)
        } catch (_: SecurityException) {
            error = uiTextOf(fallback)
        } finally {
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || !currentEnabled) {
            busy = false
        } else {
            busy = true
            scope.launch {
                importOperation(R.string.battle_plan_unreadable) { preview = importer.read(uri) }
            }
        }
    }

    MaaOutlinedButton(
        enabled = enabled && !busy,
        onClick = {
            focus.clearFocus()
            error = null
            busy = true
            try {
                // File providers may label JSON as text/plain or application/octet-stream.
                picker.launch(arrayOf("image/*", "application/json", "text/plain", "application/octet-stream"))
            } catch (_: ActivityNotFoundException) {
                busy = false
                error = uiTextOf(R.string.config_picker_unavailable)
            }
        },
    ) {
        Text(stringResource(if (busy) R.string.battle_plan_processing else R.string.battle_plan_import))
    }

    preview?.let { plan ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text(stringResource(R.string.battle_plan_preview)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val members = plan.members.map { it.asString() }
                    Text(plan.title ?: stringResource(R.string.battle_plan_untitled), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.battle_plan_front, members.take(3).joinToString(" / ")))
                    Text(stringResource(R.string.battle_plan_back, members.drop(3).joinToString(" / ")))
                    if (plan.turnCount == 0) {
                        Text(stringResource(R.string.battle_plan_no_turns))
                    } else {
                        Text(stringResource(R.string.battle_plan_turns, plan.turnCount))
                        plan.turns.forEachIndexed { index, summary ->
                            Text(stringResource(R.string.battle_plan_turn, index + 1, summary.asString()))
                        }
                        if (plan.turnCount > plan.turns.size) {
                            Text(stringResource(R.string.battle_plan_more_turns, plan.turnCount - plan.turns.size))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = enabled && !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            importOperation(R.string.battle_plan_save_failed) {
                                val fileName = importer.save(plan)
                                preview = null
                                if (currentEnabled) currentOnImported(fileName)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.battle_plan_confirm)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { preview = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(stringResource(R.string.battle_plan_import_failed)) },
            text = { Text(message.asString()) },
            confirmButton = {
                TextButton(onClick = { error = null }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}
