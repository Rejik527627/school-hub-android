package ru.schoolhub

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.schoolhub.room.RoomConnectionStatus
import ru.schoolhub.service.HubService
import ru.schoolhub.transport.TransportKind
import ru.schoolhub.ui.CreateRoomScreen
import ru.schoolhub.ui.HomeScreen
import ru.schoolhub.ui.HubViewModel
import ru.schoolhub.ui.JoinRoomScreen
import ru.schoolhub.ui.LiquidGlassRoot
import ru.schoolhub.ui.RoomScreen
import ru.schoolhub.ui.SchoolHubTheme

class MainActivity : ComponentActivity() {
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var discoverableLauncher: ActivityResultLauncher<Intent>
    private var pendingPermissionAction: (() -> Unit)? = null
    private var pendingDiscoverableAction: (() -> Unit)? = null
    private var activeViewModel: HubViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val action = pendingPermissionAction
            pendingPermissionAction = null
            if (action != null && result.values.all { it }) {
                action()
            } else if (action != null) {
                activeViewModel?.showError("Без необходимых разрешений нельзя использовать выбранный транспорт.")
            }
        }
        discoverableLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val action = pendingDiscoverableAction
            pendingDiscoverableAction = null
            if (result.resultCode == RESULT_OK || result.resultCode > 0) {
                action?.invoke()
            } else {
                activeViewModel?.showError("Разрешите обнаружение устройства, чтобы участники нашли комнату.")
            }
        }

        setContent {
            val viewModel: HubViewModel = viewModel()
            activeViewModel = viewModel
            val room by viewModel.rooms.roomState.collectAsState()
            val darkTheme by viewModel.darkTheme.collectAsState()
            val navController = rememberNavController()

            androidx.compose.runtime.LaunchedEffect(room.status) {
                when (room.status) {
                    RoomConnectionStatus.WAITING,
                    RoomConnectionStatus.CONNECTING,
                    RoomConnectionStatus.CONNECTED,
                    RoomConnectionStatus.RECONNECTING,
                    RoomConnectionStatus.RECONNECT_REQUIRED,
                    RoomConnectionStatus.CLOSED -> {
                        if (navController.currentDestination?.route != "room") {
                            navController.navigate("room") {
                                popUpTo("home") { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    RoomConnectionStatus.IDLE -> {
                        if (navController.currentDestination?.route == "room") {
                            navController.navigate("home") {
                                popUpTo("home") { inclusive = true }
                            }
                        }
                    }

                    RoomConnectionStatus.ERROR -> HubService.stop(this@MainActivity)
                    else -> Unit
                }
            }

            SchoolHubTheme(darkTheme = darkTheme) {
                LiquidGlassRoot {
                    NavHost(navController = navController, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                viewModel = viewModel,
                                onCreate = { navController.navigate("create") },
                                onJoin = { navController.navigate("join") }
                            )
                        }
                        composable("create") {
                            CreateRoomScreen(
                                viewModel = viewModel,
                                onCreate = { kind, hotspotSsid, hotspotPassword, useSystemHotspot ->
                                    requirePermissions(
                                        kind,
                                        host = true,
                                        needsNearbyWifi = kind == TransportKind.TCP && useSystemHotspot
                                    ) {
                                        if (kind == TransportKind.BLUETOOTH) {
                                            pendingDiscoverableAction = {
                                                HubService.startFromVisibleActivity(this@MainActivity)
                                                viewModel.createRoom(kind)
                                            }
                                            discoverableLauncher.launch(
                                                Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                                                    .putExtra(
                                                        BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                                                        DISCOVERABLE_SECONDS
                                                    )
                                            )
                                        } else {
                                            HubService.startFromVisibleActivity(this@MainActivity)
                                            viewModel.createRoom(
                                                kind,
                                                hotspotSsid,
                                                hotspotPassword,
                                                useSystemHotspot
                                            )
                                        }
                                    }
                                },
                                onOpenWifiSettings = {
                                    startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                                },
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable("join") {
                            JoinRoomScreen(
                                viewModel = viewModel,
                                onScan = { kind ->
                                    requirePermissions(kind, host = false) { viewModel.discover(kind) }
                                },
                                onConnectWifi = { ssid, password ->
                                    requirePermissions(TransportKind.TCP, host = false) {
                                        viewModel.connectWifi(ssid, password)
                                    }
                                },
                                onJoin = { host, pin ->
                                    requirePermissions(host.kind, host = false) {
                                        HubService.startFromVisibleActivity(this@MainActivity)
                                        viewModel.joinRoom(host, pin)
                                    }
                                },
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable("room") {
                            RoomScreen(
                                viewModel = viewModel,
                                onLeave = {
                                    viewModel.leave()
                                    HubService.stop(this@MainActivity)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun requirePermissions(
        kind: TransportKind,
        host: Boolean,
        needsNearbyWifi: Boolean = false,
        action: () -> Unit
    ) {
        val needed = buildList {
            if (kind == TransportKind.BLUETOOTH) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                    if (host) add(Manifest.permission.BLUETOOTH_ADVERTISE)
                    else add(Manifest.permission.BLUETOOTH_SCAN)
                } else if (!host) {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            } else {
                if (!host || needsNearbyWifi) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    } else {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                }
            }
        }.distinct()
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            action()
        } else {
            pendingPermissionAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    companion object {
        private const val DISCOVERABLE_SECONDS = 300
    }
}
