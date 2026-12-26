package me.zhanghai.android.files.provider.linux

import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.linux.syscall.Syscall
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

class LinuxCopyMoveJvmTest {
    private val source = "/source".toByteString()
    private val target = "/target".toByteString()
    private val options = CopyOptions(true, true, false, true, 0, null)

    @Before fun prepare() {
        Syscall.reset()
        Syscall.file("/source", "new payload")
        Syscall.file("/target", "old payload")
    }

    private fun assertOldTargetAndNoTemporary() {
        assertEquals("old payload", Syscall.contents("/target"))
        assertEquals("new payload", Syscall.contents("/source"))
        assertFalse(Syscall.files.keys.any { it.toString().contains(".materialfiles-") })
    }

    @Test fun failedPayloadCopyKeepsPreviousTarget() {
        Syscall.failSend = true
        assertThrows(IOException::class.java) { LinuxCopyMove.copy(source, target, options) }
        assertOldTargetAndNoTemporary()
    }

    @Test fun failedOutputCloseKeepsPreviousTarget() {
        Syscall.failClose = true
        assertThrows(IOException::class.java) { LinuxCopyMove.copy(source, target, options) }
        assertOldTargetAndNoTemporary()
    }

    @Test fun failedInputCloseKeepsPreviousTarget() {
        Syscall.failInputClose = true
        assertThrows(IOException::class.java) { LinuxCopyMove.copy(source, target, options) }
        assertOldTargetAndNoTemporary()
    }

    @Test fun temporaryNameCollisionNeverDeletesAnotherClientsFile() {
        Syscall.collideOnCreate = true
        assertThrows(IOException::class.java) { LinuxCopyMove.copy(source, target, options) }
        assertEquals("old payload", Syscall.contents("/target"))
        val other = Syscall.files.entries.single { it.key.toString().contains(".materialfiles-") }
        assertEquals("other client", other.value.bytes.decodeToString())
    }

    @Test fun failedPublicationKeepsPreviousTarget() {
        Syscall.failPublish = true
        assertThrows(IOException::class.java) { LinuxCopyMove.copy(source, target, options) }
        assertOldTargetAndNoTemporary()
    }

    @Test fun successfulReplacementCopiesSourceExtendedAttributes() {
        val attribute = "user.tag".toByteString()
        Syscall.files.getValue(source).attributes[attribute] = "source tag".toByteArray()
        Syscall.files.getValue(target).attributes[attribute] = "target tag".toByteArray()
        LinuxCopyMove.copy(source, target, options)
        assertEquals("new payload", Syscall.contents("/target"))
        assertEquals("source tag", Syscall.files.getValue(target).attributes.getValue(attribute).decodeToString())
        assertFalse(Syscall.removed.contains(target))
        assertFalse(Syscall.files.keys.any { it.toString().contains(".materialfiles-") })
    }

    @Test fun failedCrossDeviceMoveCopyKeepsBothOriginals() {
        Syscall.failSourceRename = true
        Syscall.failSend = true
        assertThrows(IOException::class.java) { LinuxCopyMove.move(source, target, options) }
        assertOldTargetAndNoTemporary()
    }

    @Test fun sameDeviceMoveReplacesWithoutDeletingTargetFirst() {
        LinuxCopyMove.move(source, target, options)
        assertEquals("new payload", Syscall.contents("/target"))
        assertEquals(null, Syscall.contents("/source"))
        assertFalse(Syscall.removed.contains(target))
    }

    @Test fun symbolicLinkReplacementCompletesSuccessfully() {
        Syscall.files.remove(source)
        Syscall.symlink("referent".toByteString(), source)
        LinuxCopyMove.copy(source, target, options)
        assertEquals("referent", Syscall.files.getValue(target).link.toString())
        assertFalse(Syscall.files.keys.any { it.toString().contains(".materialfiles-") })
    }

    @Test fun sourceRemovalFailureRetainsThePublishedDestination() {
        Syscall.failSourceRename = true
        Syscall.failSourceRemoval = true
        assertThrows(IOException::class.java) { LinuxCopyMove.move(source, target, options) }
        assertEquals("new payload", Syscall.contents("/source"))
        assertEquals("new payload", Syscall.contents("/target"))
    }
}
