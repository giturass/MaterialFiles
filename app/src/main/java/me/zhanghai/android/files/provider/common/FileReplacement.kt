package me.zhanghai.android.files.provider.common

import java8.nio.file.LinkOption.NOFOLLOW_LINKS
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption.ATOMIC_MOVE
import java8.nio.file.StandardCopyOption.REPLACE_EXISTING
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID

/** Publish a closed payload, retaining the previous file until replacement succeeds. */
internal fun replaceFile(temporary: Path, target: Path) {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Canceled")
    if (target.isLinuxPath) {
        temporary.moveTo(target, ATOMIC_MOVE, REPLACE_EXISTING)
        return
    }
    val existing = try {
        target.readAttributes(BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }
    if (existing == null) {
        temporary.moveTo(target)
        return
    }
    if (existing.isDirectory) throw IOException("Is a directory: $target")
    val backup = target.resolveSibling(".materialfiles-${UUID.randomUUID()}.bak")
    target.moveTo(backup, NOFOLLOW_LINKS)
    try {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Canceled")
        temporary.moveTo(target, NOFOLLOW_LINKS)
    } catch (e: Exception) {
        val interrupted = Thread.interrupted()
        try {
            // Never replace a file another client may have created during publication.
            backup.moveTo(target, NOFOLLOW_LINKS)
        } catch (restoreError: Exception) {
            e.addSuppressed(IOException("Original file backup: $backup", restoreError))
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        throw e
    }
    try {
        backup.deleteIfExists()
    } catch (e: Exception) {
        // The output is complete; a cleanup failure must not turn it into a failed copy.
        e.printStackTrace()
    }
}
