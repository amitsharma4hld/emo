package com.amit.emopal.data.account

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Calls [onAvailable] whenever a network comes up. Returns a function that unregisters. */
fun registerNetworkRegain(context: Context, onAvailable: () -> Unit): () -> Unit {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return {}
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onAvailable()
    }
    val unregister: () -> Unit = { runCatching { cm.unregisterNetworkCallback(callback) } }
    return try {
        cm.registerDefaultNetworkCallback(callback)
        unregister
    } catch (e: SecurityException) {
        { }
    }
}
