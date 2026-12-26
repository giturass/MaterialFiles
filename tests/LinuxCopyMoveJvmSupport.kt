package me.zhanghai.android.files.provider.linux.syscall

import android.system.OsConstants
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.toByteString
import java.io.FileDescriptor

// Host-only syscall boundary: assertions exercise the production copy/move algorithm.
// This deliberately models ordering and IO failures, not Android/native behavior.
class SyscallException(val functionName: String, val errno: Int) : Exception("$functionName: $errno") {
    fun maybeThrowAtomicMoveNotSupportedException(source: String?, target: String?) {}
    fun maybeThrowInvalidFileNameException(path: String?) {}
    fun toFileSystemException(path: String?, other: String? = null): FileSystemException =
        when (errno) {
            OsConstants.ENOENT -> NoSuchFileException(path, other, message)
            OsConstants.EEXIST -> FileAlreadyExistsException(path, other, message)
            else -> FileSystemException(path, other, message)
        }
}

object Syscall {
    class Entry(var bytes: ByteArray, val mode: Int, val inode: Long,
                var link: ByteString? = null, val attributes: MutableMap<ByteString, ByteArray> = mutableMapOf())
    private class Handle(val path: ByteString, var offset: Int = 0)
    val files = mutableMapOf<ByteString, Entry>()
    val removed = mutableListOf<ByteString>()
    private val handles = mutableMapOf<FileDescriptor, Handle>()
    private var nextInode = 1L
    var failSend = false
    var failClose = false
    var failInputClose = false
    var collideOnCreate = false
    var failPublish = false
    var failSourceRename = false
    var failSourceRemoval = false

    fun reset() {
        files.clear(); removed.clear(); handles.clear(); nextInode = 1
        failSend = false; failClose = false; failPublish = false
        failInputClose = false; collideOnCreate = false
        failSourceRename = false; failSourceRemoval = false
    }

    fun file(path: String, text: String, mode: Int = 0x8000): Entry =
        Entry(text.toByteArray(), mode, nextInode++).also { files[path.toByteString()] = it }

    fun contents(path: String): String? = files[path.toByteString()]?.bytes?.decodeToString()

    fun lstat(path: ByteString): StructStat {
        val entry = files[path] ?: throw SyscallException("lstat", OsConstants.ENOENT)
        val time = StructTimespec(1, 0)
        return StructStat(1, entry.inode, entry.mode, 1, 0, 0, 0,
            entry.bytes.size.toLong(), 4096, 1, time, time, time)
    }
    fun stat(path: ByteString): StructStat = lstat(path)

    fun open(path: ByteString, flags: Int, mode: Int): FileDescriptor {
        if (flags and OsConstants.O_CREAT != 0) {
            if (collideOnCreate) {
                collideOnCreate = false
                files[path] = Entry("other client".toByteArray(), mode, nextInode++)
            }
            if (flags and OsConstants.O_EXCL != 0 && path in files) {
                throw SyscallException("open", OsConstants.EEXIST)
            }
            files[path] = Entry(byteArrayOf(), mode, nextInode++)
        }
        if (path !in files) throw SyscallException("open", OsConstants.ENOENT)
        return FileDescriptor().also { handles[it] = Handle(path) }
    }
    fun close(fd: FileDescriptor) {
        val handle = handles.remove(fd)
        if (failClose) { failClose = false; throw SyscallException("close", 5) }
        if (failInputClose && handle?.path.toString() == "/source") {
            failInputClose = false
            throw SyscallException("close", 5)
        }
    }
    fun sendfile(outFd: FileDescriptor, inFd: FileDescriptor, offset: Any?, count: Long): Long {
        if (failSend) throw SyscallException("sendfile", 5)
        val input = handles.getValue(inFd)
        val output = handles.getValue(outFd)
        val bytes = files.getValue(input.path).bytes
        val end = minOf(bytes.size, input.offset + count.toInt())
        val chunk = bytes.copyOfRange(input.offset, end)
        files.getValue(output.path).bytes += chunk
        input.offset = end
        return chunk.size.toLong()
    }
    fun remove(path: ByteString) {
        if (failSourceRemoval && path.toString() == "/source") throw SyscallException("remove", 13)
        if (files.remove(path) == null) throw SyscallException("remove", OsConstants.ENOENT)
        removed.add(path)
    }
    fun rename(source: ByteString, target: ByteString) {
        if (failSourceRename && source.toString() == "/source") throw SyscallException("rename", 18)
        if (failPublish && source.toString().contains(".materialfiles-")) throw SyscallException("rename", 13)
        val entry = files[source] ?: throw SyscallException("rename", OsConstants.ENOENT)
        if (target in files && (OsConstants.S_ISDIR(entry.mode) != OsConstants.S_ISDIR(files.getValue(target).mode))) {
            throw SyscallException("rename", 21)
        }
        files[target] = entry
        files.remove(source)
    }
    fun mkdir(path: ByteString, mode: Int) {
        if (path in files) throw SyscallException("mkdir", OsConstants.EEXIST)
        files[path] = Entry(byteArrayOf(), mode, nextInode++)
    }
    fun readlink(path: ByteString): ByteString = files.getValue(path).link!!
    fun symlink(target: ByteString, path: ByteString) {
        if (path in files) throw SyscallException("symlink", OsConstants.EEXIST)
        files[path] = Entry(byteArrayOf(), 0xa000, nextInode++, target)
    }
    fun lchown(path: ByteString, uid: Int, gid: Int) {}
    fun chmod(path: ByteString, mode: Int) {}
    fun lutimens(path: ByteString, times: Array<StructTimespec>) {}
    fun llistxattr(path: ByteString): Array<ByteString> = files.getValue(path).attributes.keys.toTypedArray()
    fun lgetxattr(path: ByteString, name: ByteString): ByteArray = files.getValue(path).attributes.getValue(name)
    fun lsetxattr(path: ByteString, name: ByteString, value: ByteArray, flags: Int) {
        files.getValue(path).attributes[name] = value.copyOf()
    }
}
