package com.c0dex.desktop.data

import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.merge.VaultMerger
import com.c0dex.desktop.io.VaultFileIO
import com.c0dex.desktop.session.DesktopSession
import java.nio.file.Path

/** Синк v1 десктопа (зеркало Android SyncHelper). Только в UNLOCKED. */
class DesktopSync(private val session: DesktopSession) {
    sealed class Result {
        object Ok : Result(); object Locked : Result(); object ReadFail : Result()
        object ParseFail : Result(); object ForeignFile : Result(); object WriteFail : Result()
    }

    // D-037: превью без записи
    sealed class PreviewResult {
        data class Ready(val preview: VaultMerger.MergePreview) : PreviewResult()
        object Locked : PreviewResult(); object ReadFail : PreviewResult()
        object ParseFail : PreviewResult(); object ForeignFile : PreviewResult()
    }

    fun previewConflict(other: Path): PreviewResult {
        if (!session.isUnlocked) return PreviewResult.Locked
        val base = session.currentContainer() ?: return PreviewResult.Locked
        val text = VaultFileIO.read(other) ?: return PreviewResult.ReadFail
        val otherC = try { ContainerCodec.parse(text) } catch (e: Exception) { return PreviewResult.ParseFail }
        val foreign = session.withDek { VaultMerger.isForeign(it, otherC) } ?: return PreviewResult.Locked
        if (foreign) return PreviewResult.ForeignFile
        val p = session.withDek { VaultMerger.preview(it, base, otherC) } ?: return PreviewResult.Locked
        return PreviewResult.Ready(p)
    }

    fun mergeConflict(other: Path): Result {
        if (!session.isUnlocked) return Result.Locked
        val base = session.currentContainer() ?: return Result.Locked
        val text = VaultFileIO.read(other) ?: return Result.ReadFail
        val otherC = try { ContainerCodec.parse(text) } catch (e: Exception) { return Result.ParseFail }
        val foreign = session.withDek { dek -> VaultMerger.isForeign(dek, otherC) } ?: return Result.Locked
        if (foreign) return Result.ForeignFile
        val merged = session.withDek { dek -> VaultMerger.merge(dek, base, otherC) } ?: return Result.Locked
        return if (session.replaceContainer(merged)) Result.Ok else Result.WriteFail
    }
}