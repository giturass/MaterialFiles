/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.provider.sftp.client

import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.io.IOException
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64
import java.util.Locale

internal data class SftpHostKeyPin(val algorithm: String, val fingerprint: String)

internal data class SftpHostKeyChallenge(
    val host: String,
    val port: Int,
    val pin: SftpHostKeyPin,
    val previousPin: SftpHostKeyPin?
)

/** A challenge never saves a key; only an explicit, still-current approval can do so. */
internal class SftpHostKeyTrust(
    private val readPin: (String, Int) -> SftpHostKeyPin?,
    private val writePin: (String, Int, SftpHostKeyPin) -> Boolean
) {
    @Synchronized
    fun challenge(host: String, port: Int, key: PublicKey): SftpHostKeyChallenge? {
        val normalizedHost = normalizeHost(host)
        val algorithm = KeyType.fromKey(key)
        if (algorithm == KeyType.UNKNOWN) throw IOException("Unsupported SFTP host key")
        val encoded = Buffer.PlainBuffer().putPublicKey(key).compactData
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
        val fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        val pin = SftpHostKeyPin(algorithm.toString(), fingerprint)
        val previous = readPin(normalizedHost, port)
        return if (previous == pin) null else SftpHostKeyChallenge(normalizedHost, port, pin, previous)
    }

    @Synchronized
    fun accept(challenge: SftpHostKeyChallenge): Boolean {
        val current = readPin(challenge.host, challenge.port)
        if (current == challenge.pin) return true
        if (current != challenge.previousPin) return false
        return writePin(challenge.host, challenge.port, challenge.pin)
    }

    @Synchronized
    fun algorithms(host: String, port: Int): List<String> {
        val pin = readPin(normalizeHost(host), port) ?: return emptyList()
        // The RSA key blob uses ssh-rsa even when the handshake signs it with SHA-2.
        return when (pin.algorithm) {
            "ssh-rsa" -> listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa")
            "ssh-rsa-cert-v01@openssh.com" -> listOf(
                "rsa-sha2-512-cert-v01@openssh.com", "rsa-sha2-256-cert-v01@openssh.com", pin.algorithm
            )
            else -> listOf(pin.algorithm)
        }
    }

    private fun normalizeHost(host: String): String =
        host.removeSurrounding("[", "]").lowercase(Locale.ROOT)
}

/** Reject during the handshake, before SSHClient can send any authentication credentials. */
internal class SftpHostKeyVerifier(
    private val host: String,
    private val port: Int,
    private val trust: SftpHostKeyTrust
) : HostKeyVerifier {
    @Volatile
    var challenge: SftpHostKeyChallenge? = null
        private set

    @Volatile
    var failure: IOException? = null
        private set

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean = try {
        challenge = trust.challenge(host, this.port, key)
        failure == null && challenge == null
    } catch (exception: Exception) {
        failure = IOException("无法验证 SFTP 主机密钥。", exception)
        false
    }

    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = try {
        trust.algorithms(host, this.port)
    } catch (exception: Exception) {
        failure = IOException("无法读取 SFTP 主机密钥。", exception)
        emptyList()
    }
}
