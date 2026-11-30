/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.metrolist.shared.deviceconnect

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.BrowseResponse
import com.metrolist.innertubex.models.response.CreatePlaylistResponse
import com.metrolist.innertubex.utils.sanitizeCookieString
import com.metrolist.shared.api.DeviceConnectAccountPlaylist
import com.metrolist.shared.api.FEED_RESPONSE_LIMIT
import com.metrolist.shared.api.SMALL_RESPONSE_LIMIT
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.bodyLimited
import com.metrolist.shared.api.parseDeviceConnectAccountPlaylist
import com.metrolist.shared.model.isEditablePlaylistId
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import io.ktor.http.isSuccess
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// The description prefix identifies the playlist; titles are only display names and search hints.
private const val ACCOUNT_KEY_DESCRIPTION_PREFIX = "metrolist-device-connect-account-v1/key/"

// Brand names, not localized labels. The fallback avoids two playlists named Metrolist in the library.
private const val ACCOUNT_PLAYLIST_TITLE = "Metrolist"
private const val ACCOUNT_PLAYLIST_FALLBACK_TITLE = "metrolist-device-connect"
private const val ACCOUNT_PLAYLIST_LEGACY_TITLE = "metrolist-device-connect-account-v1"
private val ACCOUNT_PLAYLIST_TITLES =
    listOf(ACCOUNT_PLAYLIST_FALLBACK_TITLE, ACCOUNT_PLAYLIST_TITLE, ACCOUNT_PLAYLIST_LEGACY_TITLE)

/** The account-link playlist ID cached for this account, used to give it a library cover. */
internal fun Settings.deviceConnectAccountPlaylistId(): String? =
    runCatching {
        val raw = deviceConnectAccountKeyCache
        if (raw.isBlank()) return null
        (Json.parseToJsonElement(raw) as? JsonObject)
            ?.get("playlistId")
            ?.let { it as? JsonPrimitive }
            ?.content
            ?.takeIf { it.isEditablePlaylistId() }
    }.getOrNull()

private const val ACCOUNT_KEY_REFRESH_MILLIS = 10 * 60 * 1000L
private const val ACCOUNT_KEY_SIZE = 32

internal class DeviceConnectAccountKey(
    private val repository: YouTubeRepository = GlobalYouTube.repository,
) {
    private val settings: Settings = Settings.shared

    @Serializable
    private data class StoredKey(
        val fingerprint: String,
        val playlistId: String,
        val key: String = "",
        val rescan: Boolean = false,
        // Only a successful creation response may establish initialization provenance.
        val initializing: Boolean = false,
    )

    private data class Binding(
        val identity: AccountIdentitySnapshot,
        val cookie: String,
        val dataSyncId: String,
        val authUser: String,
        val credentialRevision: Long,
    )

    private data class ValidatedKey(
        val binding: Binding,
        val stored: StoredKey,
        val checkedAt: TimeMark,
    )

    private val mutex = Mutex()
    private val stateLock = SynchronizedObject()
    private var generation = 0L
    private var validated: ValidatedKey? = null

    suspend fun resolve(
        identity: AccountIdentitySnapshot,
        forceRefresh: Boolean = false,
    ): ByteArray = mutex.withLock { resolveLocked(identity, forceRefresh, rotate = false) }

    suspend fun reset(identity: AccountIdentitySnapshot): ByteArray =
        mutex.withLock { resolveLocked(identity, forceRefresh = true, rotate = true) }

    /** Forget authentication material, but retain this account's playlist locator. */
    fun clearLocal() {
        synchronized(stateLock) {
            generation++
            validated = null
            val stored = runCatching { readStored() }.getOrNull()
            settings.deviceConnectAccountKeyCache =
                stored?.copy(key = "")?.let { Json.encodeToString(it) }.orEmpty()
        }
    }

    private fun binding(identity: AccountIdentitySnapshot): Binding {
        require(identity.resolved && !identity.anonymous && identity.fingerprint.isNotBlank()) {
            "Resolved YouTube account identity is required"
        }
        val result =
            Binding(
                identity,
                settings.innerTubeCookie,
                settings.dataSyncId,
                settings.innerTubeAuthUser,
                settings.deviceConnectAccountCredentialRevision,
            )
        check(AccountIdentity.snapshot() == identity) { "YouTube account identity changed" }
        return result
    }

    private fun requireCurrent(
        expected: Binding,
        expectedGeneration: Long,
    ) {
        if (settings.innerTubeCookie != expected.cookie ||
            settings.dataSyncId != expected.dataSyncId ||
            settings.innerTubeAuthUser != expected.authUser ||
            settings.deviceConnectAccountCredentialRevision != expected.credentialRevision ||
            AccountIdentity.snapshot() != expected.identity ||
            synchronized(stateLock) { generation != expectedGeneration }
        ) {
            throw CancellationException("YouTube account changed")
        }
    }

    private fun readStored(): StoredKey? {
        val raw = settings.deviceConnectAccountKeyCache
        if (raw.isBlank()) return null
        return Json.decodeFromString<StoredKey>(raw).also {
            check(it.fingerprint.isNotBlank() && it.playlistId.isEditablePlaylistId()) { "Invalid account key cache" }
        }
    }

    private suspend fun resolveLocked(
        identity: AccountIdentitySnapshot,
        forceRefresh: Boolean,
        rotate: Boolean,
    ): ByteArray {
        val expected = binding(identity)
        val expectedGeneration = synchronized(stateLock) { generation }
        requireCurrent(expected, expectedGeneration)
        val stored =
            synchronized(stateLock) {
                readStored()?.takeIf { it.fingerprint == identity.fingerprint }.also {
                    if (it == null && settings.deviceConnectAccountKeyCache.isNotBlank()) {
                        settings.deviceConnectAccountKeyCache = ""
                        validated = null
                    }
                }
            }
        val cached = synchronized(stateLock) { validated }
        if (!forceRefresh && !rotate && stored?.rescan != true && cached != null && cached.binding == expected &&
            cached.stored == stored && cached.checkedAt.elapsedNow().inWholeMilliseconds < ACCOUNT_KEY_REFRESH_MILLIS
        ) {
            requireCurrent(expected, expectedGeneration)
            return decodeKey(cached.stored.key)
        }
        // A full scan on force/expiry makes simultaneous first-use playlists converge.
        val rescan =
            forceRefresh || rotate || stored == null || stored.rescan ||
                (cached != null && cached.checkedAt.elapsedNow().inWholeMilliseconds >= ACCOUNT_KEY_REFRESH_MILLIS)
        // Never fall back to a previously validated key after a failed privacy/refresh check.
        synchronized(stateLock) { validated = null }
        val session = repository.deviceConnectAccountSession()
        check(
            session.cookie == sanitizeCookieString(expected.cookie) &&
                session.dataSyncId.orEmpty() == expected.dataSyncId &&
                session.authUser == expected.authUser,
        ) { "YouTube session does not match the current account" }
        val resolved =
            repository.withDeviceConnectAccountSession(session) { requestTube ->
                fun guard() = requireCurrent(expected, expectedGeneration)
                guard()

                suspend fun candidates(): List<Pair<String, String>> =
                    repository.deviceConnectAccountPlaylists(session, ACCOUNT_PLAYLIST_TITLES.toSet()).also { guard() }

                suspend fun read(id: String): DeviceConnectAccountPlaylist {
                    check(id.isEditablePlaylistId()) { "Invalid account playlist ID" }
                    val playlist = readPlaylist(requestTube, id)
                    guard()
                    return playlist
                }

                fun isMarker(playlist: DeviceConnectAccountPlaylist) = playlist.description.startsWith(ACCOUNT_KEY_DESCRIPTION_PREFIX)

                suspend fun readCandidates(ids: List<String>): Map<String, DeviceConnectAccountPlaylist> {
                    val playlists = linkedMapOf<String, DeviceConnectAccountPlaylist>()
                    for (id in ids.distinct().sorted()) playlists[id] = read(id)
                    return playlists
                }

                suspend fun writeKey(
                    id: String,
                    replace: Boolean,
                    key: String = DeviceCrypto.secureRandomBytes(ACCOUNT_KEY_SIZE).toBase64(),
                ): DeviceConnectAccountPlaylist {
                    var written = false
                    repository.runDeviceConnectAccountEdit {
                        guard()
                        // Recheck ownership/privacy and do not overwrite an initializer that finished meanwhile.
                        val current = read(id)
                        if (!replace && current.description.isNotEmpty()) {
                            decodeDescription(current.description)
                            return@runDeviceConnectAccountEdit
                        }
                        val response =
                            requestTube.setPlaylistDescription(
                                YouTubeClient.WEB_REMIX,
                                id,
                                "$ACCOUNT_KEY_DESCRIPTION_PREFIX$key",
                            )
                        guard()
                        check(response.status.isSuccess()) { "Account playlist update failed" }
                        val status = response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"] as? JsonPrimitive
                        check(status?.content == "STATUS_SUCCEEDED") { "Account playlist update failed" }
                        written = true
                    }
                    return read(id).also {
                        val actual = decodeDescription(it.description).toBase64()
                        check(!written || actual == key) { "Account playlist key verification failed" }
                        synchronized(stateLock) {
                            guard()
                            val pending = readStored()
                            if (pending?.fingerprint == identity.fingerprint && pending.playlistId == id && pending.initializing) {
                                // A verified write/adoption ends initialization even if a subsequent library scan fails.
                                settings.deviceConnectAccountKeyCache =
                                    Json.encodeToString(pending.copy(key = actual, initializing = false, rescan = true))
                                try {
                                    guard()
                                } catch (error: CancellationException) {
                                    settings.deviceConnectAccountKeyCache = ""
                                    throw error
                                }
                            }
                        }
                    }
                }

                val listed = if (rescan) candidates() else emptyList()
                val ids =
                    if (rescan) {
                        listed.map { it.first } + listOfNotNull(stored?.takeIf { it.initializing }?.playlistId)
                    } else {
                        listOf(checkNotNull(stored).playlistId)
                    }
                val found = readCandidates(ids)
                // Playlists matching a title but lacking the key prefix belong to the user and are ignored.
                // An empty description is ours only when this device created that playlist and did not finish.
                var markers =
                    found.filter { (candidateId, playlist) ->
                        isMarker(playlist) ||
                            (
                                playlist.description.isEmpty() && stored?.initializing == true &&
                                    candidateId == stored.playlistId
                            )
                    }
                // A key prefix with an invalid key fails closed; only an explicit reset may overwrite it.
                if (!rotate) markers.values.filter(::isMarker).forEach { decodeDescription(it.description) }
                val userNamedMetrolist =
                    listed.any { (listedId, title) -> title == ACCOUNT_PLAYLIST_TITLE && listedId !in markers }
                val displayTitle = if (userNamedMetrolist) ACCOUNT_PLAYLIST_FALLBACK_TITLE else ACCOUNT_PLAYLIST_TITLE
                var created = false
                var resumed = false
                if (markers.isEmpty()) {
                    // A cached locator that lost its key is re-resolved by the next full scan.
                    check(rescan) { "Account playlist key is missing" }
                    check(!rotate) { "No account key playlist exists to reset" }
                    var createdId: String? = null
                    repository.runDeviceConnectAccountEdit {
                        guard()
                        // InnerTubeX v0.13.2 explicitly sends privacyStatus=PRIVATE.
                        val response = requestTube.createPlaylist(YouTubeClient.WEB_REMIX, displayTitle)
                        guard()
                        check(response.status.isSuccess()) { "Account playlist creation failed" }
                        createdId = response.bodyLimited<CreatePlaylistResponse>(SMALL_RESPONSE_LIMIT).playlistId
                    }
                    val id = checkNotNull(createdId)
                    check(id.isEditablePlaylistId()) { "Invalid account playlist ID" }
                    created = true
                    // Persist provenance before any secret write; a cleared key alone never grants this permission.
                    synchronized(stateLock) {
                        guard()
                        settings.deviceConnectAccountKeyCache =
                            Json.encodeToString(StoredKey(identity.fingerprint, id, rescan = true, initializing = true))
                        try {
                            guard()
                        } catch (error: CancellationException) {
                            settings.deviceConnectAccountKeyCache = ""
                            throw error
                        }
                    }
                    markers = mapOf(id to read(id))
                }
                val selectedId = markers.keys.first()
                if (rotate) {
                    val replacement = writeKey(selectedId, replace = true)
                    val replacementKey = decodeDescription(replacement.description).toBase64()
                    for ((otherId, playlist) in markers) {
                        if (otherId == selectedId) continue
                        // Rotate valid duplicates as well, so deleting the canonical marker cannot revive the old key.
                        writeKey(otherId, replace = isMarker(playlist), key = replacementKey)
                    }
                    markers = readCandidates(markers.keys.toList())
                    check(markers.getValue(selectedId).description == replacement.description) {
                        "Account playlist key verification failed"
                    }
                } else {
                    val initialized = linkedMapOf<String, DeviceConnectAccountPlaylist>()
                    for ((candidateId, playlist) in markers) {
                        initialized[candidateId] =
                            if (playlist.description.isEmpty()) {
                                resumed = true
                                writeKey(candidateId, replace = false)
                            } else {
                                playlist
                            }
                    }
                    markers = initialized
                    if (created || resumed) {
                        // Re-list after initialization and on the next resolve; later races converge on periodic scans.
                        markers = readCandidates(candidates().map { it.first } + markers.keys).filterValues(::isMarker)
                    }
                }
                markers.values.forEach { decodeDescription(it.description) }
                val canonical = markers.entries.first()
                if (rescan && canonical.value.title == ACCOUNT_PLAYLIST_LEGACY_TITLE) {
                    // Older builds used a protocol identifier as the title. Renaming is cosmetic; failure is harmless.
                    try {
                        repository.runDeviceConnectAccountEdit {
                            guard()
                            requestTube.renamePlaylist(YouTubeClient.WEB_REMIX, canonical.key, displayTitle)
                            guard()
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    }
                }
                StoredKey(
                    identity.fingerprint,
                    canonical.key,
                    decodeDescription(canonical.value.description).toBase64(),
                    rescan = created || resumed,
                )
            }
        synchronized(stateLock) {
            requireCurrent(expected, expectedGeneration)
            settings.deviceConnectAccountKeyCache = Json.encodeToString(resolved)
            try {
                requireCurrent(expected, expectedGeneration)
            } catch (error: CancellationException) {
                settings.deviceConnectAccountKeyCache = ""
                throw error
            }
            validated = ValidatedKey(expected, resolved, TimeSource.Monotonic.markNow())
        }
        return decodeKey(resolved.key)
    }

    private suspend fun readPlaylist(
        requestTube: InnerTube,
        id: String,
    ): DeviceConnectAccountPlaylist {
        val response = requestTube.browse(YouTubeClient.WEB_REMIX, browseId = "VL$id", setLogin = true)
        check(response.status.isSuccess()) { "Account playlist read failed" }
        return parseDeviceConnectAccountPlaylist(response.bodyLimited<BrowseResponse>(FEED_RESPONSE_LIMIT), id)
    }

    private fun decodeDescription(description: String): ByteArray {
        check(description.startsWith(ACCOUNT_KEY_DESCRIPTION_PREFIX)) { "Account playlist key is missing" }
        return decodeKey(description.removePrefix(ACCOUNT_KEY_DESCRIPTION_PREFIX))
    }

    private fun decodeKey(key: String): ByteArray {
        val decoded = runCatching { key.fromBase64() }.getOrNull()
        check(decoded?.size == ACCOUNT_KEY_SIZE) { "Invalid account key length" }
        return checkNotNull(decoded)
    }
}
