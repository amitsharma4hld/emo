package com.amit.emopal.data.vehicle

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.amit.emopal.domain.ports.ConnectedCarDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Bridges the classic (pre-BLE) Bluetooth profile-proxy callback API into a single suspend call.
 * A2DP specifically, not just any bonded device — a car's stereo is what's actually *connected*
 * for audio right now, where bonded-but-idle devices (a phone's whole pairing history) would
 * include every car this phone has ever been in, connected or not.
 */
@Singleton
class AndroidConnectedCarDetector @Inject constructor(
    @ApplicationContext private val context: Context
) : ConnectedCarDetector {

    override suspend fun currentCarAddress(): String? {
        if (!hasBluetoothConnectPermission()) return null
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null

        return suspendCancellableCoroutine { continuation ->
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val address = runCatching {
                        proxy.connectedDevices.firstOrNull {
                            it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
                        }?.address
                    }.getOrNull()
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                    if (continuation.isActive) continuation.resume(address)
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            val started = adapter.getProfileProxy(context, listener, BluetoothProfile.A2DP)
            if (!started && continuation.isActive) continuation.resume(null)
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }
}
