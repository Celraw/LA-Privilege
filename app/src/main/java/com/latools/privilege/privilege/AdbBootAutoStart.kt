package com.latools.privilege.privilege

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.latools.privilege.R
import com.latools.privilege.adb.WirelessAdbStarter
import com.latools.privilege.receiver.PrivilegeDeviceAdminReceiver
import com.latools.privilege.ui.MainActivity
import kotlinx.coroutines.runBlocking

/**
 * ADB 开机自启。
 *
 * ## 一个开关，三条通道
 *
 * 用户只看到「开机自启」这一项，内部按优先级自动选通道：
 *
 * | 优先级 | 通道 | 打开无线调试的方式 |
 * | --- | --- | --- |
 * | 1 | **ROOT** | `su -c settings put global adb_wifi_enabled 1` |
 * | 2 | **Dhizuku / 设备所有者** | `DevicePolicyManager.setGlobalSetting()` |
 * | 3 | **Shevery 模式**（自授 WRITE_SECURE_SETTINGS） | `Settings.Global.putInt()` |
 *
 * 三条都拿不到时开关会显示「不可用」——必须先把特权通道打通一次。
 *
 * ## Shevery 模式的关键
 *
 * 第一次激活成功时，[WirelessAdbStarter] 会用刚拿到的 adb shell 执行
 * `pm grant <自己> android.permission.WRITE_SECURE_SETTINGS`。
 * `WRITE_SECURE_SETTINGS` 带 `development` 标志，shell 可以授给普通应用，
 * 不需要系统签名。之后再开机时模块**以自己身份**就能写 global settings，
 * 而之前配对留下的 adb key 仍然有效，因此无需用户再点任何东西。
 *
 * ## 失败必须可见
 *
 * 自启失败（通道全部不可用、端口扫不到、服务端没起来）会发通知，
 * 点击直接打开模块主页。不允许静默无限重试 —— 那正是恶意软件的行为。
 */
object AdbBootAutoStart {

    private const val TAG = "AdbBootAutoStart"
    private const val PREFS = "adb_boot_autostart"
    private const val KEY_ENABLED = "enabled"
    private const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"

    private const val CHANNEL_ID = "adb_boot_autostart"
    private const val NOTIFICATION_ID = 0x5A71

    enum class Channel(val label: String) {
        ROOT("ROOT"),
        DHIZUKU("Dhizuku（设备所有者）"),
        SHEVERY("Shizuku + 自授权限（Shevery 模式）"),
        NONE("不可用（需先完成一次激活）"),
    }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /** 当前会走哪条通道（只用于界面展示）。 */
    fun channel(context: Context): Channel {
        if (hasRoot()) return Channel.ROOT
        if (isDeviceOwner(context)) return Channel.DHIZUKU
        if (hasWriteSecureSettings(context)) return Channel.SHEVERY
        return Channel.NONE
    }

    /**
     * 打开开关：记录状态，并尽力为 Shevery 通道铺路
     * （用当前已有特权把自己授到 WRITE_SECURE_SETTINGS）。
     *
     * 立刻试跑一次：成功说明通道可用；失败不回滚开关，只记日志 ——
     * 用户可能现在没有网/Shizuku 没连，下次开机仍会重试。
     */
    fun enable(context: Context) {
        prefs(context).edit().putBoolean(KEY_ENABLED, true).apply()
        runCatching {
            PrivilegeManager.exec(
                "pm grant ${context.packageName} $WRITE_SECURE_SETTINGS",
            )
        }.onFailure { Log.w(TAG, "self-grant WRITE_SECURE_SETTINGS failed: ${it.message}") }
    }

    fun disable(context: Context) {
        prefs(context).edit().putBoolean(KEY_ENABLED, false).apply()
    }

    /**
     * 执行一次开机自启（阻塞调用，调用方应在后台线程）。
     *
     * @return true 表示无线调试已打开且服务端重新拉起成功
     */
    fun run(context: Context): Boolean {
        if (!isEnabled(context)) return false

        val opened = openWirelessDebugging(context)
        if (!opened) {
            Log.w(TAG, "no channel can enable wireless debugging (channel=${channel(context).label})")
            notifyFailure(context, "没有可用的提权通道，开机自启未执行")
            return false
        }

        val result = runCatching {
            runBlocking { WirelessAdbStarter.activate(context) }
        }.getOrElse { Result.failure(it) }

        if (result.isFailure) {
            Log.w(TAG, "activate failed after boot: ${result.exceptionOrNull()?.message}")
            notifyFailure(
                context,
                result.exceptionOrNull()?.message ?: "ADB 服务端未能重新拉起",
            )
            return false
        }

        Log.i(TAG, "ADB auto-start after boot succeeded")
        return true
    }

    // ------------------------------------------------------------ 三条通道

    private fun openWirelessDebugging(context: Context): Boolean =
        openViaRoot() ||
            openViaDeviceOwner(context) ||
            openViaDhizuku(context) ||
            openViaSelfPermission(context)

    private fun openViaRoot(): Boolean = runCatching {
        val process = ProcessBuilder(
            "su",
            "-c",
            "settings put global adb_wifi_enabled 1; settings put global adb_enabled 1",
        ).redirectErrorStream(true).start()
        val finished = process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) {
            process.destroy()
            return@runCatching false
        }
        val ok = process.exitValue() == 0
        if (ok) Log.i(TAG, "wireless debugging enabled via ROOT")
        ok
    }.getOrDefault(false)

    private fun openViaDeviceOwner(context: Context): Boolean = runCatching {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return@runCatching false
        if (!dpm.isDeviceOwnerApp(context.packageName)) return@runCatching false
        val admin = ComponentName(context, PrivilegeDeviceAdminReceiver::class.java)
        dpm.setGlobalSetting(admin, Settings.Global.ADB_ENABLED, "1")
        dpm.setGlobalSetting(admin, "adb_wifi_enabled", "1")
        dpm.setGlobalSetting(admin, "adb_allowed_connection_time", "0")
        Log.i(TAG, "wireless debugging enabled via DEVICE OWNER")
        true
    }.getOrDefault(false)

    /**
     * 通过 Dhizuku 设备所有者身份打开无线调试。
     *
     * Dhizuku 后端下本模块**不是**设备所有者（DO 是 Dhizuku 自己），
     * 所以 `isDeviceOwnerApp` 永远为 false；而 `WRITE_SECURE_SETTINGS` 在
     * 纯 Dhizuku 设备上通常也没有被授予 → 之前开机自启会静默失败。
     *
     * Dhizuku 的 newProcess 以所有者身份 fork（Dhizuku 自身持有
     * WRITE_SECURE_SETTINGS），因此这里直接走它执行 settings 命令最省事。
     */
    private fun openViaDhizuku(context: Context): Boolean = runCatching {
        val backend = com.latools.privilege.privilege.DhizukuBackend(context)
        if (!backend.granted) {
            Log.d(TAG, "Dhizuku not granted, skip")
            return@runCatching false
        }
        val outcome = backend.exec(
            "settings put global adb_wifi_enabled 1; " +
                "settings put global adb_enabled 1; " +
                "settings put global adb_allowed_connection_time 0"
        )
        val ok = outcome.isSuccess
        if (ok) Log.i(TAG, "wireless debugging enabled via DHIZUKU") else Log.w(TAG, "Dhizuku settings failed: ${outcome.stderr.joinToString(" ")}")
        ok
    }.getOrDefault(false)

    private fun openViaSelfPermission(context: Context): Boolean = runCatching {

        if (!hasWriteSecureSettings(context)) return@runCatching false
        Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
        Settings.Global.putLong(context.contentResolver, "adb_allowed_connection_time", 0L)
        Log.i(TAG, "wireless debugging enabled via SELF WRITE_SECURE_SETTINGS (Shevery mode)")
        true
    }.getOrDefault(false)

    // ------------------------------------------------------------ 探测

    private fun hasRoot(): Boolean = runCatching {
        val process = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
        if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroy()
            return@runCatching false
        }
        process.exitValue() == 0
    }.getOrDefault(false)

    private fun isDeviceOwner(context: Context): Boolean = runCatching {
        context.getSystemService(DevicePolicyManager::class.java)
            ?.isDeviceOwnerApp(context.packageName) == true
    }.getOrDefault(false)

    private fun hasWriteSecureSettings(context: Context): Boolean = runCatching {
        context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    // ------------------------------------------------------------ 通知

    private fun notifyFailure(context: Context, message: String) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.adb_boot_channel),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val intent = PendingIntent.getActivity(
                context,
                0,
                android.content.Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = android.app.Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(context.getString(R.string.adb_boot_failed_title))
                .setContentText(message)
                .setContentIntent(intent)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        }.onFailure { Log.w(TAG, "notify failed: ${it.message}") }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
