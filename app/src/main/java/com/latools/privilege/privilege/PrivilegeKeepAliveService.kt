package com.latools.privilege.privilege

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.latools.privilege.R
import com.latools.privilege.ui.MainActivity
import kotlin.concurrent.thread

/**
 * 中枢保活（主进程）—— 与 [KeepAliveGuardService]（`:guard` 进程）**互相看护**。
 *
 * ## 三件事分工清楚
 *
 * ```
 * 本服务（主进程，前台服务）   保持中枢进程不被系统回收；与哨兵互拉
 * KeepAliveGuardService       另一个进程；对本进程做同样的互拉
 * KeepAliveManager            uid 2000 的 shell 看护；唯一能扛住真 force-stop 的一层
 * ```
 *
 * 为什么每一层都要：厂商冻结/系统回收 → 前台服务 + 互拉；`kill -9`/清后台 → 互拉；
 * 真正的 `am force-stop` → 只有 shell 看护；重启后 → BootReceiver + JobScheduler。
 * 任何单独一层都能被某种手法打穿，叠加之后空窗期才被压到 1~2 秒。
 *
 * ## 为什么这里才去碰 Shizuku
 *
 * shell 看护要用后端的 binder，而 **binder 只推给主进程**（Shizuku 的 provider 进程）。
 * 所以看护的下发放在本进程，`:guard` 进程只做"纯应用内"的互拉 —— 它没有 binder，
 * 也不该为了拿 binder 去开多进程支持（那会引入新的攻击面）。
 */
class PrivilegeKeepAliveService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var guardBound = false
    private var watchdogStarted = false

    private val binder = Binder()

    private val guardConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            guardBound = true
            Log.i(TAG, "guard process connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            guardBound = false
            Log.w(TAG, "guard process disconnected; pulling it back")
            KeepAliveGuardService.start(this@PrivilegeKeepAliveService)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }
        bindGuard()
        startWatchdog()
        // 系统级兜底（闹钟 + 持久化任务）也在这里武装，重启后由 BootReceiver 再武装一次。
        ResurrectionScheduler.arm(this)
        handler.postDelayed(tick, TICK_MILLIS)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        runCatching { unbindService(guardConnection) }
        /*
         * 这里**不**收掉 shell 看护。
         *
         * START_STICKY 的服务被系统回收时也会走 onDestroy，而那一刻恰恰是最需要
         * 看护继续跑的时候 —— 在这里 stop 掉看护，等于"系统一回收就把守护关掉"。
         * 收看护只应由明确的"取消激活"触发，见 [stop]。
         */
        super.onDestroy()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!guardBound) {
                bindGuard()
                KeepAliveGuardService.start(this@PrivilegeKeepAliveService)
            }
            ResurrectionScheduler.arm(this@PrivilegeKeepAliveService)
            // 周期性重试下发看护：首次下发常常赶在 Shizuku 用户服务绑定完成之前，
            // 那时 writeFile 会失败；而服务端重启、脚本被清掉也都需要重新下发。
            // 脚本本身有 pidfile 单实例判断，重复下发是幂等的。
            if (!KeepAliveManager.isRunning) startWatchdog()
            handler.postDelayed(this, TICK_MILLIS)
        }
    }

    private fun bindGuard() {
        if (guardBound) return
        runCatching {
            bindService(
                Intent(this, KeepAliveGuardService::class.java),
                guardConnection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_ABOVE_CLIENT,
            )
        }.onFailure { Log.w(TAG, "cannot bind guard service", it) }
    }

    /**
     * 下发 shell 看护。
     *
     * 放到后台线程：`PrivilegeManager.exec` 是阻塞的（要过 binder + 用户服务），
     * 在主线程调用会直接卡住 Service 的生命周期回调（ANR）。
     * 每 60 秒重下一次：脚本有 pidfile 单实例判断，重复调用是幂等的，而服务端重启后
     * 需要重新下发（服务端重启会清掉 /data/local/tmp 之外的东西？不会 —— 但后端断开时
     * 这次下发会失败，周期性重试是唯一不依赖事件的方式）。
     */
    private fun startWatchdog() {
        thread(name = "latools-watchdog-start") {
            runCatching { KeepAliveManager.start(applicationContext) }
            watchdogStarted = KeepAliveManager.isRunning
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.keep_alive_channel),
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = getString(R.string.keep_alive_channel_desc)
                    setShowBadge(false)
                },
            )
        }

        val pending = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.keep_alive_title))
            .setContentText(getString(R.string.keep_alive_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(pending)
            .build()
    }

    companion object {
        private const val TAG = "PrivilegeKeepAlive"

        private const val CHANNEL_ID = "privilege_hub"
        private const val NOTIFICATION_ID = 0x9A2

        /** 自检/重武装间隔。 */
        private const val TICK_MILLIS = 60_000L

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, PrivilegeKeepAliveService::class.java))
            }.onFailure { Log.w(TAG, "cannot start keep-alive service", it) }
        }

        fun stop(context: Context) {
            // 「取消激活」是唯一该收掉 shell 看护的入口：这里显式收，而不是
            // 依赖服务的 onDestroy（系统回收 STICKY 服务时也会走 onDestroy）。
            thread(name = "latools-watchdog-stop") {
                runCatching { KeepAliveManager.stop() }
            }
            runCatching { context.stopService(Intent(context, PrivilegeKeepAliveService::class.java)) }
        }
    }
}
