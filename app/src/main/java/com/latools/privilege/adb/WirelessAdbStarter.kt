package com.latools.privilege.adb

import android.Manifest
import android.app.AppOpsManager
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import com.latools.privilege.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbClient
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.AdbKeyException
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.starter.Starter
import com.latools.privilege.ui.screen.install.ActivationLogStore
import rikka.shizuku.Shizuku
import java.net.ConnectException
import javax.net.ssl.SSLProtocolException

/**
 * Wireless-debugging pairing and activation, driven from the activation page.
 *
 * The pieces are Shizuku's, moved out of its UI:
 *
 * - pairing is [AdbPairingService] (Shizuku's own service, notification and
 *   handshake); the port it pairs against is found by [LocalAdbScanner] instead
 *   of mDNS;
 * - activation is Shizuku's `AdbDialogFragment.onDialogShow`
 *   ([forceWirelessDebugging], [awaitConnectPort]) followed by
 *   `StarterActivity.ViewModel.startAdb` ([startAdb]) and its wait for the
 *   binder ([awaitService]).
 *
 * The loopback scan is the only piece Shizuku does not have: it relies on mDNS,
 * which Android 16+ gates behind ACCESS_LOCAL_NETWORK. Both ports are on
 * 127.0.0.1, so they can be found by scanning, with no runtime permission.
 */
@RequiresApi(Build.VERSION_CODES.R)
object WirelessAdbStarter {

    private const val TAG = "WirelessAdbStarter"

    private const val HOST = LocalAdbScanner.HOST

    /** Shizuku's AdbDialogFragment never times out; a button press should. */
    private const val DISCOVERY_TIMEOUT_MS = 15_000L

    /** StarterActivity's "Waiting for service..." step. */
    private const val SERVICE_TIMEOUT_MS = 20_000L

    /** True once a pairing handshake has stored the adb key. */
    fun isPaired(context: Context): Boolean = runCatching {
        ShizukuSettings.initialize(context)
        PreferenceAdbKeyStore(ShizukuSettings.getPreferences()).get() != null
    }.getOrDefault(false)

    /**
     * Shizuku's `AdbPairingTutorialActivity.startPairingService()`, including its
     * fallback for a system that refuses to start a foreground service. The
     * service looks for the pairing port and asks for the code in a notification;
     * once the handshake succeeds it starts the service over the same connection,
     * so the user never has to press a second button.
     */
    fun startPairing(context: Context) {
        ShizukuSettings.initialize(context)
        ActivationLogStore.append("配对", "启动配对服务，等待系统配对码")

        // mDNS is how the pairing port is advertised; Android 16+ only allows
        // that with ACCESS_LOCAL_NETWORK, so ask for it before searching.
        LocalNetworkPermissionActivity.ensure(context)

        val intent = AdbPairingService.startIntent(context)
        try {
            context.startForegroundService(intent)
        } catch (e: Throwable) {
            Log.e(TAG, "startForegroundService", e)
            ActivationLogStore.append("配对", "启动配对服务失败：${e.message ?: e.javaClass.simpleName}")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && e is ForegroundServiceStartNotAllowedException
            ) {
                val mode = context.getSystemService(AppOpsManager::class.java)
                    .noteOpNoThrow(
                        "android:start_foreground",
                        Process.myUid(),
                        context.packageName,
                        null,
                        null
                    )
                if (mode == AppOpsManager.MODE_ERRORED) {
                    Log.w(TAG, "OP_START_FOREGROUND is denied")
                }
                context.startService(intent)
            }
        }
    }

    /**
     * Discover the connect port and run the start command over it, exactly as
     * Shizuku's StarterActivity does. Used when the adb key is already paired.
     */
    suspend fun activate(context: Context): Result<String> = withContext(Dispatchers.IO) {
        try {
            ActivationLogStore.append("激活", "检查配对状态：paired=${isPaired(context)}")
            if (!isPaired(context)) {
                error(context.getString(R.string.adb_pair_required))
            }

            // AdbDialogFragment.onDialogShow()
            forceWirelessDebugging(context)

            // The connect port is advertised over mDNS as well.
            LocalNetworkPermissionActivity.ensure(context)

            /*
             * 端口可能刚好被系统换掉（无线调试重开、adb 重建连接）。
             * 第一次失败时清缓存 + 重新发现一次，避免直接把用户丢进配对流程。
             */
            var output = ""
            var lastError: Throwable? = null
            var usedPort = 0
            for (attempt in 0 until 2) {
                ActivationLogStore.append("端口", "第 ${attempt + 1} 次发现连接端口…")
                val port = discoverConnectPort(context)
                    ?: error(context.getString(R.string.cannot_connect_port))
                ActivationLogStore.append("端口", "使用 127.0.0.1:$port")
                Log.i(TAG, "starting the service over $HOST:$port (attempt ${attempt + 1})")
                try {
                    output = startAdb(port)
                    usedPort = port
                    lastError = null
                    ActivationLogStore.append("启动", "service starter 已返回（${output.take(300)}）")
                    break
                } catch (t: Throwable) {
                    lastError = t
                    ActivationLogStore.append("错误", "端口 $port 启动失败：${t.message ?: t.javaClass.simpleName}")
                    Log.w(TAG, "startAdb failed on port $port, retry", t)
                    LocalAdbScanner.clearCache(context)
                }
            }
            if (lastError != null) throw lastError
            // StarterActivity reports success only when the binder is here.
            ActivationLogStore.append("等待", "等待 Shizuku binder…")
            awaitService()
            ActivationLogStore.append("等待", "服务端已就绪")

            /*
             * Shevery 通道铺路：此刻我们手里有一次 adb shell，
             * 把自己授到 WRITE_SECURE_SETTINGS（development 标志权限，shell 可授）。
             * 之后开机模块能以自己身份打开无线调试，配合已保存的 adb key 实现无人值守自启。
             */
            runCatching {
                startAdb(
                    usedPort,
                    "pm grant " + context.packageName + " android.permission.WRITE_SECURE_SETTINGS",
                )
                ActivationLogStore.append("授权", "已尝试授予 WRITE_SECURE_SETTINGS")
            }.onFailure {
                Log.w(TAG, "self-grant failed: " + it.message)
                ActivationLogStore.append("授权", "授予 WRITE_SECURE_SETTINGS 失败：${it.message.orEmpty()}")
            }

            Result.success(
                output.ifBlank { context.getString(R.string.notification_adb_pairing_succeed_text) }
            )
        } catch (t: Throwable) {
            Log.w(TAG, "activate failed", t)
            ActivationLogStore.append("失败", t.message ?: t.javaClass.simpleName)

            // Shizuku maps this to "go through the pairing step first" and leaves
            // the user to find the pair button. Do it here instead: start the
            // pairing search, which asks for the code and runs the activation
            // script by itself as soon as the handshake succeeds.
            //
            // 配对通知已经弹出，所以这不再是"失败"：界面若显示红色失败、同时旁边
            // 又冒出配对通知，用户会以为两边互相矛盾。返回成功文案更容易理解。
            ActivationLogStore.append("配对", "转入配对流程，请查看通知并输入配对码")
            startPairing(context)

            Result.success(context.getString(R.string.adb_pairing_searching))
        }
    }

    /**
     * `AdbDialogFragment.onDialogShow()`: with WRITE_SECURE_SETTINGS held,
     * Shizuku force-enables wireless debugging and stops adb from dropping the
     * connection (`adb_allowed_connection_time = 0`), so a paired key keeps
     * working without touching developer options again.
     */
    private fun forceWirelessDebugging(context: Context) {
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.d(TAG, "WRITE_SECURE_SETTINGS not granted, leaving the globals alone")
            return
        }

        val cr = context.contentResolver
        Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
        Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
        Log.i(TAG, "wireless debugging forced on, adb_allowed_connection_time = 0")
    }

    /** `StarterActivity.ViewModel.startAdb()` - the sequence Shizuku runs, verbatim. */
    private fun startAdb(port: Int, command: String = Starter.internalCommand): String {
        val key = try {
            AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizuku")
        } catch (e: Throwable) {
            throw AdbKeyException(e)
        }

        val output = StringBuilder()
        AdbClient(LocalAdbScanner.HOST, port, key).apply {
            try {
                connect()
                shellCommand(command) { bytes ->
                    output.append(String(bytes, Charsets.UTF_8))
                }
            } finally {
                close()
            }
        }
        return output.toString().also { text ->
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) ActivationLogStore.append("adb", trimmed.takeLast(2_000))
        }
    }

    /**
     * `StarterActivity` waits for Shizuku's binder after
     * `info: shizuku_starter exit with 0` and only then calls the start a
     * success.
     */
    private suspend fun awaitService() {
        if (Shizuku.pingBinder()) return

        val received = withTimeoutOrNull(SERVICE_TIMEOUT_MS) {
            val deferred = CompletableDeferred<Unit>()
            val listener = Shizuku.OnBinderReceivedListener {
                if (!deferred.isCompleted) deferred.complete(Unit)
            }
            Shizuku.addBinderReceivedListener(listener)
            try {
                deferred.await()
            } finally {
                Shizuku.removeBinderReceivedListener(listener)
            }
        }

        if (received == null && !Shizuku.pingBinder()) {
            error("service started but its binder never reached the app")
        }
    }

    /**
     * mDNS 与本地扫描**并行竞速**，谁先给出端口用谁。
     *
     * 原来先死等 mDNS 5 秒再扫描：
     *   · Android 16 未授权 ACCESS_LOCAL_NETWORK 时 mDNS 必然空转，
     *     每次激活固定白等 5 秒；
     *   · 授权时 mDNS 通常几十毫秒就有结果，扫描只是兜底。
     * 所以：未授权 → 直接扫描；已授权 → 两边同时跑，取先到的。
     */
    private suspend fun discoverConnectPort(context: Context): Int? = coroutineScope {
        val scanner = async { LocalAdbScanner.findConnectPort(context, DISCOVERY_TIMEOUT_MS) }
        val mdns = if (LocalNetworkPermissionActivity.isGranted(context)) {
            ActivationLogStore.append("发现", "mDNS 与本地回环扫描并行")
            async { awaitConnectPort(context) }
        } else {
            ActivationLogStore.append("发现", "未授权本地网络，跳过 mDNS，直接扫描回环端口")
            Log.i(TAG, "ACCESS_LOCAL_NETWORK not granted, skipping mDNS")
            null
        }
        val port = try {
            if (mdns == null) {
                scanner.await()
            } else {
                /*
                 * 竞速只接受**非空结果**。
                 *
                 * 之前 `select { mdns.onAwait { it }; scanner.onAwait { it } }` 在 mDNS
                 * 先超时返回 null 时会立刻返回 null 并取消扫描 —— 明明本地扫描可能
                 * 已经找到端口，激活却直接失败去走配对流程。
                 * 现在：先取第一个非空结果；若先到的是 null，就继续等另一个。
                 */
                val first = select<Int?> {
                    mdns.onAwait { it }
                    scanner.onAwait { it }
                }
                if (first != null) {
                    first
                } else if (mdns.isCompleted) {
                    scanner.await()
                } else {
                    mdns.await()
                }
            }
        } finally {
            mdns?.cancel()
            scanner.cancel()
        }
        ActivationLogStore.append("发现", if (port != null) "找到连接端口：$port" else "没有找到连接端口")
        port
    }

    /** `AdbDialogFragment`: wait for the `_adb-tls-connect` service over mDNS. */
    private suspend fun awaitConnectPort(context: Context): Int? = withTimeoutOrNull(5_000L) {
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

    /** The failures Shizuku's UI knows about, with Shizuku's own strings. */
    private fun readable(context: Context, t: Throwable): Throwable = when (t) {
        is AdbKeyException -> IllegalStateException(
            context.getString(R.string.adb_error_key_store), t
        )
        is ConnectException -> IllegalStateException(
            context.getString(R.string.cannot_connect_port), t
        )
        is SSLProtocolException -> IllegalStateException(
            context.getString(R.string.adb_pair_required), t
        )
        is AdbInvalidPairingCodeException -> IllegalStateException(
            context.getString(R.string.paring_code_is_wrong), t
        )
        else -> t
    }
}
