/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import java.io.IOException
import java.io.File
import java.util.UUID
import me.zhanghai.android.files.app.application

internal object ForeignCopyMove {
    @Throws(IOException::class)
    fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        }
        val linkOptions = if (copyOptions.noFollowLinks) {
            arrayOf(LinkOption.NOFOLLOW_LINKS)
        } else {
            emptyArray()
        }
        val sourceAttributes = source.readAttributes(BasicFileAttributes::class.java, *linkOptions)
        if (!(sourceAttributes.isRegularFile || sourceAttributes.isDirectory
                || sourceAttributes.isSymbolicLink)) {
            throw IOException("Cannot copy special file to foreign provider")
        }
        if (!copyOptions.replaceExisting && target.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        if (copyOptions.replaceExisting && sourceAttributes.isRegularFile) {
            if (target.parent == null) {
                val existing = try {
                    target.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    true
                } catch (_: NoSuchFileException) {
                    false
                }
                source.newInputStream(*linkOptions).use { input ->
                    RecoverableFileWrite.write(object : RecoverableFileWrite.Target {
                        override fun openInput() = target.newInputStream()
                        override fun openOutput() = if (existing) target.newOutputStream()
                            else target.newOutputStream(StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE)
                    }, existing, target.toUri().toString(),
                        File(application.filesDir, "file-write-backups")) { output ->
                        input.copyTo(output, copyOptions.progressIntervalMillis,
                            copyOptions.progressListener)
                    }
                }
                return
            }
            val temporary = target.resolveSibling(".materialfiles-${UUID.randomUUID()}.tmp")
            var copied = false
            try {
                val temporaryOptions = CopyOptions(
                    false, copyOptions.copyAttributes, false, copyOptions.noFollowLinks,
                    copyOptions.progressIntervalMillis, copyOptions.progressListener
                )
                copy(source, temporary, *temporaryOptions.toArray())
                copied = true
                replaceFile(temporary, target)
            } finally {
                if (copied) {
                    try {
                        temporary.deleteIfExists()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            return
        }
        when {
            sourceAttributes.isRegularFile -> {
                val openOptions = if (copyOptions.noFollowLinks) {
                    arrayOf(LinkOption.NOFOLLOW_LINKS)
                } else {
                    emptyArray()
                }
                var targetCreated = false
                var successful = false
                try {
                    source.newInputStream(*openOptions).use { inputStream ->
                        target.newOutputStream(
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                        ).use { outputStream ->
                            targetCreated = true
                            inputStream.copyTo(
                                outputStream, copyOptions.progressIntervalMillis,
                                copyOptions.progressListener
                            )
                        }
                    }
                    successful = true
                } finally {
                    if (targetCreated && !successful) {
                        try {
                            target.deleteIfExists()
                        } catch (e: IOException) {
                            e.printStackTrace()
                        } catch (e: UnsupportedOperationException) {
                            e.printStackTrace()
                        }
                    }
                }
            }
            sourceAttributes.isDirectory -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                target.createDirectory()
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            sourceAttributes.isSymbolicLink -> {
                val sourceTarget = source.readSymbolicLink()
                try {
                    // Might throw UnsupportedOperationException, so we cannot delete beforehand.
                    target.createSymbolicLink(sourceTarget)
                } catch (e: FileAlreadyExistsException) {
                    if (!copyOptions.replaceExisting) {
                        throw e
                    }
                    target.deleteIfExists()
                    target.createSymbolicLink(sourceTarget)
                }
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            else -> throw AssertionError()
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from
        // now on.
        val lastModifiedTime = sourceAttributes.lastModifiedTime()
            .takeIf { it != FileTime::class.EPOCH }
        val lastAccessTime = if (copyOptions.copyAttributes) {
            sourceAttributes.lastAccessTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        val creationTime = if (copyOptions.copyAttributes) {
            sourceAttributes.creationTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        try {
            target.getFileAttributeView(BasicFileAttributeView::class.java)
                ?.setTimes(lastModifiedTime, lastAccessTime, creationTime)
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: UnsupportedOperationException) {
            e.printStackTrace()
        }
    }

    @Throws(IOException::class)
    fun move(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw AtomicMoveNotSupportedException(
                source.toString(), target.toString(),
                "Cannot move file atomically to foreign provider"
            )
        }
        val optionsForCopy = if (copyOptions.copyAttributes && copyOptions.noFollowLinks) {
            options
        } else {
            CopyOptions(
                copyOptions.replaceExisting, true, false, true, copyOptions.progressIntervalMillis,
                copyOptions.progressListener
            ).toArray()
        }
        copy(source, target, *optionsForCopy)
        // The completed target replaces its old contents and must remain recoverable.
        source.delete()
    }
}
