/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.provider.sftp.client

import android.content.Context
import java8.nio.file.AccessDeniedException
import me.zhanghai.android.files.provider.common.UserAction
import me.zhanghai.android.files.provider.common.UserActionRequiredException
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.coroutines.Continuation

class SftpHostKeyTrustTest {
    @Test
    fun unknownKeyIsRejectedBeforeApprovalAndHasAnOpenSshFingerprint() {
        val storage = Storage()
        val trust = storage.trust()
        val key = key()
        val verifier = SftpHostKeyVerifier("example.org", 22, trust)
        assertFalse(verifier.verify("example.org", 22, key))
        val challenge = checkNotNull(verifier.challenge)
        assertNull(challenge.previousPin)
        assertEquals("ssh-rsa", challenge.pin.algorithm)
        assertEquals(independentFingerprint(key), challenge.pin.fingerprint)
        assertTrue(storage.pins.isEmpty())
        assertEquals(0, storage.writes)
    }

    @Test
    fun approvalPersistsThePinAndARecreatedVerifierAcceptsOnlyThatKey() {
        val storage = Storage()
        val key = key()
        val trust = storage.trust()
        val challenge = checkNotNull(trust.challenge("EXAMPLE.org", 22, key))
        assertTrue(trust.accept(challenge))
        assertTrue(trust.accept(challenge))
        assertEquals(1, storage.writes)
        val verifier = SftpHostKeyVerifier("example.ORG", 22, storage.trust())
        assertTrue(verifier.verify("example.ORG", 22, key))
        assertEquals(listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa"),
            verifier.findExistingAlgorithms("example.ORG", 22))
        assertFalse(verifier.verify("example.ORG", 22, key()))
    }

    @Test
    fun rejectingAChangedKeyKeepsThePreviouslyTrustedPin() {
        val storage = Storage()
        val trust = storage.trust()
        val original = key()
        val accepted = checkNotNull(trust.challenge("server", 22, original))
        assertTrue(trust.accept(accepted))
        val verifier = SftpHostKeyVerifier("server", 22, trust)
        assertFalse(verifier.verify("server", 22, key()))
        assertEquals(accepted.pin, checkNotNull(verifier.challenge).previousPin)
        // Rejecting the dialog performs no accept() call and must leave storage unchanged.
        assertEquals(accepted.pin, storage.pins["server" to 22])
        assertEquals(1, storage.writes)
        assertTrue(SftpHostKeyVerifier("server", 22, trust).verify("server", 22, original))
    }

    @Test
    fun acceptingAChangedKeyRequiresItsCurrentPreviousPin() {
        val storage = Storage()
        val trust = storage.trust()
        val original = key()
        assertTrue(trust.accept(checkNotNull(trust.challenge("server", 22, original))))
        val replacement = key()
        val changed = checkNotNull(trust.challenge("server", 22, replacement))
        assertNotNull(changed.previousPin)
        assertTrue(trust.accept(changed))
        assertNull(trust.challenge("server", 22, replacement))
        assertNotNull(trust.challenge("server", 22, original))
    }

    @Test
    fun staleUnknownAndChangedPromptsCannotOverwriteANewerApproval() {
        val storage = Storage()
        val trust = storage.trust()
        val first = checkNotNull(trust.challenge("server", 22, key()))
        val staleUnknown = checkNotNull(trust.challenge("server", 22, key()))
        assertTrue(trust.accept(first))
        assertFalse(trust.accept(staleUnknown))
        val second = checkNotNull(trust.challenge("server", 22, key()))
        val staleChanged = checkNotNull(trust.challenge("server", 22, key()))
        assertTrue(trust.accept(second))
        assertFalse(trust.accept(staleChanged))
        assertEquals(second.pin, storage.pins["server" to 22])
        assertEquals(2, storage.writes)
    }

    @Test
    fun aFailedPersistentWriteNeverTrustsTheKey() {
        val storage = Storage().apply { writable = false }
        val trust = storage.trust()
        val key = key()
        val challenge = checkNotNull(trust.challenge("server", 22, key))
        assertFalse(trust.accept(challenge))
        assertFalse(SftpHostKeyVerifier("server", 22, trust).verify("server", 22, key))
        assertTrue(storage.pins.isEmpty())
    }

    @Test
    fun pinsAreScopedToHostAndPortAndNormalizeIpv6Brackets() {
        val storage = Storage()
        val trust = storage.trust()
        val key = key()
        assertTrue(trust.accept(checkNotNull(trust.challenge("[2001:DB8::1]", 22, key))))
        assertNull(trust.challenge("2001:db8::1", 22, key))
        assertNotNull(trust.challenge("2001:db8::1", 2222, key))
        assertNotNull(trust.challenge("2001:db8::2", 22, key))
        assertTrue(trust.algorithms("2001:db8::1", 2222).isEmpty())
    }

    @Test
    fun unreadablePinsFailClosedEvenIfALaterReadSucceeds() {
        val storage = Storage()
        val key = key()
        val challenge = checkNotNull(storage.trust().challenge("server", 22, key))
        assertTrue(storage.trust().accept(challenge))
        var failRead = true
        val trust = SftpHostKeyTrust({ host, port ->
            if (failRead) throw IOException("Unreadable pin store")
            storage.pins[host to port]
        }, { _, _, _ -> error("Verification must not save pins") })
        val verifier = SftpHostKeyVerifier("server", 22, trust)
        assertTrue(verifier.findExistingAlgorithms("server", 22).isEmpty())
        assertNotNull(verifier.failure)
        failRead = false
        assertFalse(verifier.verify("server", 22, key))
    }

    @Test
    fun clientExceptionPreservesTheUserActionWithoutAddingACauseCycle() {
        val request = object : UserActionRequiredException("server:22", null, "Confirm host key") {
            override fun getUserAction(continuation: Continuation<Boolean>, context: Context): UserAction =
                error("Exception conversion must not launch the dialog")
        }
        assertSame(request, ClientException(request).toFileSystemException("/file"))
        assertEquals("Confirm host key", request.reason)
        assertNull(request.cause)
    }

    @Test
    fun ordinarySftpFailuresKeepTheirFileSystemMapping() {
        val failure = ClientException(SFTPException(Response.StatusCode.PERMISSION_DENIED, "Denied"))
        val converted = failure.toFileSystemException("/file")
        assertTrue(converted is AccessDeniedException)
        assertSame(failure, converted.cause)
        assertEquals("/file", converted.file)
    }

    private class Storage {
        val pins = mutableMapOf<Pair<String, Int>, SftpHostKeyPin>()
        var writes = 0
        var writable = true
        fun trust() = SftpHostKeyTrust(
            { host, port -> pins[host to port] },
            { host, port, pin ->
                writes++
                if (writable) pins[host to port] = pin
                writable
            }
        )
    }

    private fun key(): PublicKey = KeyPairGenerator.getInstance("RSA").apply {
        initialize(2048)
    }.generateKeyPair().public

    /** Encode the RFC 4253 RSA blob independently of SSHJ's Buffer. */
    private fun independentFingerprint(key: PublicKey): String {
        val rsa = key as RSAPublicKey
        val encoded = ByteArrayOutputStream()
        DataOutputStream(encoded).use { output ->
            for (field in listOf("ssh-rsa".toByteArray(Charsets.US_ASCII),
                    rsa.publicExponent.toByteArray(), rsa.modulus.toByteArray())) {
                output.writeInt(field.size)
                output.write(field)
            }
        }
        return "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()))
    }
}
