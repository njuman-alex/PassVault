
@file:OptIn(ExperimentalMaterial3Api::class)

package com.c0dex.passvault.ui.vault

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.c0dex.core.util.TimeFormat
import com.c0dex.passvault.data.VaultRepository
import com.c0dex.passvault.session.ClipboardHelper
import com.c0dex.passvault.session.SessionManager
import com.c0dex.passvault.ui.common.HighlightedText
import com.c0dex.passvault.ui.generator.GeneratorDialog
import com.c0dex.passvault.ui.theme.PassVaultTheme
import kotlinx.coroutines.flow.collect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.saveable.rememberSaveable

data class VaultListUiState(
    val items: List<VaultRepository.RecordView> = emptyList(),
    val query: String = ""
)

@Composable
fun VaultListContent(
    state: VaultListUiState,
    onQuery: (String) -> Unit,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onLock: () -> Unit,
    onSettings: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    var isAtBottom by remember { mutableStateOf(false) }

    val filtered = state.items.filter {
        it.description.contains(state.query, ignoreCase = true)
    }

    // Нижний режим включается при достижении конца списка.
    // Сбрасывается только при фактической прокрутке вверх.
    // Изменение высоты списка из-за появления кнопки не сбрасывает режим.
    // было: LaunchedEffect(listState, state.query, filtered.size) {
    LaunchedEffect(listState, state.query) {   // D-032: размер списка не сбрасывает режим
        isAtBottom = false

        var previousPosition: Pair<Int, Int>? = null

        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex to
                        listState.firstVisibleItemScrollOffset,
                listState.canScrollForward,
                listState.canScrollBackward
            )
        }.collect { current ->
            val currentPosition = current.first
            val previous = previousPosition

            if (previous != null) {
                val movedBackward =
                    currentPosition.first < previous.first ||
                            (
                                    currentPosition.first == previous.first &&
                                            currentPosition.second < previous.second
                                    )

                if (movedBackward) {
                    isAtBottom = false
                } else if (!current.second && current.third) {
                    isAtBottom = true
                }
            } else if (!current.second && current.third) {
                isAtBottom = true
            }

            previousPosition = currentPosition
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("PassVault") },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.Settings, "Настройки")
                    }
                    IconButton(onClick = onLock) {
                        Icon(Icons.Default.Lock, "Заблокировать")
                    }
                }
            )
        },
        floatingActionButton = {
            if (!isAtBottom) {
                FloatingActionButton(onClick = onAdd) {
                    Icon(Icons.Default.Add, "Добавить")
                }
            }
        }
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            Text(
                if (state.query.isEmpty()) {
                    "Паролей в сейфе: ${state.items.size}"
                } else {
                    "Паролей в сейфе: ${state.items.size}, найдено: ${filtered.size}"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp)
            )

//            OutlinedTextField(
//                value = state.query,
//                onValueChange = onQuery,
//                label = { Text("Поиск") },
//                leadingIcon = {
//                    Icon(Icons.Default.Search, null)
//                },
//                singleLine = true,
//                modifier = Modifier
//                    .fillMaxWidth()
//                    .padding(16.dp)
//            )
            OutlinedTextField(
                value = state.query,
                onValueChange = onQuery,
                label = { Text("Поиск") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                // очистка фильтра: крестик виден только когда есть что стирать
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { onQuery("") }) {
                            Icon(Icons.Default.Close, "Очистить поиск")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(16.dp)
            )

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (state.items.isEmpty()) {
                            "Пока пусто — добавьте первый пароль"
                        } else {
                            "Ничего не найдено"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { it.id }) { r ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onOpen(r.id)
                                }
                        ) {
                            Row(
                                Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    HighlightedText(
                                        r.description,
                                        state.query,
                                        style = MaterialTheme.typography.titleMedium
                                    )

                                    Text(
                                        "обновлено: ${TimeFormat.human(r.updatedAt)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null
                                )
                            }
                        }
                    }
                }

                // Кнопка находится после списка и не перекрывает записи.
                // Она занимает место только тогда, когда пользователь внизу.
                if (isAtBottom) {
                    Button(
                        onClick = onAdd,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text("Добавить")
                    }
                }
            }
        }
    }
}

@Composable
fun VaultListScreen(
    session: SessionManager,
    repo: VaultRepository,
    clipboard: ClipboardHelper,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit = {},
    quickAdd: Boolean = false,              // D-042
    onQuickAddConsumed: () -> Unit = {}     // D-042
) {
    val sessionState by session.state.collectAsState()

    // было: var query by remember { mutableStateOf("") }
// rememberSaveable живёт в backStackEntry → фильтр переживает поход в карточку и назад
    var query by rememberSaveable { mutableStateOf("") }
    var items by remember { mutableStateOf(repo.list()) }
    var tick by remember { mutableStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var desc by remember { mutableStateOf("") }
    var login by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var showGen by remember { mutableStateOf(false) }

    val context = LocalContext.current

    LaunchedEffect(tick, sessionState) {
        items = repo.list()
    }

    // D-042: кнопка виджета «Добавить» — диалог добавления и генератор поверх него.
    // Вложенность depth=2 поддержана D-031; «Вставить» генератора заполняет поле пароля.
    LaunchedEffect(quickAdd) {
        if (quickAdd) {
            showAdd = true
            showGen = true
            onQuickAddConsumed()
        }
    }

    VaultListContent(
        state = VaultListUiState(items, query),
        // было: onQuery = { query = it },
        onQuery = { query = it; session.touch() },   // D-034: паритет с десктопом
        onOpen = onOpen,
        onAdd = { showAdd = true },
        onLock = { session.lock() },
        onSettings = onSettings
    )

    if (showAdd) {
        DisposableEffect(Unit) { session.beginDialog(); onDispose { session.endDialog() } }   // D-031
        AlertDialog(
            onDismissRequest = {
                showAdd = false
            },
            title = {
                Text("Новый пароль")
            },
            text = {
                Column {
                    OutlinedTextField(
                        value = desc,
                        onValueChange = { desc = it },
                        label = { Text("Описание") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(8.dp))

                    // D-015: опциональный логин между описанием и паролем
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it },
                        label = { Text("Логин (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(8.dp))

                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("Пароль") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    TextButton(onClick = {
                        showGen = true
                    }) {
                        Text("🎲 Генератор…")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (repo.add(desc, pass, login)) {
                            showAdd = false
                            desc = ""
                            login = ""
                            pass = ""
                            tick++
                        } else {
                            Toast.makeText(
                                context,
                                "Не удалось сохранить — файл изменён снаружи или повреждён",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = desc.isNotEmpty() && pass.isNotEmpty()
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAdd = false
                }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showGen) {
        DisposableEffect(Unit) { session.beginDialog(); onDispose { session.endDialog() } }   // D-031
        GeneratorDialog(
            onDismiss = { showGen = false },
            onUse = { pass = it; showGen = false },
            onCopy = { clipboard.copySensitive("password", it) }
        )
    }
}

@Preview(showBackground = true, name = "List")
@Composable
private fun ListPreview() = PassVaultTheme {
    VaultListContent(
        state = VaultListUiState(
            items = listOf(
                VaultRepository.RecordView("1", "Госуслуги", "x", 1L),
                VaultRepository.RecordView("2", "Банк", "y", 2L)
            )
        ),
        onQuery = {},
        onOpen = {},
        onAdd = {},
        onLock = {}
    )
}

@Preview(showBackground = true, name = "Empty")
@Composable
private fun ListEmptyPreview() = PassVaultTheme {
    VaultListContent(
        state = VaultListUiState(),
        onQuery = {},
        onOpen = {},
        onAdd = {},
        onLock = {}
    )
}

@Preview(showBackground = true, name = "SearchHighlight")
@Composable
private fun ListSearchPreview() = PassVaultTheme {
    VaultListContent(
        state = VaultListUiState(
            items = listOf(
                VaultRepository.RecordView("1", "Госуслуги", "x", 1L),
                VaultRepository.RecordView("2", "Банк", "y", 2L)
            ),
            query = "госу"
        ),
        onQuery = {},
        onOpen = {},
        onAdd = {},
        onLock = {}
    )
}
