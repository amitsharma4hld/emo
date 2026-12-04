package com.amit.emopal.data.device

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import com.amit.emopal.domain.ports.PhoneDialer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ACTION_CALL when CALL_PHONE is granted — a driver can't reach over to tap "call" — and
 * ACTION_DIAL otherwise, which needs no permission and leaves the tap to them. Either way the
 * phone's own dialer places it, so it routes through the car's Bluetooth like any other call.
 */
@Singleton
class AndroidPhoneDialer @Inject constructor(
    @ApplicationContext private val context: Context
) : PhoneDialer {

    override fun canCallDirectly(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

    override fun call(number: String): Boolean {
        val action = if (canCallDirectly()) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.fromParts("tel", number, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }
            .onFailure { Log.w(TAG, "$action failed", it) }
            .getOrDefault(false)
    }

    private companion object {
        const val TAG = "PhoneDialer"
    }
}
