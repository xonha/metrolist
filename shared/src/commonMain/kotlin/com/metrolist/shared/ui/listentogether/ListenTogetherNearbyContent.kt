/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.listentogether

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.metrolist.shared.listentogether.ListenTogetherManager
import com.metrolist.shared.listentogether.ListenTogetherNearby
import com.metrolist.shared.listentogether.NearbyListenTogetherRoom
import com.metrolist.shared.listentogether.network.RoomState
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow

/** Lists rooms hosted on the LAN while the caller is in composition. */
@Composable
fun rememberNearbyListenTogetherRooms(nearby: ListenTogetherNearby?): List<NearbyListenTogetherRoom> {
    DisposableEffect(nearby) {
        val release = nearby?.browse()
        onDispose { release?.invoke() }
    }
    val noRooms = remember { MutableStateFlow(emptyList<NearbyListenTogetherRoom>()) }
    val rooms by (nearby?.rooms ?: noRooms).collectAsState()
    return rooms
}

data class ListenTogetherDeviceSection(
    val roomCode: String?,
    val nearbyRooms: List<NearbyListenTogetherRoom>,
    val onStart: () -> Unit,
    val onJoin: (String) -> Unit,
    val onOpen: () -> Unit,
)

/**
 * Listen Together entries for the device picker. [ensureManager] creates the room manager on platforms
 * that start it lazily; [onOpen] shows the Listen Together screen.
 */
@Composable
fun rememberListenTogetherDeviceSection(
    manager: ListenTogetherManager?,
    nearby: ListenTogetherNearby?,
    ensureManager: () -> ListenTogetherManager?,
    onOpen: () -> Unit,
): ListenTogetherDeviceSection? {
    val enabled = Settings.shared.listenTogetherEnabled
    val nearbyRooms = rememberNearbyListenTogetherRooms(nearby.takeIf { enabled })
    val noRoom = remember { MutableStateFlow<RoomState?>(null) }
    val notInRoom = remember { MutableStateFlow(false) }
    val room by (manager?.roomState ?: noRoom).collectAsState()
    val inRoom by (manager?.isInRoom ?: notInRoom).collectAsState()
    val currentEnsureManager by rememberUpdatedState(ensureManager)
    val currentOnOpen by rememberUpdatedState(onOpen)
    if (!enabled) return null
    return ListenTogetherDeviceSection(
        roomCode = room?.roomCode?.takeIf { inRoom },
        nearbyRooms = nearbyRooms,
        onStart = {
            currentEnsureManager()?.createRoom()
            currentOnOpen()
        },
        onJoin = { code ->
            currentEnsureManager()?.joinRoom(code)
            currentOnOpen()
        },
        onOpen = { currentOnOpen() },
    )
}
