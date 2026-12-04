/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Device Connect controls and paired devices.
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import com.metrolist.android.LocalListenTogetherManager
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.listentogether.AndroidListenTogetherManager
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.android.ui.screens.settings.ListenTogetherBlockedUsersScreen
import com.metrolist.android.ui.screens.settings.ListenTogetherLogsScreen
import com.metrolist.android.ui.screens.settings.ListenTogetherScreen
import com.metrolist.android.ui.screens.settings.ListenTogetherServerScreen
import com.metrolist.android.ui.screens.settings.ListenTogetherSettingsScreen
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.ConnectedDevicesContent
import com.metrolist.shared.ui.settings.DeviceConnectSettingsHost
import kotlinx.coroutines.launch
import com.metrolist.shared.ui.components.rememberModalSheetState as rememberBottomSheetState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerDeviceConnectSheet(
    onDismissRequest: () -> Unit,
    initialRoomCode: String? = null,
    fallbackPlayerConnection: PlayerConnection? = null,
) {
    // The navigation bar opens this sheet outside the player connection provider.
    val playerConnection = LocalPlayerConnection.current ?: fallbackPlayerConnection
    val castState = playerConnection?.castState?.collectAsState()?.value ?: CastState()
    val castDevices =
        playerConnection
            ?.castDevices
            ?.collectAsState()
            ?.value
            .orEmpty()
    val castScanning = playerConnection?.castScanning?.collectAsState()?.value ?: false
    LifecycleStartEffect(playerConnection, Settings.shared.castEnabled) {
        if (Settings.shared.castEnabled) playerConnection?.startCastDiscovery()
        onStopOrDispose { playerConnection?.stopCastDiscovery() }
    }
    val context = LocalContext.current
    val manager = AndroidDeviceConnect.manager
    val state by manager.state.collectAsState()
    val playbackState by manager.remote.state.collectAsState()
    val listenTogetherEnabled = Settings.shared.listenTogetherEnabled
    val listenTogetherManager by AndroidListenTogetherManager.managerState.collectAsState()
    var page by rememberSaveable { mutableStateOf(DeviceSheetPage.DEVICES) }
    LaunchedEffect(playerConnection, listenTogetherEnabled) {
        if (listenTogetherEnabled && playerConnection != null) {
            AndroidListenTogetherManager.initialize(context, playerConnection)
        }
    }
    if (listenTogetherEnabled && listenTogetherManager != null && page == DeviceSheetPage.DEVICES) {
        LifecycleResumeEffect(Unit) {
            AndroidListenTogetherManager.setScreenVisible(true)
            onPauseOrDispose { AndroidListenTogetherManager.setScreenVisible(false) }
        }
    }
    val back = {
        when (page) {
            DeviceSheetPage.DEVICES -> onDismissRequest()
            DeviceSheetPage.SETTINGS -> page = DeviceSheetPage.DEVICES
            else -> page = DeviceSheetPage.SETTINGS
        }
    }
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState =
            rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
    ) {
        val devices: @Composable (Modifier) -> Unit = { modifier ->
            ConnectedDevicesContent(
                modifier = modifier,
                devices = castDevices,
                searching = castScanning,
                castState = castState,
                onDeviceClick = { playerConnection?.castTo(it) },
                onDisconnectCast = { playerConnection?.disconnectCast() },
                deviceState = state,
                syncState = playbackState,
                onTransferTo = manager.remote::transferTo,
                onClose = onDismissRequest,
                embedded = true,
            )
        }
        CompositionLocalProvider(LocalListenTogetherManager provides listenTogetherManager) {
            when (page) {
                DeviceSheetPage.DEVICES -> {
                    if (listenTogetherEnabled && listenTogetherManager != null) {
                        ListenTogetherScreen(
                            initialRoomCode = initialRoomCode,
                            onNavigateBack = onDismissRequest,
                            onNavigateToSettings = { page = DeviceSheetPage.SETTINGS },
                            devicesContent = devices,
                        )
                    } else {
                        devices(Modifier.padding(16.dp))
                    }
                }

                DeviceSheetPage.SETTINGS -> {
                    ListenTogetherSettingsScreen(
                        onNavigateBack = back,
                        onNavigateToServer = { page = DeviceSheetPage.SERVER },
                        onNavigateToBlockedUsers = { page = DeviceSheetPage.BLOCKED },
                        onNavigateToLogs = { page = DeviceSheetPage.LOGS },
                    )
                }

                DeviceSheetPage.SERVER -> {
                    ListenTogetherServerScreen(onNavigateBack = back)
                }

                DeviceSheetPage.BLOCKED -> {
                    ListenTogetherBlockedUsersScreen(onNavigateBack = back)
                }

                DeviceSheetPage.LOGS -> {
                    ListenTogetherLogsScreen(onNavigateBack = back)
                }
            }
        }
    }
}

private enum class DeviceSheetPage { DEVICES, SETTINGS, SERVER, BLOCKED, LOGS }

@Composable
fun rememberDeviceConnectSettingsHost(): DeviceConnectSettingsHost {
    val context = LocalContext.current
    val manager = AndroidDeviceConnect.manager
    val scope = rememberCoroutineScope()
    val requiredPermission = AndroidDeviceConnect.requiredLocalNetworkPermission()
    var permissionGranted by remember { mutableStateOf(AndroidDeviceConnect.canUseLocalNetwork(context)) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) scope.launch { manager.restoreIfEnabled(context.applicationContext) }
        }
    return DeviceConnectSettingsHost(
        state = manager.state,
        playbackState = manager.remote.state,
        permissionRequired = !permissionGranted && requiredPermission != null,
        onRequestPermission = { requiredPermission?.let(launcher::launch) },
        onAccountLinkEnabledChange = { enabled ->
            Settings.shared.deviceConnectAccountLinkEnabled = enabled
            if (enabled && !AndroidDeviceConnect.canUseLocalNetwork(context) && requiredPermission != null) {
                launcher.launch(requiredPermission)
            } else if (enabled) {
                scope.launch {
                    manager.restoreIfEnabled(context.applicationContext, AndroidDeviceConnect.canUseLocalNetwork(context))
                }
            }
        },
        onResetAccountLink = manager::resetAccountLink,
        onRetry = {
            scope.launch {
                manager.restoreIfEnabled(
                    context.applicationContext,
                    AndroidDeviceConnect.canUseLocalNetwork(context),
                )
            }
        },
        onUpdateName = manager::updateDeviceName,
        onForget = { id -> scope.launch { manager.forget(id) } },
    )
}
