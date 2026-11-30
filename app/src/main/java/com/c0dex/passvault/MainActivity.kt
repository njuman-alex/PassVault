package com.c0dex.passvault

import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
// было: import androidx.lifecycle.lifecycleScope   // сессия больше не живёт в Activity
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.c0dex.passvault.data.SettingsPrefs
import com.c0dex.passvault.data.VaultFileStore
import com.c0dex.passvault.data.VaultRepository
import com.c0dex.passvault.session.ClipboardHelper
import com.c0dex.passvault.session.SessionManager
import com.c0dex.passvault.ui.lock.LockScreen
import com.c0dex.passvault.ui.settings.SettingsScreen
import com.c0dex.passvault.ui.theme.PassVaultTheme
import com.c0dex.passvault.ui.vault.DetailScreen
import com.c0dex.passvault.ui.vault.VaultListScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Single Activity + гейт по состоянию сессии (D-004).
 * LOCKED -> только лок-скрин; UNLOCKED -> NavHost (список / деталь / настройки).
 * Любое касание = активность (сброс idle-таймера).
 */
class MainActivity : ComponentActivity() {

    /**
     * D-035: сессия живёт в ViewModel, а не в Activity.
     * Поворот / тёмная тема / размер шрифта / resize пересоздают Activity, но НЕ ViewModel —
     * DEK и контейнер остаются в памяти. Реальное закрытие экрана или смерть процесса →
     * onCleared → lock() (принцип «никаких секретов на диске» не меняется).
     * Контекст — application, чтобы ViewModel не держала Activity.
     */
    class Holder(app: Application) : AndroidViewModel(app) {
        val prefs = SettingsPrefs(app)
        val store = VaultFileStore(app)
        // было: SessionManager(store, prefs, lifecycleScope) — scope умирал вместе с Activity
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val session = SessionManager(store, prefs, scope)
        val repo = VaultRepository(session)

        // D-035: старый Activity ушёл из-за конфигурации — новый не должен считать это фоном
        var configChangeInFlight = false

        override fun onCleared() {
            session.lock()
            scope.cancel()
        }
    }

    private companion object {
        // D-034: один scope на процесс, не плодим на каждый onCreate
        val clipboardScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }

        // было:
        // val prefs = SettingsPrefs(this)
        // val store = VaultFileStore(this)
        // val session = SessionManager(store, prefs, lifecycleScope)
        // val repo = VaultRepository(session)
        val holder = ViewModelProvider(
            this,
            ViewModelProvider.AndroidViewModelFactory.getInstance(application)
        )[Holder::class.java]
        val prefs = holder.prefs
        val store = holder.store
        val session = holder.session
        val repo = holder.repo
        // было: val clipboard = ClipboardHelper(this, prefs, clipboardScope)
        val clipboard = ClipboardHelper(applicationContext, prefs, clipboardScope)   // D-035: без Activity-контекста

        setContent {
            PassVaultTheme {
                val state by session.state.collectAsState()
                val owner = LocalLifecycleOwner.current
                DisposableEffect(owner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            // было: Lifecycle.Event.ON_STOP -> if (!isChangingConfigurations) session.onBackground()
                            Lifecycle.Event.ON_STOP -> {
                                if (isChangingConfigurations) {
                                    holder.configChangeInFlight = true   // D-035: это поворот, не фон
                                } else {
                                    session.onBackground()
                                }
                            }
                            // было: Lifecycle.Event.ON_START -> session.onForeground()
                            Lifecycle.Event.ON_START -> {
                                if (holder.configChangeInFlight) {
                                    holder.configChangeInFlight = false
                                    session.touch()   // D-035: возврат после поворота = активность, без grace-проверки
                                } else {
                                    session.onForeground()
                                }
                            }
                            else -> {}
                        }
                    }
                    owner.lifecycle.addObserver(observer)
                    onDispose { owner.lifecycle.removeObserver(observer) }
                }
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            session.touch()
                        }
                    }
                ) {
                    if (state is SessionManager.State.Locked) {
                        LockScreen(session, store, prefs)
                    } else {
                        val nav = rememberNavController()
                        NavHost(navController = nav, startDestination = "list") {
                            composable("list") {
                                VaultListScreen(
                                    session, repo, clipboard,
                                    onOpen = { id -> nav.navigate("detail/$id") },
                                    onSettings = { nav.navigate("settings") }
                                )
                            }
                            composable("detail/{id}") { entry ->
                                DetailScreen(
                                    id = entry.arguments?.getString("id") ?: "",
                                    repo = repo,
                                    clipboard = clipboard,
                                    session = session,   // D-031
                                    onBack = { nav.popBackStack() }
                                )
                            }
                            composable("settings") {
                                SettingsScreen(session, store, prefs, onBack = { nav.popBackStack() })
                            }
                        }
                    }
                }
            }
        }
    }
}