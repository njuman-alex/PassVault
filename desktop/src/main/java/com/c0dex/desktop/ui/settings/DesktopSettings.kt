package com.c0dex.desktop.ui.settings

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect   // D-031
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.c0dex.desktop.data.DesktopPrefs
import com.c0dex.desktop.data.DesktopRepository   // D-036
import com.c0dex.desktop.data.DesktopSync
import com.c0dex.desktop.session.DesktopSession
import com.c0dex.desktop.ui.chooseFile
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import com.c0dex.core.merge.VaultMerger
import com.c0dex.core.util.TimeFormat
import java.nio.file.Path
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val IDLE_PRESETS = listOf(1, 5, 15, 30, 60, 0)
private val CLIP_PRESETS = listOf(10, 30, 60, 0)
// было: private val GRACE_PRESETS = listOf(0, 30, 60)
private val GRACE_PRESETS = listOf(0, -1)   // D-038

@Composable
fun SettingsPane(session: DesktopSession, prefs: DesktopPrefs, onBack: () -> Unit) {
    var idleMin by remember { mutableStateOf((prefs.idleMs / 60_000).toInt()) }
    var clipSec by remember { mutableStateOf((prefs.clipboardMs / 1_000).toInt()) }
    // было: var graceSec by remember { mutableStateOf((prefs.graceMs / 1_000).toInt()) }
    var graceSec by remember { mutableStateOf(if (prefs.graceMs == 0L) 0 else -1) }   // D-038

    var showMaster by remember { mutableStateOf(false) }
    var newM by remember { mutableStateOf("") }
    var confM by remember { mutableStateOf("") }
    var masterError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var rotating by remember { mutableStateOf(false) }   // D-040

    var mergeMsg by remember { mutableStateOf<String?>(null) }
    // D-037: превью слияния
    var pendingPath by remember { mutableStateOf<Path?>(null) }
    var mergePreview by remember { mutableStateOf<VaultMerger.MergePreview?>(null) }

    //val vaultName = prefs.vaultPath?.let { Path.of(it).fileName.toString() }
    val vaultName = prefs.vaultPath
    val sync = remember { DesktopSync(session) }

    // D-036: уплотнение tombstone-ов
    val repo = remember { DesktopRepository(session) }
    var tombstones by remember { mutableStateOf(repo.compactableCount()) }
    var tombstonesTotal by remember { mutableStateOf(repo.tombstoneCount()) }
    var showCompact by remember { mutableStateOf(false) }
    var compactMsg by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row {
            //TextButton(onClick = onBack) { Text("← Назад") }
            Text("Настройки", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }

        Text("Безопасность", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showMaster = true }) { Text("Сменить мастер-пароль") }
            OutlinedButton(onClick = { session.lock() }) { Text("Заблокировать") }
        }

        Text("Автолок при бездействии", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IDLE_PRESETS.forEach { m ->
                // было: onClick = { idleMin = m; prefs.idleMs = m * 60_000L }
                FilterChip(selected = idleMin == m, onClick = { idleMin = m; prefs.idleMs = m * 60_000L; session.touch() }, label = { Text(if (m == 0) "∞" else "$m м") })   // D-031: клик = активность
            }
        }

        Text("Очистка буфера обмена", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CLIP_PRESETS.forEach { s ->
                // было: onClick = { clipSec = s; prefs.clipboardMs = s * 1_000L }
                FilterChip(selected = clipSec == s, onClick = { clipSec = s; prefs.clipboardMs = s * 1_000L; session.touch() }, label = { Text(if (s == 0) "∞" else "$s с") })   // D-031
            }
        }

//        Text("Лок при потере фокуса", style = MaterialTheme.typography.titleMedium)
//        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
//            GRACE_PRESETS.forEach { s ->
//                // было: onClick = { graceSec = s; prefs.graceMs = s * 1_000L }
//                FilterChip(selected = graceSec == s, onClick = { graceSec = s; prefs.graceMs = s * 1_000L; session.touch() }, label = { Text(if (s == 0) "сразу" else "$s с") })   // D-031
//            }
//        }
        Text("Лок при потере фокуса", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GRACE_PRESETS.forEach { s ->
                // было: onClick = { graceSec = s; prefs.graceMs = s * 1_000L; session.touch() }, label = ... "$s с"
                FilterChip(
                    selected = graceSec == s,
                    onClick = { graceSec = s; prefs.graceMs = if (s == 0) 0L else -1L; session.touch() },   // D-038
                    label = { Text(if (s == 0) "Сразу" else "Не блокировать") }
                )
            }
        }
        if (graceSec != 0 && idleMin == 0) {   // D-038
            Text(
                "Автолок выключен полностью — остаётся только ручной лок.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        Text("Файл-сейф", style = MaterialTheme.typography.titleMedium)
        Text("Текущий: ${vaultName ?: "не выбран"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { prefs.vaultPath = null; session.lock() }) { Text("Закрыть и выбрать другой файл") }
        OutlinedButton(onClick = {
            // было: val p = chooseFile(save = false) ?: return@OutlinedButton
            val p = session.withFileDialog { chooseFile(save = false) } ?: return@OutlinedButton
            when (val r = sync.previewConflict(p)) {   // D-037
                is DesktopSync.PreviewResult.Ready -> { pendingPath = p; mergePreview = r.preview }
                DesktopSync.PreviewResult.Locked -> mergeMsg = "Сначала разблокируйте vault"
                DesktopSync.PreviewResult.ReadFail -> mergeMsg = "Не удалось прочитать копию"
                DesktopSync.PreviewResult.ParseFail -> mergeMsg = "Копия повреждена или не .qdex"
                DesktopSync.PreviewResult.ForeignFile -> mergeMsg = "Копия из другого сейфа или все записи битые"
            }
        }) { Text("Слить конфликт-копию…") }
        if (mergeMsg != null) Text(mergeMsg!!, color = MaterialTheme.colorScheme.onSurfaceVariant)

        // D-036: обслуживание сейфа — ручное уплотнение старых меток удаления
        Text("Обслуживание", style = MaterialTheme.typography.titleMedium)
        // было: Text("Меток удаления: ${state.tombstones}", ...)
        Text("Меток удаления: $tombstonesTotal (к уплотнению: $tombstones)", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { showCompact = true }, enabled = tombstones > 0) { Text("Уплотнить сейф") }
        if (compactMsg != null) Text(compactMsg!!, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Spacer(Modifier.height(8.dp))

        //Button(onClick = onBack) { Text("← Назад") }
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Назад") }
    }

    // было: if (showMaster) AlertDialog( ... )   — без фигурных скобок
    // D-031: DisposableEffect — САМОСТОЯТЕЛЬНЫЙ вызов рядом с AlertDialog, не его аргумент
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
                    OutlinedTextField(value = newM, onValueChange = { newM = it; masterError = null; session.touch() }, label = { Text("Новый мастер-пароль") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())   // D-031: ввод = активность
                    Spacer(Modifier.height(8.dp))
                    // было: onValueChange = { confM = it; masterError = null }
                    OutlinedTextField(value = confM, onValueChange = { confM = it; masterError = null; session.touch() }, label = { Text("Повторите") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())   // D-031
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
    }   // <-- закрывающая скобка if, её раньше не было

    // D-036: подтверждение уплотнения; DisposableEffect — сосед AlertDialog (D-031)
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
                    tombstonesTotal = repo.tombstoneCount()   // D-036-fix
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
            onDismissRequest = { mergePreview = null; pendingPath = null },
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
                    val u = pendingPath
                    mergeMsg = if (u == null) "Файл не выбран" else when (sync.mergeConflict(u)) {
                        DesktopSync.Result.Ok -> "Слито успешно ✓"
                        DesktopSync.Result.Locked -> "Сначала разблокируйте vault"
                        DesktopSync.Result.ReadFail -> "Не удалось прочитать копию"
                        DesktopSync.Result.ParseFail -> "Копия повреждена или не .qdex"
                        DesktopSync.Result.WriteFail -> "Не удалось записать результат"
                        DesktopSync.Result.ForeignFile -> "Копия из другого сейфа или все записи битые"
                    }
                    mergePreview = null; pendingPath = null
                }, enabled = mp.changed > 0) { Text("Слить") }
            },
            dismissButton = { TextButton(onClick = { mergePreview = null; pendingPath = null }) { Text("Отмена") } }
        )
    }
}