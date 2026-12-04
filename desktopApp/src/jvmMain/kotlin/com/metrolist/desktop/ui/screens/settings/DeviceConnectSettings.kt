/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import com.metrolist.desktop.deviceconnect.DesktopDeviceConnect
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.DeviceConnectSettingsHost
import kotlinx.coroutines.launch

@Composable
internal fun rememberDeviceConnectSettingsHost(): DeviceConnectSettingsHost {
    val manager = DesktopDeviceConnect.manager
    val scope = rememberCoroutineScope()
    return DeviceConnectSettingsHost(
        state = manager.state,
        playbackState = manager.remote.state,
        onAccountLinkEnabledChange = { Settings.shared.deviceConnectAccountLinkEnabled = it },
        onResetAccountLink = manager::resetAccountLink,
        onRetry = { scope.launch { manager.restoreIfEnabled(Unit) } },
        onUpdateName = manager::updateDeviceName,
        onForget = { id -> scope.launch { manager.forget(id) } },
    )
}
