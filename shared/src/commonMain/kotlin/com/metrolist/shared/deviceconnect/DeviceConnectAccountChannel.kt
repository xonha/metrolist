/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.metrolist.shared.deviceconnect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

// Network limit only: decrypted inner frames retain the existing 64 KiB budget.
internal const val DEVICE_CONNECT_ACCOUNT_MAX_FRAME_BYTES = 2 * DEVICE_CONNECT_MAX_FRAME_BYTES
private const val ACCOUNT_DOMAIN = "metrolist-device-connect-account-v1"
private const val ACCOUNT_WIRE = "DCA1"
private const val ACCOUNT_KEY_BYTES = 32
private const val ACCOUNT_PREFLIGHT_BYTES = 4096
private const val ACCOUNT_TIMEOUT_MILLIS = 10_000L

internal fun deviceConnectAccountDiscoveryTag(
    accountKey: ByteArray,
    epoch: Long,
): String {
    require(accountKey.size == ACCOUNT_KEY_BYTES)
    require(epoch >= 0)
    return DeviceCrypto
        .hmacSha256(accountKey, "$ACCOUNT_DOMAIN/discovery/$epoch".encodeToByteArray())
        .copyOf(16)
        .toBase64()
        .replace('+', '-')
        .replace('/', '_')
        .trimEnd('=')
}

internal fun deviceConnectAccountAlias(): String =
    DeviceCrypto
        .secureRandomBytes(16)
        .toBase64()
        .replace('+', '-')
        .replace('/', '_')
        .trimEnd('=')

/** Owns the transport after entry, including on cancellation or failed authentication. */
internal suspend fun authenticateDeviceConnectAccountChannel(
    channel: DeviceChannel,
    accountKey: ByteArray,
    incoming: Boolean,
): DeviceChannel {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val raw = Channel<String>(1)
    val plaintext = Channel<String>(1)
    val closeMutex = Mutex()
    var closed = false

    suspend fun dispose(cause: Throwable? = null) =
        withContext(NonCancellable) {
            closeMutex.withLock {
                if (!closed) {
                    closed = true
                    raw.cancel()
                    // Do not deliver queued frames after any protocol failure.
                    if (cause == null) plaintext.close() else plaintext.cancel()
                    try {
                        withTimeout(ACCOUNT_TIMEOUT_MILLIS) { channel.close() }
                    } catch (_: Exception) {
                        // Cleanup must not replace the authentication failure or cancellation.
                    } finally {
                        scope.cancel()
                    }
                }
            }
        }
    try {
        require(accountKey.size == ACCOUNT_KEY_BYTES) { "invalid account key" }
        val key = accountKey.copyOf()
        // Exactly one subscription for both preflight and application frames. Backpressure
        // limits retained data even when the consumer has not subscribed yet.
        scope.launch {
            try {
                var preflightFrames = 0
                channel.incoming.collect { text ->
                    val maximum =
                        if (preflightFrames < 2) ACCOUNT_PREFLIGHT_BYTES.toLong() else DEVICE_CONNECT_ACCOUNT_MAX_FRAME_BYTES
                    require(text.length.toLong() <= maximum && text.encodeToByteArray().size <= maximum) {
                        "oversized account frame"
                    }
                    if (preflightFrames < 2) preflightFrames++
                    raw.send(text)
                }
                raw.close()
            } catch (failure: Throwable) {
                raw.close(failure)
                dispose(failure)
            }
        }
        val localRole = if (incoming) DeviceConnectRole.RESPONDER else DeviceConnectRole.INITIATOR
        val peerRole = if (incoming) DeviceConnectRole.INITIATOR else DeviceConnectRole.RESPONDER
        val nonce = DeviceCrypto.secureRandomBytes(32)

        suspend fun receiveField(phase: String): String {
            val text = raw.receive()
            require(text.length <= ACCOUNT_PREFLIGHT_BYTES) { "oversized account preflight" }
            val fields = text.split(':', limit = 5)
            require(fields.size == 4 && fields[0] == ACCOUNT_WIRE && fields[1] == phase && fields[2] == peerRole.wireName) {
                "invalid account preflight"
            }
            require(fields[3].length == 44 && fields[3].fromBase64().size == 32) { "invalid account proof or nonce" }
            return fields[3]
        }
        val transcript =
            withTimeout(ACCOUNT_TIMEOUT_MILLIS) {
                if (!incoming) channel.send("$ACCOUNT_WIRE:hello:${localRole.wireName}:${nonce.toBase64()}")
                val peerNonce = receiveField("hello").fromBase64()
                require(!nonce.contentEquals(peerNonce)) { "reflected account nonce" }
                if (incoming) channel.send("$ACCOUNT_WIRE:hello:${localRole.wireName}:${nonce.toBase64()}")
                val initiatorNonce = if (incoming) peerNonce else nonce
                val responderNonce = if (incoming) nonce else peerNonce
                val hash = DeviceCrypto.sha256("$ACCOUNT_DOMAIN/transcript".encodeToByteArray() + initiatorNonce + responderNonce)

                fun proof() = deviceConnectProof(key, ACCOUNT_DOMAIN, localRole, "", "", hash)

                fun verify(proof: String) {
                    require(deviceConnectProofMatches(key, proof, ACCOUNT_DOMAIN, peerRole, "", "", hash)) {
                        "account authentication failed"
                    }
                }
                if (!incoming) channel.send("$ACCOUNT_WIRE:proof:${localRole.wireName}:${proof()}")
                verify(receiveField("proof"))
                if (incoming) channel.send("$ACCOUNT_WIRE:proof:${localRole.wireName}:${proof()}")
                hash
            }

        fun directionKey(role: DeviceConnectRole) =
            DeviceCrypto.hkdfSha256(
                key,
                transcript,
                "$ACCOUNT_DOMAIN/key/${role.wireName}".encodeToByteArray(),
            )
        val sendKey = directionKey(localRole)
        val receiveKey = directionKey(peerRole)
        key.fill(0)

        fun aad(
            role: DeviceConnectRole,
            sequence: Long,
        ) = "$ACCOUNT_DOMAIN/frame/${role.wireName}/$sequence".encodeToByteArray()
        scope.launch {
            var sequence = 0L
            var failure: Throwable? = null
            try {
                for (text in raw) {
                    val fields = text.split(':', limit = 5)
                    require(fields.size == 4 && fields[0] == ACCOUNT_WIRE && fields[1] == "frame") { "invalid account frame" }
                    val next = fields[2].toLongOrNull()
                    require(sequence < Long.MAX_VALUE && next == sequence + 1 && fields[2] == next.toString()) {
                        "invalid account sequence"
                    }
                    val encrypted = fields[3].fromBase64()
                    require(encrypted.size.toLong() in 28..(DEVICE_CONNECT_MAX_FRAME_BYTES + 28)) { "invalid account ciphertext" }
                    val bytes = DeviceCrypto.aesGcmDecrypt(receiveKey, encrypted, aad(peerRole, next!!))
                    require(bytes.size <= DEVICE_CONNECT_MAX_FRAME_BYTES) { "oversized account plaintext" }
                    val decoded = bytes.decodeToString(throwOnInvalidSequence = true)
                    sequence = next
                    plaintext.send(decoded)
                }
            } catch (caught: Throwable) {
                failure = caught
            } finally {
                dispose(failure)
            }
        }
        currentCoroutineContext().ensureActive()
        return object : DeviceChannel {
            override val remoteHost: String? = channel.remoteHost
            override val incoming: Flow<String> = plaintext.receiveAsFlow()
            private val sendMutex = Mutex()
            private var sequence = 0L

            override suspend fun send(text: String) {
                try {
                    sendMutex.withLock {
                        check(scope.isActive) { "account channel closed" }
                        require(text.length.toLong() <= DEVICE_CONNECT_MAX_FRAME_BYTES) { "oversized account plaintext" }
                        val bytes = text.encodeToByteArray()
                        require(bytes.size <= DEVICE_CONNECT_MAX_FRAME_BYTES) { "oversized account plaintext" }
                        check(sequence < Long.MAX_VALUE) { "account sequence exhausted" }
                        sequence++
                        val encrypted = DeviceCrypto.aesGcmEncrypt(sendKey, bytes, aad(localRole, sequence))
                        withTimeout(ACCOUNT_TIMEOUT_MILLIS) {
                            channel.send("$ACCOUNT_WIRE:frame:$sequence:${encrypted.toBase64()}")
                        }
                    }
                } catch (failure: Throwable) {
                    dispose(failure)
                    throw failure
                }
            }

            override suspend fun close() = dispose()
        }
    } catch (failure: Throwable) {
        dispose(failure)
        throw failure
    }
}
