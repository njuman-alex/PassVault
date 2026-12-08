@file:OptIn(ExperimentalMaterial3Api::class)

package com.c0dex.passvault.ui.settings

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.c0dex.passvault.data.SettingsPrefs
import com.c0dex.passvault.data.SyncHelper
import com.c0dex.passvault.data.VaultFileStore
import com.c0dex.passvault.data.VaultRepository   // D-036
import com.c0dex.passvault.session.SessionManager
import com.c0dex.passvault.ui.theme.PassVaultTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import com.c0dex.core.merge.VaultMerger
import com.c0dex.core.util.TimeFormat
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val idleMinutes: Int = 5,
    val clipboardSeconds: Int = 30,
    val graceSeconds: Int = 0,
    val vaultName: String? = null,
    val mergeMsg: String? = null,
    val tombstones: Int = 0,          // D-036
    val tombstonesTotal: Int = 0,
    val compactMsg: String? = null    // D-036
)

private val IDLE_PRESETS = listOf(1, 5, 15, 30, 60, 0)
private val CLIP_PRESETS = listOf(10, 30, 60, 0)
// было: private val GRACE_PRESETS = listOf(0, 30, 60)
private val GRACE_PRESETS = listOf(0, -1)   // D-038: 0 = сразу, -1 = не лочить

@Composable
fun SettingsContent(
    state: SettingsUiState,
    onIdle: (Int) -> Unit,
    onClipboard: (Int) -> Unit,
    onGrace: (Int) -> Unit,
    onChangeMaster: () -> Unit,
    onLock: () -> Unit,
    onChangeVault: () -> Unit,
    onBack: () -> Unit,
    onMergeConflict: () -> Unit = {},
    onCompact: () -> Unit = {}   // D-036
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } }
            )
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Text("Безопасность", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onChangeMaster) { Text("Сменить мастер-пароль") }
                OutlinedButton(onClick = onLock) { Text("Заблокировать") }
            }

            Text("Автолок при бездействии", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IDLE_PRESETS.forEach { m ->
                    FilterChip(selected = state.idleMinutes == m, onClick = { onIdle(m) }, label = { Text(if (m == 0) "∞" else "$m м") })
                }
            }

            Text("Очистка буфера обмена", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CLIP_PRESETS.forEach { s ->
                    FilterChip(selected = state.clipboardSeconds == s, onClick = { onClipboard(s) }, label = { Text(if (s == 0) "∞" else "$s с") })
                }
            }

//            Text("Лок при уходе в фон", style = MaterialTheme.typography.titleMedium)
//            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
//                GRACE_PRESETS.forEach { s ->
//                    FilterChip(selected = state.graceSeconds == s, onClick = { onGrace(s) }, label = { Text(if (s == 0) "сразу" else "$s с") })
//                }
//            }
            Text("Лок при уходе в фон", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GRACE_PRESETS.forEach { s ->
                    // было: label = { Text(if (s == 0) "сразу" else "$s с") }
                    FilterChip(
                        selected = state.graceSeconds == s,
                        onClick = { onGrace(s) },
                        label = { Text(if (s == 0) "Сразу" else "Не блокировать") }   // D-038
                    )
                }
            }
            // D-038: честное предупреждение про полностью выключенный автолок
            if (state.graceSeconds != 0 && state.idleMinutes == 0) {
                Text(
                    "Автолок выключен полностью — остаётся только ручной лок.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Text("Файл-сейф", style = MaterialTheme.typography.titleMedium)
            Text("Текущий: ${state.vaultName ?: "не выбран"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onChangeVault) { Text("Закрыть и выбрать другой файл") }
            OutlinedButton(onClick = onMergeConflict) { Text("Слить конфликт-копию…") }
            if (state.mergeMsg != null) {
                Text(state.mergeMsg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // D-036: обслуживание сейфа — ручное уплотнение старых меток удаления
            Text("Обслуживание", style = MaterialTheme.typography.titleMedium)
            // было: Text("Меток удаления: ${state.tombstones}", ...)
            Text("Меток удаления: ${state.tombstonesTotal} (к уплотнению: ${state.tombstones})", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onCompact, enabled = state.tombstones > 0) { Text("Уплотнить сейф") }
            if (state.compactMsg != null) {
                Text(state.compactMsg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun SettingsScreen(
    session: SessionManager,
    store: VaultFileStore,
    prefs: SettingsPrefs,
    onBack: () -> Unit
) {
    var idleMin by remember { mutableIntStateOf((prefs.idleTimeoutMs / 60_000).toInt()) }
    var clipSec by remember { mutableIntStateOf((prefs.clipboardTimeoutMs / 1_000).toInt()) }
    // было: var graceSec by remember { mutableIntStateOf((prefs.backgroundGraceMs / 1_000).toInt()) }
    var graceSec by remember { mutableIntStateOf(if (prefs.backgroundGraceMs == 0L) 0 else -1) }   // D-038

    var showMaster by remember { mutableStateOf(false) }
    var newM by remember { mutableStateOf("") }
    var confM by remember { mutableStateOf("") }
    var masterError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var rotating by remember { mutableStateOf(false) }   // D-040

    val sync = remember { SyncHelper(session, store) }
    var mergeMsg by remember { mutableStateOf<String?>(null) }
    // D-037: превью слияния
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var mergePreview by remember { mutableStateOf<VaultMerger.MergePreview?>(null) }

    // D-036: уплотнение tombstone-ов
    val repo = remember { VaultRepository(session) }
    var tombstones by remember { mutableIntStateOf(repo.compactableCount()) }
    var tombstonesTotal by remember { mutableIntStateOf(repo.tombstoneCount()) }
    var showCompact by remember { mutableStateOf(false) }
    var compactMsg by remember { mutableStateOf<String?>(null) }

    val pickConflict = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // было: session.endExternalActivity()
        // было: session.notePickerReturned()   // D-023: и выбор, и отмена = «пикер вернулся»
        // D-023-fix: флаг не нужен, решение принимает onForeground по pickerFlow
        uri?.let {
            when (val r = sync.previewConflict(it)) {   // D-037: сначала превью
                is SyncHelper.PreviewResult.Ready -> { pendingUri = it; mergePreview = r.preview }
                SyncHelper.PreviewResult.Locked -> mergeMsg = "Сначала разблокируйте vault"
                SyncHelper.PreviewResult.ReadFail -> mergeMsg = "Не удалось прочитать копию"
                SyncHelper.PreviewResult.ParseFail -> mergeMsg = "Копия повреждена или не .qdex"
                SyncHelper.PreviewResult.ForeignFile -> mergeMsg = "Копия из другого сейфа или все записи битые"
            }
        }
    }
    val context = LocalContext.current


    SettingsContent(
        state = SettingsUiState(
            idleMinutes = idleMin,
            clipboardSeconds = clipSec,
            graceSeconds = graceSec,
            //vaultName = prefs.vaultUri?.let { Uri.parse(it).lastPathSegment },
            // было:
// vaultName = prefs.vaultUri?.let { s ->
//     val u = Uri.parse(s)
//     DocumentFile.fromSingleUri(context, u)?.name ?: u.lastPathSegment
// },
            vaultName = prefs.vaultUri?.let { s ->
                val u = Uri.parse(s)
                val name = DocumentFile.fromSingleUri(context, u)?.name ?: u.lastPathSegment
                // SAF: parentFile у single-uri = null, папку берём из document-id
                // "primary:Documents/PassVault/mainvault.qdex" → "Documents/PassVault"
                val folder = runCatching {
                    DocumentsContract.getDocumentId(u)
                        .substringAfter(':', "")
                        .substringBeforeLast('/', "")
                }.getOrNull().orEmpty()
                if (folder.isNotEmpty()) "$folder/$name" else name
            },
            mergeMsg = mergeMsg,
            tombstones = tombstones,     // D-036
            tombstonesTotal = tombstonesTotal,
            compactMsg = compactMsg      // D-036
        ),
        onIdle = { idleMin = it; prefs.idleTimeoutMs = it * 60_000L; session.touch() },
        onClipboard = { clipSec = it; prefs.clipboardTimeoutMs = it * 1_000L; session.touch() },
        // было: onGrace = { graceSec = it; prefs.backgroundGraceMs = it * 1_000L; session.touch() },
        onGrace = { graceSec = it; prefs.backgroundGraceMs = if (it == 0) 0L else -1L; session.touch() },   // D-038
        onChangeMaster = { showMaster = true },
        onLock = { session.lock() },
        onChangeVault = { prefs.vaultUri = null; session.lock() },
        onBack = onBack,
        //onMergeConflict = { pickConflict.launch(arrayOf("*/*")) }
        onMergeConflict = { session.beginExternalActivity(); pickConflict.launch(arrayOf("*/*")) },
        onCompact = { showCompact = true }   // D-036
    )

    if (showMaster) {
        DisposableEffect(Unit) { session.beginDialog(); onDispose { session.endDialog() } }   // D-031
        AlertDialog(
            // было: onDismissRequest = { showMaster = false },
            onDismissRequest = { if (!rotating) showMaster = false },   // D-041-fix: не закрываем посреди ротации
            title = { Text("Смена мастер-пароля") },
            text = {
                Column {
                    Text("Записи не перешифровываются — меняется только обёртка ключа.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    // было: onValueChange = { newM = it; masterError = null }
                    OutlinedTextField(value = newM, onValueChange = { newM = it; masterError = null; session.touch() }, label = { Text("Новый мастер-пароль") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())   // D-036: паритет с десктопом
                    Spacer(Modifier.height(8.dp))
                    // было: onValueChange = { confM = it; masterError = null }
                    OutlinedTextField(value = confM, onValueChange = { confM = it; masterError = null; session.touch() }, label = { Text("Повторите") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())   // D-036
                    if (masterError != null) Text(masterError!!, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (newM != confM) { masterError = "Пароли не совпадают"; return@Button }
                    if (rotating) return@Button
                    rotating = true
                    val m = newM.toCharArray()
                    newM = ""; confM = ""
                    scope.launch {
                        // D-040: Argon2 вне main; wrap/запись — на main
                        val r = try {
                            withContext(Dispatchers.Default) { session.prepareRotation(m) }
                        } catch (e: Exception) { null }
                        catch (e: OutOfMemoryError) { null }
                        val ok = r?.let { session.rotateMaster(it) } ?: false
                        rotating = false
                        if (ok) showMaster = false
                        else masterError = if (r == null) "Не хватило памяти для вычисления ключа"
                        else "Не удалось сохранить"
                    }
                }, enabled = !rotating && newM.isNotEmpty() && confM.isNotEmpty()) {
                    Text(if (rotating) "Меняю…" else "Сменить")
                }
            },
            // было: dismissButton = { TextButton(onClick = { showMaster = false }) { Text("Отмена") } }
            dismissButton = {
                TextButton(onClick = { showMaster = false }, enabled = !rotating) { Text("Отмена") }   // D-041-fix
            }
        )
    }

    // D-036: подтверждение уплотнения; DisposableEffect — сосед AlertDialog, не его аргумент (D-031)
    if (showCompact) {
        DisposableEffect(Unit) { session.beginDialog(); onDispose { session.endDialog() } }
        AlertDialog(
            onDismissRequest = { showCompact = false },
            title = { Text("Уплотнить сейф?") },
            text = {
                Column {
                    Text(
                        "Будет физически удалено $tombstones меток удаления старше " +
                                "${VaultMerger.TOMBSTONE_HORIZON_MS / 86_400_000L} дней. Сами пароли не затрагиваются."
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Сначала синхронизируй оба устройства — иначе удалённые записи " +
                                "вернутся из старой копии.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val n = repo.compactTombstones()
                    compactMsg = when {
                        n < 0 -> "Не удалось записать результат"
                        n == 0 -> "Нечего уплотнять"
                        else -> "Удалено меток: $n"
                    }
                    tombstones = repo.compactableCount()
                    tombstonesTotal = repo.tombstoneCount()   // D-036-fix: общий счётчик не залипает
                    showCompact = false
                }) { Text("Уплотнить") }
            },
            dismissButton = { TextButton(onClick = { showCompact = false }) { Text("Отмена") } }
        )
    }
    // D-037: подтверждение слияния; DisposableEffect — сосед AlertDialog (D-031)
    val mp = mergePreview
    if (mp != null) {
        DisposableEffect(Unit) { session.beginDialog(); onDispose { session.endDialog() } }
        AlertDialog(
            onDismissRequest = { mergePreview = null; pendingUri = null },
            title = { Text("Слить конфликт-копию?") },
            text = {
                Column {
                    Text("Добавится: ${mp.added}   Обновится: ${mp.updated}   Удалится: ${mp.removed}")
                    Text("В локальном сейфе новее: ${mp.localWins}   Без изменений: ${mp.unchanged}" +
                            if (mp.unreadable > 0) "   Битых: ${mp.unreadable}" else "",
                        style = MaterialTheme.typography.bodySmall)
                    // D-037-fix: показываем уже синхронизированные метки — цифры сходятся
                    if (mp.syncedTombstones > 0) {
                        Text("Уже одинаковых меток удаления: ${mp.syncedTombstones}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Спорные — только различающиеся записи; одинаковые учтены в «Без изменений».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)

                    // D-037-fix: метки удаления не выдаём за живые спорные записи
                    // было: if (mp.rows.isNotEmpty()) { ... items(mp.rows.take(50)) ... }
                    val live = mp.rows.filterNot { it.tombstoneOnly }
                    val marks = mp.rows.count { it.tombstoneOnly }
                    if (live.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Спорные записи:", style = MaterialTheme.typography.titleSmall)
                        LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            items(live.take(50), key = { it.id }) { r ->
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    Text(r.description, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${TimeFormat.human(r.localUpdatedAt)} → ${TimeFormat.human(r.otherUpdatedAt)}  " +
                                                // было: LOCAL -> "остаётся наша"; OTHER -> if (deleted) ...
                                                when {
                                                    r.winner == VaultMerger.Side.UNREADABLE -> "битая запись"
                                                    r.resurrects -> "⚠ воскреснет: копия новее"
                                                    r.winner == VaultMerger.Side.OTHER ->
                                                        if (r.deleted) "удалится (копия)" else "победит копия"
                                                    r.deleted -> "остаётся удалённой"
                                                    else -> "остаётся наша"
                                                },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (r.resurrects) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (live.size > 50) Text("…и ещё ${live.size - 50}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (marks > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Метки удаления: $marks — самих записей уже нет, сверяются только даты удаления.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val u = pendingUri
                    mergeMsg = if (u == null) "Файл не выбран" else when (sync.mergeConflict(u)) {
                        SyncHelper.Result.Ok -> "Слито успешно ✓"
                        SyncHelper.Result.Locked -> "Сначала разблокируйте vault"
                        SyncHelper.Result.ReadFail -> "Не удалось прочитать копию"
                        SyncHelper.Result.ParseFail -> "Копия повреждена или не .qdex"
                        SyncHelper.Result.WriteFail -> "Не удалось записать результат"
                        SyncHelper.Result.ForeignFile -> "Копия из другого сейфа или все записи битые"
                    }
                    mergePreview = null; pendingUri = null
                }, enabled = mp.changed > 0) { Text("Слить") }
            },
            dismissButton = { TextButton(onClick = { mergePreview = null; pendingUri = null }) { Text("Отмена") } }
        )
    }
}

@Preview(showBackground = true, name = "Settings")
@Composable
private fun SettingsPreview() = PassVaultTheme {
    SettingsContent(SettingsUiState(vaultName = "vault.qdex"), {}, {}, {}, {}, {}, {}, {})
}