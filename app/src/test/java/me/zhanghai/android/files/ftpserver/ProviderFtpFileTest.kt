package me.zhanghai.android.files.ftpserver

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption.NOFOLLOW_LINKS
import java8.nio.file.Path
import me.zhanghai.android.files.httpserver.HttpServerTestFileSystem
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProviderFtpFileTest {
    private val fileSystem = HttpServerTestFileSystem()
    private val root = fileSystem.getPath("/")
    private val user = BaseUser().apply {
        name = "user"
        authorities = listOf(WritePermission())
    }

    private fun file(name: String, home: Path = root): ProviderFtpFile {
        val path = fileSystem.getPath(name)
        return ProviderFtpFile(path, home.relativize(path), user, home)
    }

    @Test
    fun rejectsFilesAndDirectoriesBehindSymbolicLinksOnEveryOperation() {
        fileSystem.symbolicLinks.add("/link")
        fileSystem.files["/link/secret"] = "secret".toByteArray()
        fileSystem.directories.add("/link/folder")
        val existing = file("/link/secret")
        assertFalse(existing.doesExist())
        assertFalse(existing.isReadable)
        assertFalse(existing.isWritable)
        assertFalse(existing.isRemovable)
        assertFalse(existing.delete())
        assertFalse(existing.setLastModified(1000))
        assertThrows(IOException::class.java) { existing.createInputStream(0) }
        assertThrows(IOException::class.java) { existing.createInputStream(1) }
        assertThrows(IOException::class.java) { existing.createOutputStream(0) }
        assertThrows(IOException::class.java) { file("/link/new").createOutputStream(0) }
        assertFalse(file("/link/folder").isDirectory)
        assertFalse(file("/link/new-folder").mkdir())
        assertEquals(null, file("/link/folder").listFiles())
        assertEquals("secret", String(fileSystem.files["/link/secret"]!!))
        assertFalse(fileSystem.files.containsKey("/link/new"))
    }

    @Test
    fun retainedFilesAreRecheckedAfterAnAncestorBecomesALink() {
        fileSystem.files["/folder/file"] = byteArrayOf(1)
        fileSystem.files["/source"] = byteArrayOf(2)
        val retained = file("/folder/file")
        val destination = file("/folder/new")
        assertTrue(retained.isReadable)
        assertTrue(destination.isWritable)
        fileSystem.symbolicLinks.add("/folder")
        assertFalse(retained.isReadable)
        assertFalse(retained.isWritable)
        assertFalse(retained.delete())
        assertThrows(IOException::class.java) { retained.createInputStream(0) }
        assertThrows(IOException::class.java) { retained.createOutputStream(0) }
        assertFalse(file("/source").move(destination))
        assertTrue(fileSystem.files.containsKey("/source"))
        assertFalse(fileSystem.files.containsKey("/folder/new"))
    }

    @Test
    fun configuredRootAliasRemainsUsableAndStreamsDoNotFollowLeafLinks() {
        fileSystem.directories.add("/alias")
        fileSystem.symbolicLinks.add("/alias")
        val home = fileSystem.getPath("/alias")
        val folder = file("/alias", home)
        assertTrue(folder.isDirectory)
        assertFalse(folder.isRemovable)
        val child = file("/alias/file", home)
        child.createOutputStream(0).use { it.write(byteArrayOf(1, 2)) }
        assertTrue(NOFOLLOW_LINKS in fileSystem.lastOutputOptions)
        assertEquals(1, child.createInputStream(0).use { it.read() })
        assertTrue(NOFOLLOW_LINKS in fileSystem.lastInputOptions)
        assertEquals("/file", folder.listFiles()!!.single().absolutePath)
    }

    @Test
    fun listingClosesDirectoryStreamsOnSuccessAndIterationFailure() {
        fileSystem.files["/folder/file"] = byteArrayOf(1)
        fileSystem.symbolicLinks.add("/folder/link")
        val folder = file("/folder")
        repeat(20) {
            assertEquals("/folder/file", folder.listFiles()!!.single().absolutePath)
        }
        assertEquals(20, fileSystem.directoryStreamsOpened)
        assertEquals(20, fileSystem.directoryStreamsClosed)
        fileSystem.onDirectoryIteration = { throw DirectoryIteratorException(IOException("failed")) }
        assertEquals(null, folder.listFiles())
        assertEquals(21, fileSystem.directoryStreamsOpened)
        assertEquals(21, fileSystem.directoryStreamsClosed)
    }

    @Test
    fun pathsOutsideTheConfiguredRootAreRejected() {
        val home = fileSystem.getPath("/folder")
        fileSystem.files["/outside"] = byteArrayOf(1)
        val outside = file("/outside", home)
        assertFalse(outside.isReadable)
        assertFalse(outside.isWritable)
        assertFalse(outside.delete())
        assertThrows(IOException::class.java) { outside.createInputStream(0) }
    }
}
