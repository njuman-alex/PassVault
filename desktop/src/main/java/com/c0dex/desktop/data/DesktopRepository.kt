package com.c0dex.desktop.data

import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.format.RecordPayload
import com.c0dex.core.merge.VaultMerger
import com.c0dex.desktop.session.DesktopSession
import java.util.UUID

/** CRUD записей поверх сессии (зеркало Android VaultRepository). Секреты не хранит: всё через withDek. */
class DesktopRepository(private val session: DesktopSession) {

    data class RecordView(val id: String, val description: String, val password: String, val updatedAt: Long, val login: String = "")

    fun list(): List<RecordView> = session.withDek { dek ->
        val c = session.currentContainer() ?: return@withDek emptyList()
        c.records.mapNotNull { env ->
            ContainerCodec.openPayload(dek, env)
                ?.takeIf { !it.deleted }
                ?.let { RecordView(env.id, it.description, it.password, it.updatedAt, it.login) }
        }.sortedBy { it.description.lowercase() }
    } ?: emptyList()

    fun add(description: String, password: String, login: String = ""): Boolean {
        val c = session.currentContainer() ?: return false
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val env = session.withDek { ContainerCodec.sealPayload(it, id, RecordPayload(description, password, now, now, login=login)) }
            ?: return false
        return session.replaceContainer(c.copy(records = c.records + env))
    }

    fun update(id: String, description: String, password: String, login: String = ""): Boolean {
        val c = session.currentContainer() ?: return false
        val env = c.records.firstOrNull { it.id == id } ?: return false
        val p = session.withDek { ContainerCodec.openPayload(it, env) } ?: return false
        val now = System.currentTimeMillis()
        val newEnv = session.withDek {
            ContainerCodec.sealPayload(it, id, p.copy(description = description, password = password, login = login, updatedAt = now))
        } ?: return false
        return session.replaceContainer(c.copy(records = c.records.map { if (it.id == id) newEnv else it }))
    }

    /** Удаление = tombstone (deleted=true), чтобы синк propagate-ил удаление. */
    fun delete(id: String): Boolean {
        val c = session.currentContainer() ?: return false
        val env = c.records.firstOrNull { it.id == id } ?: return false
        val p = session.withDek { ContainerCodec.openPayload(it, env) } ?: return false
        val now = System.currentTimeMillis()
        val newEnv = session.withDek {
            ContainerCodec.sealPayload(it, id, p.copy(deleted = true, updatedAt = now))
        } ?: return false
        return session.replaceContainer(c.copy(records = c.records.map { if (it.id == id) newEnv else it }))
    }

    fun get(id: String): RecordView? = list().firstOrNull { it.id == id }

    /** D-036: сколько старых меток удаления можно вычистить. */
    fun tombstoneCount(): Int = session.withDek { dek ->
        val c = session.currentContainer() ?: return@withDek 0
        VaultMerger.tombstoneCount(dek, c)
    } ?: 0

    fun compactableCount(): Int = session.withDek { dek ->
        val c = session.currentContainer() ?: return@withDek 0
        VaultMerger.countCompactable(dek, c)
    } ?: 0

    /** D-036: ручное уплотнение. n = удалено меток, 0 = нечего, -1 = отказ записи. */
    fun compactTombstones(): Int {
        // было:
        // val c = session.currentContainer() ?: return -1
        // val n = compactableCount()
        // if (n == 0) return 0
        // val compacted = session.withDek { VaultMerger.compact(it, c) } ?: return -1
        // return if (session.replaceContainer(compacted)) n else -1
        val c = session.currentContainer() ?: return -1
        if (compactableCount() == 0) return 0
        val before = tombstoneCount()
        val compacted = session.withDek { VaultMerger.compact(it, c) } ?: return -1
        if (!session.replaceContainer(compacted)) return -1
        // D-036-fix: merge-before-write мог вернуть метки с диска — мерим факт, не превью.
        // after читается из уже обновлённого контейнера сессии; clamp от отрицательных,
        // если merge принёс больше чужих меток, чем мы вычистили.
        return (before - tombstoneCount()).coerceAtLeast(0)
    }
}