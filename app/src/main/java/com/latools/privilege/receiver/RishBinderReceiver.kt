package com.latools.privilege.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * rish 的**回信端**：终端里跑 `rish` 时，客户端进程（Termux / MT 终端，普通 uid）
 * 会广播 `rikka.shizuku.intent.action.REQUEST_BINDER` 并附上一个回信 binder；
 * 这里把「服务端 binder + 本 APK 路径」递回去，客户端据此加载
 * [moe.shizuku.manager.shell.Shell] 并把终端接上。
 *
 * ## 为什么是广播 + 导出，而不是 signature 权限
 *
 * 上游 Shizuku 的 rish 就是给**普通应用终端**（Termux）用的：终端与本应用签名不同，
 * 若给接收器加 `signature` 级权限，广播在发送侧就会被系统拒掉（连拒绝原因都只在
 * 终端里显示"没反应"），用户完全无从排查。所以这里必须 `exported="true"` 且不挂权限。
 *
 * ## 那这样是不是谁都能来要 binder？—— 是，但这不构成提权
 *
 * 递出去的是**服务端 binder**，而服务端对每一次调用都会做自己的校验
 * （已附着客户端 + 用户批准过的授权记录 + 签名白名单）。也就是说：
 * 拿到 binder ≠ 拿到 shell；未获授权的应用照样在第一次调用时被拒。
 * 这与 Shizuku 本身的设计一致（它的 binder 也会推给所有声明了 API_V23 的应用）。
 *
 * ## 为什么用 ONE_WAY transact 回信
 *
 * 客户端在 `ShizukuShellLoader.onTransact(1)` 里读 binder 和 APK 路径；
 * 回信是单向的，这里不需要等它返回 —— 等的话会把广播线程卡在终端进程上。
 */
class RishBinderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REQUEST_BINDER) return

        val reply = intent.getBundleExtra("data")?.getBinder("binder")
        if (reply == null) {
            Log.w(TAG, "rish request without reply binder")
            return
        }

        val serverBinder = runCatching { Shizuku.getBinder() }.getOrNull()
        if (serverBinder == null) {
            // 服务端没在跑：如实记日志。客户端那边会拿到 null binder 并自行退出，
            // 这里不能伪造一个假的 binder —— 那会让终端挂在半死不活的状态。
            Log.w(TAG, "rish requested but the server binder is not available")
        }

        val data = Parcel.obtain()
        try {
            data.writeStrongBinder(serverBinder)
            data.writeString(context.applicationInfo.sourceDir)
            reply.transact(TRANSACTION_ON_BINDER_RECEIVED, data, null, IBinder.FLAG_ONEWAY)
            Log.i(TAG, "rish binder handed over (server=${serverBinder != null})")
        } catch (t: Throwable) {
            Log.w(TAG, "cannot hand over rish binder", t)
        } finally {
            data.recycle()
        }
    }

    private companion object {
        const val TAG = "RishBinderReceiver"

        /** 与上游 `rikka.shizuku.shell.ShizukuShellLoader` 的 action / 事务号严格一致。 */
        const val ACTION_REQUEST_BINDER = "rikka.shizuku.intent.action.REQUEST_BINDER"
        const val TRANSACTION_ON_BINDER_RECEIVED = 1
    }
}
