package com.latools.privilege.adb

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import com.latools.privilege.privilege.ServerActivator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Activates the shell server over wireless debugging, with no computer in the
 * loop.
 *
 * Pairing itself is done by [AdbPairingService]: the user opens the system's
 * wireless-debugging screen, reads the six-digit code and types it into the
 * notification. Once the adb key is stored we look the connect port up over
 * mDNS and send the very same command ADB would have run, which starts the
 * vendored shell server as the ADB user.
 */
object WirelessAdbStarter {

    /** Where the pairing handshake stores its adb key. */
    private const val KEY_PREFS = "latools_adb_key"

    /** Key name used by both pairing and connecting - they must agree. */
    private const val KEY_NAME = "latools_privilege"

    private const val HOST = "127.0.0.1"
    private const val CONNECT_TIMEOUT_MS = 20_000L

    /** True once a pairing handshake has stored an adb key. */
    fun isPaired(context: Context): Boolean =
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE).all.isNotEmpty()

    /** Start the foreground pairing service; the user answers in its notification. */
    fun startPairing(context: Context) {
        runCatching { context.startForegroundService(AdbPairingService.startIntent(context)) }
    }

    fun forgetPairing(context: Context) {
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /**
     * Discover the wireless-debugging connect port and run the server start
     * command over it. Fails with a readable message when we are not paired or
     * the port never shows up.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun activate(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isPaired(context)) error("尚未与无线调试配对，请先完成配对")

            val port = awaitConnectPort(context)
                ?: error("没有发现无线调试的连接端口，请确认已开启无线调试")

            val key = AdbKey(PreferenceAdbKeyStore(prefs(context)), KEY_NAME)
            AdbClient(HOST, port, key).use { client ->
                client.connect()
                val output = StringBuilder()
                client.shellCommand(ServerActivator.buildOnDeviceCommand()) { bytes ->
                    output.append(String(bytes, Charsets.UTF_8))
                }
                output.toString()
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE)

    /** Wait for the `_adb-tls-connect` service to advertise its port. */
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun awaitConnectPort(context: Context): Int? = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
        val deferred = CompletableDeferred<Int>()
        val mdns = AdbMdns(
            context,
            AdbMdns.TLS_CONNECT,
            Observer { port -> if (!deferred.isCompleted) deferred.complete(port) },
        )
        try {
            mdns.start()
            deferred.await()
        } finally {
            runCatching { mdns.stop() }
        }
    }
}
