/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Advertises a hosted Listen Together room on the LAN and lists rooms that nearby devices host.
 * Joining still goes through the room server; mDNS only carries the room code and host name.
 */

package com.metrolist.shared.listentogether

import com.metrolist.shared.deviceconnect.DeviceConnectDeviceType
import com.metrolist.shared.deviceconnect.DeviceDiscoveryController
import com.metrolist.shared.deviceconnect.LISTEN_TOGETHER_ROOM_CODE_TXT_KEY
import com.metrolist.shared.utils.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

data class NearbyListenTogetherRoom(
    val roomCode: String,
    val hostName: String,
)

private const val TAG = "ListenTogetherNearby"
private const val LISTEN_TOGETHER_SERVICE_TYPE = "_metrolist-jam._tcp."

// DNS-SD records need a port; guests never connect to it because rooms run on the room server.
private const val LISTEN_TOGETHER_ADVERTISED_PORT = 9

class ListenTogetherNearby(
    private val discoveryContext: Any,
    private val canUseLocalNetwork: () -> Boolean = { true },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val advertiserId = List(12) { ADVERTISER_ID_CHARS[Random.nextInt(ADVERTISER_ID_CHARS.length)] }.joinToString("")
    private val browsers = MutableStateFlow(0)
    private val hostedRoom = MutableStateFlow<NearbyListenTogetherRoom?>(null)
    private val _rooms = MutableStateFlow<List<NearbyListenTogetherRoom>>(emptyList())
    val rooms: StateFlow<List<NearbyListenTogetherRoom>> = _rooms.asStateFlow()
    private var hostedRoomJob: Job? = null

    init {
        scope.launch {
            var session: Job? = null
            combine(browsers.map { it > 0 }, hostedRoom) { browsing, room -> browsing to room }
                .distinctUntilChanged()
                .collect { (browsing, room) ->
                    // Each session closes its sockets before the next one registers the same service name.
                    session?.let {
                        it.cancel()
                        it.join()
                    }
                    session = scope.launch { runSession(browsing, room) }
                }
        }
    }

    /** Lists nearby rooms until the returned callback runs. */
    fun browse(): () -> Unit {
        browsers.update { it + 1 }
        var released = false
        return {
            if (!released) {
                released = true
                browsers.update { it - 1 }
            }
        }
    }

    /** Advertises the room [manager] hosts for as long as it hosts one. */
    fun advertise(manager: ListenTogetherManager) {
        hostedRoomJob?.cancel()
        hostedRoomJob =
            scope.launch {
                combine(manager.isInRoom, manager.role, manager.roomState, manager.username) { inRoom, role, room, username ->
                    room?.roomCode?.takeIf { inRoom && role == ListenTogetherRoomRole.HOST && isListenTogetherRoomCode(it) }?.let {
                        NearbyListenTogetherRoom(it, username.ifBlank { defaultListenTogetherUsername() })
                    }
                }.distinctUntilChanged()
                    .collect { hostedRoom.value = it }
            }
    }

    private suspend fun runSession(
        browsing: Boolean,
        room: NearbyListenTogetherRoom?,
    ) {
        _rooms.value = emptyList()
        if ((!browsing && room == null) || !canUseLocalNetwork()) return
        val found = MutableStateFlow<Map<String, NearbyListenTogetherRoom>>(emptyMap())
        val controller =
            DeviceDiscoveryController(
                context = discoveryContext,
                onError = { message, throwable -> Logger.w(TAG, message, throwable) },
                serviceType = LISTEN_TOGETHER_SERVICE_TYPE,
            )
        try {
            if (room != null) {
                controller.registerService(
                    deviceId = advertiserId,
                    deviceName = room.hostName,
                    port = LISTEN_TOGETHER_ADVERTISED_PORT,
                    deviceType = DeviceConnectDeviceType.UNKNOWN,
                    extraTxt = mapOf(LISTEN_TOGETHER_ROOM_CODE_TXT_KEY to room.roomCode),
                )
            }
            // Desktop opens its mDNS sockets when discovery starts, so a host also browses.
            controller.startDiscovery(
                onFound = { device ->
                    val code = device.roomCode.uppercase().takeIf(::isListenTogetherRoomCode)
                    found.update { rooms ->
                        if (code == null || device.deviceId == advertiserId) {
                            rooms - device.deviceId
                        } else {
                            rooms + (device.deviceId to NearbyListenTogetherRoom(code, device.deviceName))
                        }
                    }
                },
                onLost = { device -> found.update { it - device.deviceId } },
            )
            found.collect { rooms ->
                _rooms.value =
                    rooms.values
                        .filter { it.roomCode != room?.roomCode }
                        .distinctBy { it.roomCode }
                        .sortedBy { it.hostName.lowercase() }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Logger.w(TAG, "Nearby Listen Together discovery failed: ${error.message}", error)
        } finally {
            withContext(NonCancellable) {
                runCatching { controller.close() }
                    .onFailure { Logger.w(TAG, "Nearby Listen Together discovery did not close: ${it.message}", it) }
                _rooms.value = emptyList()
            }
        }
    }

    private companion object {
        const val ADVERTISER_ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
