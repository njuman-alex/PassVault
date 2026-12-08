package com.c0dex.core.store

import com.c0dex.core.format.ContainerCodec

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.c0dex.core.crypto.KeyHierarchy
import com.c0dex.core.format.KdfConfig
import com.c0dex.core.format.RecordPayload
import com.c0dex.core.format.VaultContainer

class SafeWriteTest {

    private class Fake(var content: String? = null) : SafeWrite.Target {

        var failWrite = false
        var failAtomically = false
        var torn = false
        var writes = 0
        var failRead = false

        override fun read(): String? {
            if (failRead) throw IllegalStateException("read failed")
            return content
        }

        override fun delete() { content = null }

        // НОВАЯ ВЕРСИЯ:
        override fun write(text: String): Boolean {
            writes++
            if (failAtomically) return false

            val tornNow = torn
            torn = false

            // Сбой failWrite действует только на одну запись.
            val failNow = failWrite
            failWrite = false

            content = if (tornNow || failNow) {
                text.take(text.length / 2)
            } else {
                text
            }

            return !failNow
        }

        // D-040: recover теперь требует валидный контейнер — «good» строкой больше не годится
    }

    private fun validVaultText(): String {
        val dek = KeyHierarchy.newDek()
        val wrap = KeyHierarchy.Wrap(
            KeyHierarchy.WRAP_TYPE_MASTER,
            ByteArray(12) { it.toByte() },
            ByteArray(48) { it.toByte() }
        )
        val env = ContainerCodec.sealPayload(dek, "id-1", RecordPayload("d", "p", 1L, 2L))
        return ContainerCodec.serialize(
            VaultContainer(KdfConfig(8192, 1, 1, ByteArray(16) { it.toByte() }), listOf(wrap), listOf(env))
        )
    }

    @Test
    fun oversizedWriteIsRejectedBeforeTouchingTargets() {
        val main = Fake("old")
        val backup = Fake("old")
        val oversized = "x".repeat(ContainerCodec.MAX_READ_BYTES + 1)

        assertFalse(SafeWrite.write(main, backup, oversized))
        assertEquals("old", main.content)
        assertEquals("old", backup.content)
        assertEquals(0, main.writes)
        assertEquals(0, backup.writes)
    }

    @Test
    fun atomicFailureDoesNotRewriteGoodMain() {
        val main = Fake("old"); val backup = Fake("old")
        main.failAtomically = true
        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("old", main.content)
        assertEquals(1, main.writes)   // только попытка записи, откатной не было
    }

    @Test
    fun happyWriteUpdatesBackup() {
        val main = Fake("old")
        val backup = Fake("old")

        assertTrue(SafeWrite.write(main, backup, "new"))
        assertEquals("new", main.content)
        assertEquals("new", backup.content)
    }

    @Test
    fun tornWriteRollsBackToBackup() {
        val main = Fake("old")
        val backup = Fake("old")

        main.torn = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("old", main.content)
        assertEquals("old", backup.content)
    }

    @Test
    fun failedWriteKeepsBackupIntact() {
        val main = Fake("old")
        val backup = Fake("old")

        main.failWrite = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("old", main.content)
        assertEquals("old", backup.content)
    }

    @Test
    fun firstTornWriteHasNothingToRollBackTo() {
        val main = Fake()
        val backup = Fake()

        main.torn = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertNull(backup.content)
    }

    @Test
    fun backupFailureRollsBackMain() {
        val main = Fake("old")
        val backup = Fake("old")

        backup.failAtomically = true

        assertFalse(SafeWrite.write(main, backup, "new"))

        assertEquals("old", main.content)
        assertEquals("old", backup.content)
    }

    @Test
    fun firstBackupFailureKeepsVerifiedMain() {
        val main = Fake()
        val backup = Fake()

        backup.failAtomically = true

        assertFalse(SafeWrite.write(main, backup, "new"))

        // Старой копии нет, но основной файл уже проверен.
        assertEquals("new", main.content)
        assertNull(backup.content)
    }

    @Test
    fun unreadableMainAbortsBeforeAnyWrite() {
        val main = Fake("current")
        val backup = Fake("stale")
        main.failRead = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("current", main.content)
        assertEquals("stale", backup.content)
        assertEquals(0, main.writes)
    }

    @Test
    fun existingMainWithoutBackupIsSavedBeforeTornWrite() {
        val main = Fake("current")
        val backup = Fake()
        main.torn = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("current", main.content)
        assertEquals("current", backup.content)
    }

    @Test
    fun staleBackupIsReplacedWithCurrentMainBeforeWrite() {
        val main = Fake("latest-main")
        val backup = Fake("stale-backup")
        main.torn = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("latest-main", main.content)
        assertEquals("latest-main", backup.content)
    }

    @Test
    fun cannotPrepareCurrentMainBackupSoMainIsNotTouched() {
        val main = Fake("current")
        val backup = Fake()
        backup.failAtomically = true

        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("current", main.content)
        assertEquals(0, main.writes)
    }

    @Test fun recoverRejectsGarbageBackup() {   // D-040
        val main = Fake("torn")
        val backup = Fake("мусор, не PMV3")
        assertFalse(SafeWrite.recover(main, backup))
        assertEquals("torn", main.content)
        assertEquals(0, main.writes)   // main не тронут вообще
    }

    @Test fun recoverRejectsTruncatedBackup() {   // D-040: реальный сценарий порчи
        val main = Fake("torn")
        val backup = Fake(validVaultText().dropLast(20))
        assertFalse(SafeWrite.recover(main, backup))
        assertEquals("torn", main.content)
        assertEquals(0, main.writes)
    }

    @Test
    fun recoverRestoresMainFromBackup() {
        val main = Fake("torn")
        val good = validVaultText()          // было: Fake("good")
        val backup = Fake(good)
        assertTrue(SafeWrite.recover(main, backup))
        assertEquals(good, main.content)
    }

    @Test
    fun recoverWithoutBackupFails() {
        val main = Fake("torn")
        val backup = Fake()

        assertFalse(SafeWrite.recover(main, backup))
        assertEquals("torn", main.content)
    }

    @Test fun tornBackupRestoresPreviousGood() {
        val main = Fake("old"); val backup = Fake("old")
        backup.torn = true
        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("old", main.content)
        assertEquals("old", backup.content)
    }
    @Test fun tornFirstBackupDeleted() {
        val main = Fake(); val backup = Fake()
        backup.torn = true
        assertFalse(SafeWrite.write(main, backup, "new"))
        assertEquals("new", main.content)   // main проверен, откатывать не из чего
        assertNull(backup.content)          // рваный первый backup удалён
    }
}
