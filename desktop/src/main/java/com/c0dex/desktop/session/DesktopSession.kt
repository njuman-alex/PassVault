package com.c0dex.desktop.session

import com.c0dex.core.crypto.Argon2Kdf
import com.c0dex.core.crypto.KeyHierarchy
import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.format.KdfConfig
import com.c0dex.core.format.VaultContainer
import com.c0dex.desktop.data.DesktopPrefs
import com.c0dex.desktop.io.VaultFileIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.file.Path
import com.c0dex.core.merge.VaultMerger

/** Сессия десктопа: порт SESSION.md без Android (фон = потеря фокуса окна). */
class DesktopSession(private val scope: CoroutineScope, private val prefs: DesktopPrefs) {

    sealed class State { object Locked : State(); object Unlocked : State() }
    sealed class UnlockResult {
        object Success : UnlockResult(); object WrongMaster : UnlockResult()
        object CorruptFile : UnlockResult(); object IoError : UnlockResult()
        data class Delayed(val remainingMs: Long) : UnlockResult()
    }

    private val _state = MutableStateFlow<State>(State.Locked)
    val state: StateFlow<State> = _state.asStateFlow()
    val isUnlocked get() = _state.value is State.Unlocked

    private var dek: ByteArray? = null
    private var container: VaultContainer? = null
    private var idleJob: Job? = null
    private var backgroundTs = 0L
    private var fileDialogOpen = false   // D-030: наш модальный файловый диалог
    private var dialogQuietUntil = 0L    // D-030-fix: хвост фокус-событий после закрытия
    private var dialogDepth = 0        // D-031: вложенность наших диалогов (Добавление → Генератор)
    private var dialogOpenedTs = 0L    // D-031: когда открылся первый (внешний) диалог
    private var lastTouchWrite = 0L    // D-031-fix: троттлинг записи prefs (не на каждое событие)

    private companion object {
        const val DIALOG_QUIET_MS = 750L
        const val DIALOG_MAX_MS = 10 * 60_000L   // D-031: кап «ушёл с открытым диалогом»
        const val TOUCH_WRITE_MIN_MS = 1_000L    // D-031-fix: не чаще раза в секунду
    }

    fun <T> withDek(block: (ByteArray) -> T): T? = dek?.let(block)

    /** D-030: обёртка вокруг chooseFile — потеря фокуса на время диалога не считается уходом. */
    fun <T> withFileDialog(block: () -> T): T {
        fileDialogOpen = true
        beginDialog()   // D-031-fix: чузер тоже наш диалог — idle не лочит (кап 10 мин)
        try {
            return block()
        } finally {
            fileDialogOpen = false
            dialogQuietUntil = System.currentTimeMillis() + DIALOG_QUIET_MS   // D-030-fix
            backgroundTs = System.currentTimeMillis()
            endDialog()   // D-031-fix: снимает счётчик; touch/startIdle внутри при depth==0
            if (isUnlocked) { touch(); startIdle() }
        }
    }

    /** D-030-fix: мы внутри диалога или в его «хвосте» — фокус гуляет, сессию не трогаем. */
    private fun inDialogFlow(): Boolean =
        fileDialogOpen || System.currentTimeMillis() < dialogQuietUntil

    fun currentContainer(): VaultContainer? = container

    fun unlock(path: Path, master: CharArray): UnlockResult {
        val now = System.currentTimeMillis()
        val until = prefs.failUntilTs
        if (now < until) { master.fill('\u0000'); return UnlockResult.Delayed(until - now)}
        try {
            val text = VaultFileIO.read(path) ?: return UnlockResult.IoError
            val c = try { ContainerCodec.parse(text) } catch (e: Exception) { return UnlockResult.CorruptFile }
            val wrap = c.wraps.firstOrNull { it.type == KeyHierarchy.WRAP_TYPE_MASTER } ?: return UnlockResult.CorruptFile
            // D-025: битые/абсурдные параметры KDF и OOM = CorruptFile, не краш
            val d = try {
                val kek = Argon2Kdf.derive(master, c.kdf.toParams())
                try { KeyHierarchy.unwrapDek(wrap, kek) } finally { kek.fill(0) }
            } catch (e: Exception) {
                return UnlockResult.CorruptFile
            } catch (e: OutOfMemoryError) {
                // капы не спасают от OOM на слабом устройстве — конвертируем в ошибку файла
                return UnlockResult.CorruptFile
            }
            if (d == null) {
                prefs.failCount = prefs.failCount + 1
                prefs.failUntilTs = System.currentTimeMillis() + delayFor(prefs.failCount)
                return UnlockResult.WrongMaster
            }
            dek = d; container = c
            prefs.failCount = 0
            prefs.failUntilTs = 0
            prefs.vaultPath = path.toString()
            _state.value = State.Unlocked
            touch(); startIdle()
            return UnlockResult.Success
        } finally { master.fill('\u0000') }
    }

    /** null = успех, иначе причина для UI. */
    fun create(path: Path, master: CharArray): String? {
        try {
            val salt = Argon2Kdf.newSalt()
            val params = Argon2Kdf.Params(salt = salt)
            val kek = Argon2Kdf.derive(master, params)
            val d = KeyHierarchy.newDek()
            val wrap = KeyHierarchy.wrapDek(d, kek)
            kek.fill(0)
            val c = VaultContainer(KdfConfig(params.memoryKiB, params.iterations, params.parallelism, salt), listOf(wrap), emptyList())
            val text = serializeOrNull(c) ?: return "Не удалось сформировать контейнер"
            val err = VaultFileIO.writeAtomicMsg(path, text)
            if (err != null) return err
            dek = d
            container = c
            prefs.vaultPath = path.toString()
            prefs.failUntilTs = 0
            prefs.failCount = 0
            _state.value = State.Unlocked
            touch()
            startIdle()
            return null
        } finally { master.fill('\u0000') }
    }

    fun lock() {
        dek?.fill(0)
        dek = null
        container = null
        // было: dialogDepth = 0
        // D-031-fix: лок гасит ВСЕ флаги диалогов и троттлинг (паритет с Android lock())
        dialogDepth = 0
        dialogOpenedTs = 0L
        fileDialogOpen = false
        dialogQuietUntil = 0L
        lastTouchWrite = 0L   // первая активность после разлока пишется всегда
        idleJob?.cancel()
        idleJob = null
        _state.value = State.Locked
    }

    /** D-024: merge-before-write (паритет с Android). */
    private fun mergedForWrite(c: VaultContainer): VaultContainer? {
        val p = prefs.vaultPath?.let(Path::of) ?: return null
        val diskText = VaultFileIO.read(p) ?: return null
        val old = container
        // было (D-032 рудимент, serialize может бросить):
        // if (old != null && diskText == ContainerCodec.serialize(old)) return c
        val oldText = old?.let { serializeOrNull(it) }
        if (oldText != null && diskText == oldText) return c
        val disk = try { ContainerCodec.parse(diskText) } catch (e: Exception) { return null }
        val d = dek ?: return null
        if (VaultMerger.isForeign(d, disk)) return null   // D-026: чужой диск не сливаем и не затираем
        return VaultMerger.merge(d, c, disk)
    }

    fun replaceContainer(c: VaultContainer): Boolean {
        val p = prefs.vaultPath?.let(Path::of) ?: return false
        // было: if (!VaultFileIO.writeAtomic(p, ContainerCodec.serialize(c))) return false
        val merged = mergedForWrite(c) ?: return false   // D-024
        val text = serializeOrNull(merged) ?: return false
        if (!VaultFileIO.writeAtomic(p, text)) return false
        // было: container = c; touch(); return true
        container = merged
        touch()
        return true
    }

    fun rotateMaster(newMaster: CharArray): Boolean {
        val d = dek ?: return false
        val c = container ?: return false
        val p = prefs.vaultPath?.let(Path::of) ?: return false
        try {
            val salt = Argon2Kdf.newSalt()
            val params = Argon2Kdf.Params(salt = salt)
            val kek = Argon2Kdf.derive(newMaster, params)
            val wrap = KeyHierarchy.wrapDek(d, kek)
            kek.fill(0)
            val newC = c.copy(
                kdf = KdfConfig(params.memoryKiB, params.iterations, params.parallelism, salt),
                wraps = c.wraps.map { if (it.type == KeyHierarchy.WRAP_TYPE_MASTER) wrap else it }
            )
            // было: if (!VaultFileIO.writeAtomic(p, ContainerCodec.serialize(newC))) return false
            val merged = mergedForWrite(newC) ?: return false   // D-024
            val text = serializeOrNull(merged) ?: return false
            if (!VaultFileIO.writeAtomic(p, text)) return false
            // было: container = newC; return true
            container = merged
            return true
        } finally { newMaster.fill('\u0000') }
    }

    // было: fun touch() { prefs.lastActiveTs = System.currentTimeMillis() }
    // D-031-fix: touch зовётся на каждый тап/символ — пишем properties не чаще раза в секунду
    fun touch() {
        val now = System.currentTimeMillis()
        if (now - lastTouchWrite < TOUCH_WRITE_MIN_MS) return
        lastTouchWrite = now
        prefs.lastActiveTs = now
    }

    private fun startIdle() {
        idleJob?.cancel()
        idleJob = scope.launch {
            while (true) {
                delay(1000)
                if (!isUnlocked) break
                // D-031: открытый наш диалог = активность (кап 10 мин)
                if (dialogDepth > 0 && System.currentTimeMillis() - dialogOpenedTs <= DIALOG_MAX_MS) continue
                val idle = prefs.idleMs
                if (idle > 0 && System.currentTimeMillis() - prefs.lastActiveTs > idle) lock()
            }
        }
    }

    fun onFocusLost() {
        backgroundTs = System.currentTimeMillis()
        // D-030: наш файловый диалог (transient focusedWindow=null) — не лочим, как SAF-пикер на Android
        if (inDialogFlow()) return   // D-030-fix
        if (prefs.graceMs == 0L) lock()
    }

    fun onFocusGained() {
        // D-030-fix: фокус ушёл в наш чузер — это не «возврат из фона»
        if (inDialogFlow()) { backgroundTs = System.currentTimeMillis(); return }
        if (!isUnlocked) return
        // было:
        // if (System.currentTimeMillis() - backgroundTs > prefs.graceMs) lock()
        // else { touch(); startIdle() }
        if (prefs.graceMs == 0L) lock() else { touch(); startIdle() }   // D-038
    }

    private fun delayFor(fails: Int): Long = when {
        fails >= 20 -> 300_000L; fails >= 10 -> 30_000L; fails >= 5 -> 5_000L; else -> 0L
    }

    // ===== D-031: открытый наш диалог = активность =====

    fun beginDialog() {
        if (dialogDepth == 0) dialogOpenedTs = System.currentTimeMillis()
        dialogDepth++
        touch()
    }

    fun endDialog() {
        if (dialogDepth > 0) dialogDepth--
        if (dialogDepth == 0 && isUnlocked) {
            touch();
            startIdle()
        }
    }

    // D-032: serialize валидирует модель и может бросить — не роняем приложение
    private fun serializeOrNull(c: VaultContainer): String? =
        try { ContainerCodec.serialize(c) } catch (e: Exception) { null }
}