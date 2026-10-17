package com.latools.privilege.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.latools.privilege.ui.blocked.BlockedEventPopupActivity
import rikka.shizuku.server.ServerConstants

/**
 * 接收服务端发来的「拦截了一次针对受保护应用的操作」事件，并拉起中央浮层。
 *
 * ## 为什么需要这一层
 *
 * 拦截发生在 `shizuku_server`（uid 2000 的 `app_process` 进程）里，那个进程
 * **没有任务栈、不能启动 Activity**。所以服务端只发广播，由这里在应用进程
 * 中完成弹窗。
 *
 * ## 安全约束（别改成 exported）
 *
 * 这个 Receiver **必须** `android:exported="false"`：
 *   · 导出的广播接收器意味着任何应用都能发这条广播；
 *   · 那任何应用都能伪造"已阻止威胁"的弹窗 —— 这本身就是一个钓鱼工具
 *     （诱导用户相信某个安全提示、或用来骚扰）。
 *
 * 服务端和模块同属一个 APK，显式广播（`setPackage`）足以送达，不需要导出。
 *
 * ## 后台启动 Activity 的限制
 *
 * Android 10+ 默认禁止后台启动 Activity。这里能成的原因有两个，缺一不可：
 *   1. 模块常驻一个**前台服务**（`PrivilegeKeepAliveService`），进程处于
 *      foreground-service 状态，属于允许启动 Activity 的例外情形；
 *   2. 浮层 Activity 是 translucent 的，从拦截到弹出链路很短。
 *
 * 万一仍被系统拦下（比如 OEM 加了更严的限制），**不影响拦截本身** ——
 * 命令已经被拒绝，只是没有视觉提示。所以这里失败只记日志，不上报、不重试。
 */
class BlockedEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ServerConstants.ACTION_BLOCKED) return

        val target = intent.getStringExtra(ServerConstants.EXTRA_BLOCKED_TARGET).orEmpty()
        val command = intent.getStringExtra(ServerConstants.EXTRA_BLOCKED_COMMAND).orEmpty()
        val caller = intent.getStringExtra(ServerConstants.EXTRA_BLOCKED_CALLER)
        val uid = intent.getIntExtra(ServerConstants.EXTRA_BLOCKED_UID, -1)

        Log.i(TAG, "blocked event received: target=$target caller=${caller ?: "uid=$uid"}")

        val popup = BlockedEventPopupActivity.createIntent(
            context = context,
            target = target,
            command = command,
            caller = caller,
            uid = uid,
        )

        val started = runCatching { context.startActivity(popup) }.isSuccess
        if (!started) {
            /*
             * 后台启动被系统拒绝。
             *
             * 这里**刻意不退回通知**：通知会常驻通知栏，而本事件属于高频偶发
             * （病毒会反复尝试），退化成通知会变成刷屏骚扰。拦截已经生效，
             * 少一次视觉提示是可以接受的代价，日志里留痕便于排查即可。
             */
            Log.w(TAG, "cannot show blocked popup (background activity start refused)")
        }
    }

    private companion object {
        const val TAG = "BlockedEventReceiver"
    }
}
