package me.zhanghai.android.files.provider.common

import me.zhanghai.android.files.httpserver.HttpServerTestFileSystem
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

class FileReplacementJvmTest {
    private val fileSystem = HttpServerTestFileSystem()
    private val temporary = fileSystem.getPath("/temporary")
    private val target = fileSystem.getPath("/target")

    @Before fun prepare() {
        fileSystem.files["/temporary"] = "new payload".toByteArray()
        fileSystem.files["/target"] = "old payload".toByteArray()
    }

    private fun contents(path: String) = fileSystem.files[path]?.decodeToString()
    private fun backup() = fileSystem.files.keys.single { it.endsWith(".bak") }

    @Test fun successfulPublicationKeepsOldFileUntilNewPayloadIsReady() {
        fileSystem.onMove = { from, _ ->
            if (from == "/target") {
                assertEquals("old payload", contents("/target"))
                assertEquals("new payload", contents("/temporary"))
            }
        }
        replaceFile(temporary, target)
        assertEquals("new payload", contents("/target"))
        assertFalse(fileSystem.files.keys.any { it.endsWith(".bak") })
        assertFalse(fileSystem.files.containsKey("/temporary"))
    }

    @Test fun failedPublicationRestoresOldFile() {
        fileSystem.onMove = { from, _ -> if (from == "/temporary") throw IOException("publish failed") }
        assertThrows(IOException::class.java) { replaceFile(temporary, target) }
        assertEquals("old payload", contents("/target"))
        assertEquals("new payload", contents("/temporary"))
        assertFalse(fileSystem.files.keys.any { it.endsWith(".bak") })
    }

    @Test fun failedRollbackRetainsOriginalBackupAndReportsItsLocation() {
        fileSystem.onMove = { from, _ ->
            if (from == "/temporary" || from.endsWith(".bak")) throw IOException("move failed")
        }
        val failure = assertThrows(IOException::class.java) { replaceFile(temporary, target) }
        val backup = backup()
        assertEquals("old payload", contents(backup))
        assertEquals(null, contents("/target"))
        assertTrue(failure.suppressed.single().message!!.contains(backup))
    }

    @Test fun lateTargetIsNeverOverwrittenByPublicationOrRollback() {
        fileSystem.onMove = { from, _ ->
            if (from == "/temporary") fileSystem.files["/target"] = "other client".toByteArray()
        }
        assertThrows(IOException::class.java) { replaceFile(temporary, target) }
        assertEquals("other client", contents("/target"))
        assertEquals("old payload", contents(backup()))
        assertEquals("new payload", contents("/temporary"))
    }

    @Test fun directoryTargetsAreRejectedWithoutMovingAnyFiles() {
        fileSystem.files.remove("/target")
        fileSystem.directories.add("/target")
        fileSystem.onMove = { _, _ -> fail("Directory replacement must not move files") }
        assertThrows(IOException::class.java) { replaceFile(temporary, target) }
        assertTrue("/target" in fileSystem.directories)
        assertEquals("new payload", contents("/temporary"))
    }

    @Test fun interruptionAfterBackupRestoresOldFileAndTheInterruptFlag() {
        fileSystem.onMove = { from, _ ->
            if (from == "/target") Thread.currentThread().interrupt()
            if (from.endsWith(".bak")) assertFalse(Thread.currentThread().isInterrupted)
        }
        try {
            assertThrows(InterruptedIOException::class.java) { replaceFile(temporary, target) }
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals("old payload", contents("/target"))
            assertFalse(fileSystem.files.keys.any { it.endsWith(".bak") })
        } finally {
            Thread.interrupted()
        }
    }
}
