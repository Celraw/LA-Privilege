package com.latools.privilege.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.latools.privilege.privilege.KeepAliveGuardService
import com.latools.privilege.privilege.PrivilegeKeepAliveService
import com.latools.privilege.privilege.ResurrectionScheduler

/**
 * 开机 / 更新后自启（抄游龙护盾的 G 层）。
 *
 * ## 为什么 `directBootAware`
 *
 * 设备重启到"用户还没解锁"这一段（Direct Boot）里，普通应用收不到广播，
 * 进程也不会起来。而锁机类恶意软件**正是在锁屏阶段最活跃** ——
 * 若等到解锁后才启动，防护窗口就白丢了。声明 directBootAware 后，
 * LOCKED_BOOT_COMPLETED 会在用户未解锁时就送达。
 *
 * ⚠️ Direct Boot 阶段只能访问 `createDeviceProtectedStorageContext()` 里的数据，
 * 所以这里**只负责拉起服务**，不做任何读偏好设置的判断 —— 那些判断留给服务自己
 * 在用户解锁后做。这也是为什么本接收器里没有 [com.latools.privilege.privilege.PrivilegeManager] 调用。
 *
 * ## 收哪些广播
 *
 * · `BOOT_COMPLETED` / `LOCKED_BOOT_COMPLETED` —— 开机的两个阶段；
 * · `MY_PACKAGE_REPLACED` —— 覆盖安装后（本模块升级不该丢掉看护）；
 * · `QUICKBOOT_POWERON` / `HTC.QUICKBOOT_POWERON` —— 部分 ROM 的"快速开机"不走标准广播。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            -> Unit
            else -> return
        }

        Log.i(TAG, "boot/update received: ${intent.action}")

        // 先起哨兵（前台服务），再起中枢保活；两者互为看护，谁先起来都能把对方拉起。
        KeepAliveGuardService.start(context)
        PrivilegeKeepAliveService.start(context)
        ResurrectionScheduler.arm(context)

        // ADB 开机自启：开关打开时，等系统拉起 adbd 后自动恢复无线调试 + 服务端
        if (com.latools.privilege.privilege.AdbBootAutoStart.isEnabled(context)) {
            com.latools.privilege.privilege.AdbBootService.start(context)
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}
