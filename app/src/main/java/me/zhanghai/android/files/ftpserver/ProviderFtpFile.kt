/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import java8.nio.file.AccessDeniedException
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.LinkOption.NOFOLLOW_LINKS
import java8.nio.file.NoSuchFileException
import java8.nio.file.NotDirectoryException
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import java8.nio.file.attribute.PosixFileAttributeView
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.getFileAttributeView
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.getOwner
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.isReadable
import me.zhanghai.android.files.provider.common.isRegularFile
import me.zhanghai.android.files.provider.common.isWritable
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import org.apache.ftpserver.ftplet.FtpFile
import org.apache.ftpserver.ftplet.User
import org.apache.ftpserver.usermanager.impl.WriteRequest
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

class ProviderFtpFile(
    private val path: Path,
    private val relativePath: Path,
    private val user: User,
    private val homeDirectoryPath: Path
) : Comparable<ProviderFtpFile>, FtpFile {
    // The configured root may itself be an alias such as /sdcard. Every path below it
    // must be checked again when used, including FtpFile instances retained by clients.
    private fun checkPath(allowMissingLeaf: Boolean = false) {
        if (!path.startsWith(homeDirectoryPath) || path != path.normalize()) {
            throw AccessDeniedException(path.toString())
        }
        if (path == homeDirectoryPath) return
        val names = homeDirectoryPath.relativize(path)
        var current = homeDirectoryPath
        for (index in 0 until names.nameCount) {
            current = current.resolve(names.getName(index))
            val attributes = try {
                current.readAttributes(BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (e: NoSuchFileException) {
                if (allowMissingLeaf && index == names.nameCount - 1) return
                throw e
            }
            if (attributes.isSymbolicLink) throw AccessDeniedException(current.toString())
            if (index != names.nameCount - 1 && !attributes.isDirectory) {
                throw NotDirectoryException(current.toString())
            }
        }
    }

    private fun isSafe(allowMissingLeaf: Boolean = false): Boolean =
        try {
            checkPath(allowMissingLeaf)
            true
        } catch (e: IOException) {
            false
        }

    private val linkOptions: Array<LinkOption>
        get() = if (path == homeDirectoryPath) emptyArray() else arrayOf(NOFOLLOW_LINKS)

    override fun getAbsolutePath(): String {
        val path = relativePath.toString()
        return "/$path"
    }

    override fun getName(): String {
        val name = relativePath.fileName.toString()
        return if (name.isNotEmpty()) name else "/"
    }

    override fun isHidden(): Boolean = false

    override fun isDirectory(): Boolean = isSafe() && path.isDirectory(*linkOptions)

    override fun isFile(): Boolean = isSafe() && path.isRegularFile(*linkOptions)

    override fun doesExist(): Boolean = isSafe() && path.exists(*linkOptions)

    override fun isReadable(): Boolean = isSafe() && path.isReadable

    override fun isWritable(): Boolean {
        if (!isSafe(true) || user.authorize(WriteRequest(absolutePath)) == null) {
            return false
        }
        return !path.exists(*linkOptions) || path.isWritable
    }

    override fun isRemovable(): Boolean {
        if (path == homeDirectoryPath || !isSafe()) {
            return false
        }
        if (user.authorize(WriteRequest(absolutePath)) == null) {
            return false
        }
        return path.parent.isWritable
    }

    override fun getOwnerName(): String =
        try {
            checkPath()
            path.getOwner(*linkOptions).name
        } catch (ignored: UnsupportedOperationException) {
            null
        } catch (e: IOException) {
            e.printStackTrace()
            null
        } ?: "user"

    override fun getGroupName(): String {
        return try {
            checkPath()
            path.getFileAttributeView(PosixFileAttributeView::class.java, *linkOptions)
                ?.readAttributes()?.group()?.name
        } catch (e: IOException) {
            e.printStackTrace()
            null
        } catch (ignored: UnsupportedOperationException) {
            null
        } ?: "group"
    }

    override fun getLinkCount(): Int = if (isDirectory) 3 else 1

    override fun getLastModified(): Long =
        try {
            checkPath()
            path.getLastModifiedTime(*linkOptions).toMillis()
        } catch (e: IOException) {
            e.printStackTrace()
            0
        }

    override fun setLastModified(time: Long): Boolean =
        if (!isWritable) {
            false
        } else {
            try {
                checkPath()
                path.getFileAttributeView(BasicFileAttributeView::class.java, *linkOptions)!!
                    .setTimes(FileTime.fromMillis(time), null, null)
                true
            } catch (e: IOException) {
                e.printStackTrace()
                false
            }
        }

    override fun getSize(): Long =
        try {
            checkPath()
            path.readAttributes(BasicFileAttributes::class.java, *linkOptions).size()
        } catch (e: IOException) {
            e.printStackTrace()
            0
        }

    override fun getPhysicalFile(): Path {
        checkPath(true)
        return path
    }

    override fun mkdir(): Boolean =
        if (!isWritable) {
            false
        } else {
            try {
                checkPath(true)
                path.createDirectory()
                true
            } catch (e: IOException) {
                e.printStackTrace()
                false
            }
        }

    override fun delete(): Boolean =
        if (!isRemovable) {
            false
        } else {
            try {
                checkPath()
                path.delete()
                true
            } catch (e: IOException) {
                e.printStackTrace()
                false
            }
        }

    override fun move(destination: FtpFile): Boolean {
        if (!(isRemovable && destination.isWritable)) {
            return false
        }
        val target = destination as? ProviderFtpFile ?: return false
        if (homeDirectoryPath != target.homeDirectoryPath) return false
        return try {
            checkPath()
            target.checkPath(true)
            path.moveTo(target.path)
            true
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
    }

    override fun listFiles(): List<ProviderFtpFile>? {
        return try {
            checkPath()
            path.newDirectoryStream().use { directoryStream ->
                directoryStream.mapNotNull { child ->
                    val file = ProviderFtpFile(
                        child, homeDirectoryPath.relativize(child), user, homeDirectoryPath
                    )
                    file.takeIf { it.isSafe() }
                }.sorted()
            }
        } catch (e: IOException) {
            e.printStackTrace()
            null
        } catch (e: DirectoryIteratorException) {
            e.printStackTrace()
            null
        }
    }

    @Throws(IOException::class)
    override fun createOutputStream(offset: Long): OutputStream {
        if (!isWritable) {
            throw IOException("Not writable: $absolutePath")
        }
        checkPath(true)
        return if (offset == 0L) {
            path.newOutputStream(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE, NOFOLLOW_LINKS)
        } else {
            val channel = path.newByteChannel(StandardOpenOption.WRITE, NOFOLLOW_LINKS)
            var successful = false
            try {
                val size = channel.size()
                if (offset <= size) {
                    if (offset < size) {
                        channel.truncate(offset)
                    }
                    channel.position(offset)
                } else {
                    channel.position(offset - 1)
                    channel.write(ByteBuffer.allocate(1))
                }
                val outputStream = channel.newOutputStream()
                successful = true
                outputStream
            } finally {
                if (!successful) {
                    channel.close()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun createInputStream(offset: Long): InputStream {
        checkPath()
        return if (offset == 0L) {
            path.newInputStream(NOFOLLOW_LINKS)
        } else {
            val channel = path.newByteChannel(StandardOpenOption.READ, NOFOLLOW_LINKS)
            var successful = false
            try {
                channel.position(offset)
                val inputStream = channel.newInputStream()
                successful = true
                inputStream
            } finally {
                if (!successful) {
                    channel.close()
                }
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (javaClass != other?.javaClass) {
            return false
        }
        other as ProviderFtpFile
        return path == other.path
    }

    override fun hashCode(): Int = path.hashCode()

    override fun compareTo(other: ProviderFtpFile): Int = path.compareTo(other.path)
}
