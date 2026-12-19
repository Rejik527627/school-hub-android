package ru.schoolhub.transport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WifiHotspotController(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
        ?: throw TransportException("Wi-Fi недоступен на устройстве")
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    suspend fun start(): HotspotCredentials {
        checkPermissions()
        reservation?.let { return credentials(it) }
        return suspendCancellableCoroutine { continuation ->
            try {
                wifiManager.startLocalOnlyHotspot(
                    object : WifiManager.LocalOnlyHotspotCallback() {
                        override fun onStarted(result: WifiManager.LocalOnlyHotspotReservation) {
                            reservation = result
                            if (continuation.isActive) {
                                try {
                                    continuation.resume(credentials(result))
                                } catch (error: Exception) {
                                    result.close()
                                    reservation = null
                                    continuation.resumeWithException(error)
                                }
                            } else {
                                result.close()
                            }
                        }

                        override fun onStopped() {
                            reservation = null
                        }

                        override fun onFailed(reason: Int) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    TransportException("Не удалось создать Wi-Fi-точку доступа (код $reason)")
                                )
                            }
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (error: SecurityException) {
                continuation.resumeWithException(
                    TransportException("Разрешите доступ к устройствам поблизости для Wi-Fi", error)
                )
            } catch (error: RuntimeException) {
                continuation.resumeWithException(
                    TransportException(error.message ?: "Не удалось запустить Wi-Fi-точку доступа", error)
                )
            }
            continuation.invokeOnCancellation { close() }
        }
    }

    override fun close() {
        reservation?.close()
        reservation = null
    }

    private fun credentials(
        reservation: WifiManager.LocalOnlyHotspotReservation
    ): HotspotCredentials {
        val config = reservation.wifiConfiguration
            ?: throw TransportException("Android не предоставил параметры Wi-Fi-точки доступа")
        val ssid = config.SSID?.trim('"')?.takeIf { it.isNotBlank() }
            ?: throw TransportException("Android не предоставил имя Wi-Fi-точки доступа")
        val password = config.preSharedKey?.trim('"').orEmpty()
        return HotspotCredentials(ssid, password)
    }

    private fun checkPermissions() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (ContextCompat.checkSelfPermission(appContext, permission) != PackageManager.PERMISSION_GRANTED) {
            throw TransportException("Разрешите доступ к устройствам поблизости для Wi-Fi")
        }
    }
}
