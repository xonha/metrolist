/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.metrolist.shared.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.device_connect_picker_title
import com.metrolist.shared.generated.resources.device_connect_playing_on
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.FloatingNavigationButton
import org.jetbrains.compose.resources.stringResource

/** Name of the device whose playback this device controls through Device Connect, or null while playback is local. */
val LocalDeviceConnectFollowedDevice = compositionLocalOf<String?> { null }

@Composable
fun DeviceConnectManager.followedDeviceName(): String? {
    val sync by remote.state.collectAsState()
    val devices by state.collectAsState()
    val targetId = sync.targetId?.takeIf { sync.sessionId != null && it != devices.localDeviceId } ?: return null
    return devices.peers
        .firstOrNull { it.id == targetId }
        ?.name
        ?.takeIf { it.isNotBlank() }
        ?: (devices.pairedDevices + devices.accountLinkedDevices).firstOrNull { it.deviceId == targetId }?.deviceName
}

/** True while this device shares a playback session with another device, as controller or as controlled target. */
@Composable
fun DeviceConnectManager.isInRemoteSession(): Boolean {
    val sync by remote.state.collectAsState()
    val devices by state.collectAsState()
    val localId = devices.localDeviceId
    if (sync.sessionId == null) return false
    return (sync.targetId != null && sync.targetId != localId) || sync.controllerIds.any { it != localId }
}

/** Device picker button beside the floating navigation bar; primary-colored while in a remote session. */
@Composable
fun DeviceConnectFloatingButton(
    connected: Boolean,
    followedDeviceName: String?,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
        label = "deviceConnectButtonContainer",
    )
    val contentColor by animateColorAsState(
        if (connected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        label = "deviceConnectButtonContent",
    )
    FloatingNavigationButton(
        onClick = onClick,
        icon = MetrolistIcons.Outlined.Devices,
        contentDescription =
            followedDeviceName?.let { stringResource(Res.string.device_connect_playing_on, it) }
                ?: stringResource(Res.string.device_connect_picker_title),
        containerColor = containerColor,
        contentColor = contentColor,
    )
}

/** Device icon and name, shown while another device plays the audio. */
@Composable
fun DeviceConnectPlayingOn(
    deviceName: String,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    style: TextStyle = LocalTextStyle.current,
    iconSize: Dp = 14.dp,
    showLabel: Boolean = false,
) {
    val description = stringResource(Res.string.device_connect_playing_on, deviceName)
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(MetrolistIcons.Outlined.Devices, contentDescription = null, tint = color, modifier = Modifier.size(iconSize))
        Text(
            text = if (showLabel) description else deviceName,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Tappable "Playing on" chip for the full player; opens the device picker. */
@Composable
fun DeviceConnectPlayingOnChip(
    deviceName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier,
    ) {
        DeviceConnectPlayingOn(
            deviceName = deviceName,
            showLabel = true,
            iconSize = 16.dp,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
