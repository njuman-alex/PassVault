package com.c0dex.passvault.data

import android.net.Uri
import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.merge.VaultMerger
import com.c0dex.passvault.session.SessionManager

/**
 * Синк v1 (FORMAT.md §5): ручное слияние конфликт-копии облака.
 * Только в UNLOCKED (DEK в памяти); правила слияния — VaultMerger.
 * Автодетект конфликт-копий — позже (amendment).
 */
class SyncHelper(
    private val session: SessionManager,
    private val store: VaultFileStore
) {
    sealed class Result {
        object Ok : Result()
        object Locked : Result()
        object ReadFail : Result()
        object ParseFail : Result()
        object WriteFail : Result()
        object ForeignFile : Result()   // D-026
    }

    // D-037: превью без записи
    sealed class PreviewResult {
        data class Ready(val preview: VaultMerger.MergePreview) : PreviewResult()
        object Locked : PreviewResult(); object ReadFail : PreviewResult()
        object ParseFail : PreviewResult(); object ForeignFile : PreviewResult()
    }

    fun previewConflict(other: Uri): PreviewResult {
        if (!session.isUnlocked) return PreviewResult.Locked
        val base = session.currentContainer() ?: return PreviewResult.Locked
        val text = store.read(other) ?: return PreviewResult.ReadFail
        val otherC = try { ContainerCodec.parse(text) } catch (e: Exception) { return PreviewResult.ParseFail }
        val foreign = session.withDek { VaultMerger.isForeign(it, otherC) } ?: return PreviewResult.Locked
        if (foreign) return PreviewResult.ForeignFile
        val p = session.withDek { VaultMerger.preview(it, base, otherC) } ?: return PreviewResult.Locked
        return PreviewResult.Ready(p)
    }

    fun mergeConflict(other: Uri): Result {
        if (!session.isUnlocked) return Result.Locked
        val base = session.currentContainer() ?: return Result.Locked
        val text = store.read(other) ?: return Result.ReadFail
        val otherC = try {
            ContainerCodec.parse(text)
        } catch (e: Exception) {
            return Result.ParseFail
        }
        // D-026: guard чужого/битого файла ДО merge
        val foreign = session.withDek { dek -> VaultMerger.isForeign(dek, otherC) }
            ?: return Result.Locked
        if (foreign) return Result.ForeignFile
        val merged = session.withDek { dek -> VaultMerger.merge(dek, base, otherC) }
            ?: return Result.Locked
        return if (session.replaceContainer(merged)) Result.Ok else Result.WriteFail
    }
}