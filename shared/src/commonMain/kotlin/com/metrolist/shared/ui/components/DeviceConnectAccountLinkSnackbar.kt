/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.metrolist.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.device_connect_account_link_connected
import org.jetbrains.compose.resources.getString

@Composable
fun DeviceConnectAccountLinkSnackbar(
    manager: DeviceConnectManager,
    onMessage: suspend (String) -> Unit,
) {
    val currentOnMessage by rememberUpdatedState(onMessage)
    LaunchedEffect(manager) {
        manager.accountLinkNotifications.collect { deviceName ->
            currentOnMessage(getString(Res.string.device_connect_account_link_connected, deviceName))
        }
    }
}
