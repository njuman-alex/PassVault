package com.c0dex.core.merge

import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.format.RecordEnvelope
import com.c0dex.core.format.VaultContainer
import com.c0dex.core.format.RecordPayload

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

//    private fun winner(dek: ByteArray, x: RecordEnvelope, y: RecordEnvelope): RecordEnvelope {
//        val px = ContainerCodec.openPayload(dek, x)
//        val py = ContainerCodec.openPayload(dek, y)
//        if (px == null && py == null) return x
//        if (px == null) return y
//        if (py == null) return x
//        if (px.updatedAt != py.updatedAt) return if (px.updatedAt > py.updatedAt) x else y
//        if (px.deleted != py.deleted) return if (px.deleted) x else y
//        return if (compareUnsigned(x.ct, y.ct) >= 0) x else y
//    }

    private fun winner(dek: ByteArray, x: RecordEnvelope, y: RecordEnvelope): RecordEnvelope =
        winnerOf(ContainerCodec.openPayload(dek, x), ContainerCodec.openPayload(dek, y), x, y)

    private fun winnerOf(px: RecordPayload?, py: RecordPayload?, x: RecordEnvelope, y: RecordEnvelope): RecordEnvelope {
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

    // ===== D-037: превью слияния (чистое, ничего не пишет) =====

    enum class Side { LOCAL, OTHER, UNREADABLE }

    // было: data class ConflictRow(id, description, localUpdatedAt, otherUpdatedAt, winner, deleted)
    data class ConflictRow(
        val id: String,
        val description: String,
        val localUpdatedAt: Long,
        val otherUpdatedAt: Long,
        val winner: Side,
        val deleted: Boolean,
        val localDeleted: Boolean = false,   // D-037-fix
        val otherDeleted: Boolean = false    // D-037-fix
    ) {
        /** D-037-fix: обе стороны — метки удаления; в списке записей не меняется ничего. */
        val tombstoneOnly: Boolean get() = localDeleted && otherDeleted

        /** D-037-fix: наша метка проиграла живой копии — запись вернётся в список. */
        val resurrects: Boolean get() = localDeleted && !otherDeleted && winner == Side.OTHER
    }

    data class MergePreview(
        val added: Int = 0,
        val updated: Int = 0,
        val removed: Int = 0,
        val localWins: Int = 0,
        val unchanged: Int = 0,
        val unreadable: Int = 0,
        val rows: List<ConflictRow> = emptyList(),
        val syncedTombstones: Int = 0    // D-037-fix: уже одинаковые метки удаления (сидят в unchanged)
    ) {
        val changed: Int get() = added + updated + removed
    }

    /** Одна расшифровка на запись на сторону; результат merge не меняет и файл не трогает. */
    fun preview(dek: ByteArray, a: VaultContainer, b: VaultContainer): MergePreview {
        val ea = a.records.associateBy { it.id }
        val eb = b.records.associateBy { it.id }
        val pa = ea.mapValues { ContainerCodec.openPayload(dek, it.value) }
        val pb = eb.mapValues { ContainerCodec.openPayload(dek, it.value) }
        var added = 0; var updated = 0; var removed = 0
        var localWins = 0; var unchanged = 0; var unreadable = 0
        var syncedTombstones = 0   // D-037-fix
        val rows = mutableListOf<ConflictRow>()

        for (id in (ea.keys + eb.keys).distinct()) {
            val x = ea[id]; val y = eb[id]
            val px = pa[id]; val py = pb[id]
            if (x == null) {                       // id только в копии
                when {
                    py == null -> unreadable++
                    py.deleted -> unchanged++      // метка придёт, в списке ничего не появится
                    else -> added++
                }
                continue
            }
            if (y == null) { unchanged++; continue }   // только у нас — остаётся
            // было: if (x.iv.contentEquals(y.iv) && x.ct.contentEquals(y.ct)) { unchanged++; continue }
            if (x.iv.contentEquals(y.iv) && x.ct.contentEquals(y.ct)) {
                unchanged++
                if (px?.deleted == true) syncedTombstones++   // D-037-fix: уже синхронизированная метка
                continue
            }
            if (px == null || py == null) {
                unreadable++
                val w = when { px == null && py == null -> Side.UNREADABLE; px == null -> Side.OTHER; else -> Side.LOCAL }
                val known = px ?: py
                rows += ConflictRow(
                    id, known?.description ?: "—", px?.updatedAt ?: 0L, py?.updatedAt ?: 0L, w,
                    known?.deleted ?: false, px?.deleted ?: false, py?.deleted ?: false   // D-037-fix
                )
                continue
            }
            val otherWins = winnerOf(px, py, x, y) === y
            if (otherWins) { if (py.deleted) removed++ else updated++ } else localWins++
            val w = if (otherWins) py else px
            rows += ConflictRow(
                id, w.description, px.updatedAt, py.updatedAt,
                if (otherWins) Side.OTHER else Side.LOCAL, w.deleted,
                px.deleted, py.deleted   // D-037-fix
            )
        }
        return MergePreview(added, updated, removed, localWins, unchanged, unreadable,
            rows.sortedWith(compareBy({ it.description.lowercase() }, { it.id })),
            syncedTombstones)   // D-037-fix
    }
}