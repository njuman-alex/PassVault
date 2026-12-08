package com.c0dex.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.c0dex.desktop.data.DesktopPrefs
import com.c0dex.desktop.data.DesktopRepository
import com.c0dex.desktop.session.DesktopClipboard
import com.c0dex.desktop.session.DesktopSession
import com.c0dex.desktop.ui.lock.LockPane
import com.c0dex.desktop.ui.settings.SettingsPane
import com.c0dex.desktop.ui.vault.DetailPane
import com.c0dex.desktop.ui.vault.ListPane
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.beans.PropertyChangeListener
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.WindowPosition

/** Стартовая геометрия окна в dp: высота = рабочая область экрана (без панели задач). */
private data class StartupGeometry(val width: Dp, val height: Dp, val x: Dp, val y: Dp)

/**
 * maximumWindowBounds уже учитывает панель задач / Dock / менюбар.
 * Пиксели переводим в dp через системный scale — иначе на 150% окно вылезет за экран.
 * null = окружение не отдало вменяемых границ (headless/редкий WM) → фолбэк на прежние 900.dp.
 */
private fun startupGeometry(): StartupGeometry? = runCatching {
    val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val b = ge.maximumWindowBounds
    require(b.width > 0 && b.height > 0)
    val scale = ge.defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
        .toFloat().coerceAtLeast(1f)
    val widthPx = minOf((500f * scale).toInt(), b.width)
    val xPx = b.x + (b.width - widthPx) / 2
    StartupGeometry(
        width = (widthPx / scale).dp,
        height = (b.height / scale).dp,
        x = (xPx / scale).dp,
        y = (b.y / scale).dp
    )
}.getOrNull()

fun main() = application {
    val scope = rememberCoroutineScope()
    val prefs = remember { DesktopPrefs() }
    val session = remember { DesktopSession(scope, prefs) }
    val repo = remember { DesktopRepository(session) }
    val clipboard = remember { DesktopClipboard(scope, prefs) }

    var showSettings by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var listQuery by remember { mutableStateOf("") }

    // было: size = DpSize(500.dp, 900.dp), position = WindowPosition.Aligned(Alignment.Center)
    val geo = remember { startupGeometry() }

    Window(
        onCloseRequest = ::exitApplication,
        title = "PassVault",
        state = rememberWindowState(
            size = DpSize(geo?.width ?: 500.dp, geo?.height ?: 900.dp),
            position = if (geo != null) WindowPosition.Absolute(geo.x, geo.y)
            else WindowPosition.Aligned(Alignment.Center)
        )
    ) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            val st by session.state.collectAsState()

            // автолок/лок из любой точки — сбрасываем навигацию, чтобы после разлока не висела старая деталь
            LaunchedEffect(st) {
                if (st is DesktopSession.State.Locked) {
                    detailId = null; showSettings = false; listQuery = ""
                }
            }

            DisposableEffect(Unit) {
                val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                var wasOurs = true
                val listener = PropertyChangeListener { evt ->
                    if (evt.propertyName == "focusedWindow") {
                        val w = evt.newValue as? Window
                        val nowOurs = w != null && Window.getWindows().contains(w)
                        if (nowOurs && !wasOurs) session.onFocusGained()
                        if (!nowOurs && wasOurs) session.onFocusLost()
                        wasOurs = nowOurs
                    }
                }
                kfm.addPropertyChangeListener(listener)
                onDispose { kfm.removePropertyChangeListener(listener) }
            }

            Surface(Modifier.fillMaxSize()) {
                val openId = detailId
                when {
                    st is DesktopSession.State.Locked -> LockPane(session, prefs)
                    openId != null -> DetailPane(openId, repo, clipboard, session = session, onBack = { detailId = null })
                    showSettings -> SettingsPane(session, prefs, onBack = { showSettings = false })
                    else -> ListPane(session, repo, clipboard,
                        query = listQuery, onQuery = { listQuery = it },
                        onOpen = { detailId = it }, onSettings = { showSettings = true })
                }
            }
        }
    }
}