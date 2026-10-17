package com.latools.privilege.privilege

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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

/**
 * `:guard` 进程的哨兵服务 —— **双进程互相监视**（抄游龙护盾那一层的做法）。
 *
 * ## 为什么它不需要任何特权就有用
 *
 * 对手最常用的两种"停"其实是：
 *   · `kill -9 <pid>`（按 pid 杀）
 *   · `killBackgroundProcesses`（清后台，**不杀前台服务进程**）
 *
 * 这两者都**只作用于单个进程**。主进程和一个 `:guard` 进程互相绑定/拉起之后，
 * 死掉的那一半会被另一半在 1 秒内 `startForegroundService` 拉回来 ——
 * 全程不需要 Shizuku、不需要无障碍，纯应用内机制。
 *
 * ## 它救不了"真正的 `am force-stop`"，别指望
 *
 * `am force-stop <pkg>` 会杀掉该 uid 的**所有**进程并置 `stopped=true`，
 * 本进程也会一起死，那时只有 shell 侧的 [KeepAliveManager] 能把它拉回来。
 * 两层是互补的，不是二选一：
 *
 * ```
 * kill -9 / 清后台 / 厂商冻结   → 本服务（双进程互拉）
 * am force-stop / pm disable    → KeepAliveManager（uid 2000 看护）
 * ```
 *
 * ## 为什么必须是前台服务
 *
 * Android 12+ 禁止后台应用启动前台服务（`BackgroundServiceStartNotAllowedException`），
 * 而**处于前台服务状态的应用可以启动另一个前台服务**。哨兵自己先成为前台服务，
 * 才有资格去拉回同应用里的另一个进程 —— 这就是它必须 `startForeground` 的原因，
 * 不是为了那个通知本身。
 */
class KeepAliveGuardService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var hubBound = false

    private val binder = Binder()

    private val hubConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            hubBound = true
            Log.i(TAG, "hub process connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            hubBound = false
            Log.w(TAG, "hub process disconnected; pulling it back")
            pullUpHub()
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }
        bindHub()
        // 系统级兜底只武装一次（周期任务排一次即长期有效，重复排会被系统限流）。
        ResurrectionScheduler.arm(this)
        handler.postDelayed(tick, TICK_MILLIS)
        Log.i(TAG, "guard process up pid=${android.os.Process.myPid()}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        bindHub()
        // START_STICKY：被系统回收（非 force-stop）后由系统重建，省一次拉活。
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户从最近任务划掉：系统会 soon 杀掉进程，先把系统级兜底重新武装。
        ResurrectionScheduler.arm(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        runCatching { unbindService(hubConnection) }
        super.onDestroy()
    }

    /**
     * 周期性自检：绑不上主进程就重新绑定 + 显式拉起。
     *
     * `bindService` 返回后不一定立刻连上，所以这里同时用 `startForegroundService`
     * 兜一手 —— 两条路只要有一条通，主进程就会被拉起来。
     */
    private val tick = object : Runnable {
        override fun run() {
            if (!hubBound) {
                bindHub()
                pullUpHub()
            }
            handler.postDelayed(this, TICK_MILLIS)
        }
    }

    private fun bindHub() {
        if (hubBound) return
        runCatching {
            bindService(
                Intent(this, PrivilegeKeepAliveService::class.java),
                hubConnection,
                // BIND_ABOVE_CLIENT + BIND_IMPORTANT：把对端进程的 oom_adj 抬到前台附近，
                // 让它在内存压力下更晚被回收（这是"互拉"能成立的前提）。
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_ABOVE_CLIENT,
            )
        }.onFailure { Log.w(TAG, "cannot bind hub service", it) }
    }

    private fun pullUpHub() {
        runCatching {
            ContextCompat.startForegroundService(
                this, Intent(this, PrivilegeKeepAliveService::class.java),
            )
        }.onFailure { Log.w(TAG, "cannot pull up hub service", it) }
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.keep_alive_title))
            .setContentText(getString(R.string.keep_alive_guard_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        private const val TAG = "KeepAliveGuardService"
        private const val CHANNEL_ID = "privilege_guard"
        private const val NOTIFICATION_ID = 0x9A3

        /** 自检间隔：1 秒足够快，代价只是一次本地绑定检查。 */
        private const val TICK_MILLIS = 1_000L

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, KeepAliveGuardService::class.java))
            }.onFailure { Log.w(TAG, "cannot start guard service", it) }
        }
    }
}
