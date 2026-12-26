package me.zhanghai.android.files.filejob

import java8.nio.file.FileSystemLoopException
import java8.nio.file.LinkOption.NOFOLLOW_LINKS
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption.ATOMIC_MOVE
import java8.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java8.nio.file.StandardCopyOption.REPLACE_EXISTING
import java8.nio.file.StandardOpenOption.CREATE_NEW
import java8.nio.file.StandardOpenOption.WRITE
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.RecoverableFileWrite
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.readSymbolicLink
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.UUID

internal fun writeFileSafely(file: Path, backupDirectory: File, writer: (OutputStream) -> Unit) {
    // Editing a link must keep the link and replace its referent.
    var target = file
    var attributes: BasicFileAttributes? = null
    for (depth in 0..40) {
        attributes = try {
            target.readAttributes(BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            null
        }
        if (attributes?.isSymbolicLink != true) break
        if (depth == 40) throw FileSystemLoopException(file.toString())
        target = target.resolveSibling(target.readSymbolicLink()).normalize()
    }
    if (attributes?.isDirectory == true) throw java.io.IOException("Is a directory: $target")
    if (target.isLinuxPath) {
        val temporary = target.resolveSibling(".materialfiles-${UUID.randomUUID()}.tmp")
        var created = false
        try {
            if (attributes != null) {
                // Preserve ownership, permissions and extended attributes on local replacement.
                target.copyTo(temporary, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                created = true
                temporary.newOutputStream().use(writer)
            } else {
                temporary.newOutputStream(CREATE_NEW, WRITE).use {
                    created = true
                    writer(it)
                }
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Canceled")
            temporary.moveTo(target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            if (created) {
                try {
                    temporary.deleteIfExists()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    } else {
        val existing = attributes != null
        val outputTarget = target
        RecoverableFileWrite.write(object : RecoverableFileWrite.Target {
            override fun openInput() = outputTarget.newInputStream()
            override fun openOutput() = if (existing) outputTarget.newOutputStream()
                else outputTarget.newOutputStream(CREATE_NEW, WRITE)
        }, existing, target.toUri().toString(), backupDirectory, writer)
    }
}
