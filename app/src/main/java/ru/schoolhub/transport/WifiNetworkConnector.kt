package ru.schoolhub.transport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WifiNetworkConnector(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)
        ?: throw TransportException("Менеджер Wi-Fi-соединений недоступен")
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
        ?: throw TransportException("Wi-Fi недоступен")
    @Volatile
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var boundNetwork: Network? = null

    suspend fun connect(ssid: String, password: String): Boolean {
        require(ssid.isNotBlank()) { "Введите имя Wi-Fi-точки доступа" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val connectedSsid = wifiManager.connectionInfo?.ssid?.trim('"')
            if (connectedSsid == ssid) return true
            appContext.startActivity(
                Settings.ACTION_WIFI_SETTINGS.let { action ->
                    android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            return false
        }
        checkPermissions()
        close()

        return suspendCancellableCoroutine { continuation ->
            val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            if (password.isNotBlank()) specifierBuilder.setWpa2Passphrase(password)
            val request = NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                .setNetworkSpecifier(specifierBuilder.build())
                .build()
            val networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!continuation.isActive) {
                        cleanup(this)
                        return
                    }
                    if (!connectivityManager.bindProcessToNetwork(network)) {
                        cleanup(this)
                        continuation.resumeWithException(
                            TransportException("Не удалось переключить соединение на локальную сеть")
                        )
                        return
                    }
                    boundNetwork = network
                    callback = this
                    continuation.resume(true)
                }

                override fun onLost(network: Network) {
                    if (boundNetwork == network) {
                        boundNetwork = null
                        connectivityManager.bindProcessToNetwork(null)
                    }
                    cleanup(this)
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            TransportException("Соединение с точкой доступа $ssid потеряно")
                        )
                    }
                }

                override fun onUnavailable() {
                    cleanup(this)
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            TransportException("Не удалось подключиться к точке доступа $ssid")
                        )
                    }
                }
            }
            callback = networkCallback
            try {
                connectivityManager.requestNetwork(request, networkCallback)
            } catch (error: SecurityException) {
                callback = null
                continuation.resumeWithException(
                    TransportException("Нет разрешения на подключение к Wi-Fi", error)
                )
            } catch (error: RuntimeException) {
                callback = null
                continuation.resumeWithException(
                    TransportException(error.message ?: "Не удалось запросить Wi-Fi-соединение", error)
                )
            }
            continuation.invokeOnCancellation { close() }
        }
    }

    override fun close() {
        if (boundNetwork != null) {
            connectivityManager.bindProcessToNetwork(null)
            boundNetwork = null
        }
        callback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (_: IllegalArgumentException) {
                // The system can revoke a network callback before cleanup.
            }
        }
        callback = null
    }

    private fun cleanup(networkCallback: ConnectivityManager.NetworkCallback) {
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: IllegalArgumentException) {
            // The system can revoke a network callback before cleanup.
        }
        if (callback === networkCallback) callback = null
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.NEARBY_WIFI_DEVICES) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw TransportException("Разрешите доступ к устройствам поблизости для Wi-Fi")
        }
    }
}
