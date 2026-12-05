package com.amit.emopal.data.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Puts the phone in call-style audio for a Live conversation, the way a hands-free call does.
 *
 * - `MODE_IN_COMMUNICATION` is what gives the `VOICE_COMMUNICATION` mic its echo reference:
 *   the canceller subtracts what's playing on the communication path from what the mic hears.
 * - In a car, the Bluetooth hands-free (SCO) link carries both directions, so the car's own
 *   mic array and echo cancelling handle the cabin; that's the plan's "route over HFP".
 * - Otherwise the built-in speaker, never the earpiece (the default for communication audio,
 *   inaudible on a dashboard mount).
 *
 * [exit] restores whatever mode was there before. Only one session holds the route at a time.
 */
@Singleton
class CommunicationAudioRoute @Inject constructor(
    @ApplicationContext context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var previousMode: Int? = null
    private var usedLegacySco = false
    private var usedLegacySpeaker = false

    enum class Route(val label: String, val echoSafe: Boolean) {
        BLUETOOTH_HANDS_FREE("bt-hfp", echoSafe = true),
        SPEAKER("speaker", echoSafe = false),
        WIRED("wired", echoSafe = true),
        UNCHANGED("default", echoSafe = false)
    }

    /** True while a Live session holds communication mode: that mode is ours, not a call. */
    val isHeldByUs: Boolean get() = previousMode != null

    @Synchronized
    fun enter(): Route {
        if (previousMode == null) previousMode = audioManager.mode
        runCatching { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
            .onFailure { Log.w(TAG, "couldn't enter communication mode", it); return Route.UNCHANGED }
        val route = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) pickModern() else pickLegacy()
        Log.i(TAG, "communication route: ${route.label}")
        return route
    }

    @Synchronized
    fun exit() {
        val mode = previousMode ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                if (usedLegacySco) { audioManager.stopBluetoothSco(); audioManager.isBluetoothScoOn = false }
                if (usedLegacySpeaker) audioManager.isSpeakerphoneOn = false
            }
        }
        usedLegacySco = false
        usedLegacySpeaker = false
        runCatching { audioManager.mode = mode }
        previousMode = null
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun pickModern(): Route {
        val devices = audioManager.availableCommunicationDevices
        fun pick(vararg types: Int) = devices.firstOrNull { it.type in types }
        val bt = pick(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
        val wired = pick(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        val speaker = pick(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        return when {
            bt != null && audioManager.setCommunicationDevice(bt) -> Route.BLUETOOTH_HANDS_FREE
            wired != null && audioManager.setCommunicationDevice(wired) -> Route.WIRED
            speaker != null && audioManager.setCommunicationDevice(speaker) -> Route.SPEAKER
            else -> Route.UNCHANGED
        }
    }

    @Suppress("DEPRECATION")
    private fun pickLegacy(): Route {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        if (outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } && audioManager.isBluetoothScoAvailableOffCall) {
            audioManager.startBluetoothSco()
            audioManager.isBluetoothScoOn = true
            usedLegacySco = true
            return Route.BLUETOOTH_HANDS_FREE
        }
        if (outputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }) return Route.WIRED
        audioManager.isSpeakerphoneOn = true
        usedLegacySpeaker = true
        return Route.SPEAKER
    }

    private companion object {
        const val TAG = "CommAudioRoute"
    }
}
