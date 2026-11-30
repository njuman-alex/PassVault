package com.c0dex.core.merge

import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.format.RecordEnvelope
import com.c0dex.core.format.VaultContainer

/**
 * Слияние контейнеров PMV3 (FORMAT.md §5).
 *
 * Правила (детерминированные и симметричные):
 *  - объединение id: запись, присутствующая только с одной стороны, переносится;
 *  - по каждому id побеждает больший updatedAt;
 *  - при равном updatedAt tombstone побеждает живую запись;
 *  - при полном равенстве — лексикографически больший ct (симметричный tie-break);
 *  - нечитаемая (повреждённая) запись уступает читаемой; обе нечитаемы — сохраняем локальную;
 *  - результат отсортирован по id (стабильный порядок байтов файла);
 *  - заголовок (kdf/wraps) берётся из локального контейнера `a`:
 *    ротация мастера выполняется на одном устройстве за раз (v1, вне scope слияния).
 *
 * Слияние выполняется ПОСЛЕ разблокировки (DEK в памяти): updatedAt живёт внутри шифра.
 */
object VaultMerger {

    fun merge(dek: ByteArray, a: VaultContainer, b: VaultContainer): VaultContainer =
        VaultContainer(a.kdf, a.wraps, mergeRecords(dek, a.records, b.records))

    /**
     * D-026: guard чужого/битого файла перед слиянием.
     * true = у стороны есть записи, но НИ ОДНА не читается текущим DEK (чужой сейф / всё битое).
     * Пустая сторона = false (валидный no-op merge); частично-битая своя сторона = false.
     */
    fun isForeign(dek: ByteArray, b: VaultContainer): Boolean =
        b.records.isNotEmpty() && b.records.none { ContainerCodec.openPayload(dek, it) != null }

    fun mergeRecords(dek: ByteArray, a: List<RecordEnvelope>, b: List<RecordEnvelope>): List<RecordEnvelope> {
        val map = LinkedHashMap<String, RecordEnvelope>()
        for (e in a) map[e.id] = e
        for (e in b) {
            val cur = map[e.id]
            map[e.id] = if (cur == null) e else winner(dek, cur, e)
        }
        return map.values.sortedBy { it.id }
    }

    private fun winner(dek: ByteArray, x: RecordEnvelope, y: RecordEnvelope): RecordEnvelope {
        val px = ContainerCodec.openPayload(dek, x)
        val py = ContainerCodec.openPayload(dek, y)
        if (px == null && py == null) return x
        if (px == null) return y
        if (py == null) return x
        if (px.updatedAt != py.updatedAt) return if (px.updatedAt > py.updatedAt) x else y
        if (px.deleted != py.deleted) return if (px.deleted) x else y
        return if (compareUnsigned(x.ct, y.ct) >= 0) x else y
    }

    private fun compareUnsigned(x: ByteArray, y: ByteArray): Int {
        val n = minOf(x.size, y.size)
        for (i in 0 until n) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    // ===== D-036: compaction tombstone-ов =====

    /** Метка удаления старше горизонта считается безопасно вычищаемой (90 дней). */
    const val TOMBSTONE_HORIZON_MS = 90L * 24 * 60 * 60 * 1000
    /** Всего читаемых меток удаления (для UI), независимо от возраста. */

    fun tombstoneCount(dek: ByteArray, c: VaultContainer): Int =
        c.records.count { ContainerCodec.openPayload(dek, it)?.deleted == true }

    private fun isCompactable(dek: ByteArray, env: RecordEnvelope, now: Long): Boolean {
        val p = ContainerCodec.openPayload(dek, env) ?: return false   // нечитаемое не трогаем
        return p.deleted && now - p.updatedAt > TOMBSTONE_HORIZON_MS
    }

    /** Сколько старых меток можно вычистить — для превью в UI. */
    fun countCompactable(dek: ByteArray, c: VaultContainer, now: Long = System.currentTimeMillis()): Int =
        c.records.count { isCompactable(dek, it, now) }

    /** Убирает только старые tombstone-ы: живые записи, kdf и wraps не трогаются, порядок по id сохраняется. */
    fun compact(dek: ByteArray, c: VaultContainer, now: Long = System.currentTimeMillis()): VaultContainer =
        VaultContainer(c.kdf, c.wraps, c.records.filterNot { isCompactable(dek, it, now) })
}