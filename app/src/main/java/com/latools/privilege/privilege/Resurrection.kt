package com.latools.privilege.privilege

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * 系统级兜底：把"重新拉起自己"这件事**交给系统**去记（抄游龙护盾的 C 层）。
 *
 * ## 它挡的是什么，不挡什么（别把话说满）
 *
 * 挡：`kill -9`、清后台、厂商"冻结"把进程收走之后 —— 闹钟/任务由系统持有，
 * 到点会把应用叫起来。
 *
 * **不挡**：真正的 `am force-stop`。force-stop 会**取消该应用的闹钟与任务**，
 * 那一层只能靠 shell 侧的 [KeepAliveManager]。所以两者都要有。
 *
 * ## 两个实现细节
 *
 * · 用 `setAndAllowWhileIdle` 而不是 `setExactAndAllowWhileIdle`：后者在 Android 12+
 *   需要用户单独授予"闹钟与提醒"权限，为了一个兜底机制去讨这个权限不划算；
 * · JobScheduler 用 `setPersisted(true)`：重启后仍由系统重新调度（依赖
 *   RECEIVE_BOOT_COMPLETED），且固定 ID 重复调用是幂等的。
 */
object ResurrectionScheduler {

    private const val TAG = "ResurrectionScheduler"

    const val ACTION_RESURRECT = "com.latools.privilege.intent.action.RESURRECT"

    private const val JOB_ID = 0x9A40
    private const val ALARM_REQUEST = 0x9A41

    /** 兜底间隔：15 分钟（JobScheduler 的最短周期），闹钟取 1 分钟更积极。 */
    private const val ALARM_INTERVAL_MILLIS = 60_000L
    private const val JOB_INTERVAL_MILLIS = 15 * 60 * 1000L

    /**
     * 是否已经武装过。
     *
     * ⚠️ 这个标志不是优化，是**必需**：`JobScheduler.schedule()` 在 60 秒内被调用超过
     * 250 次会抛 `IllegalStateException`（系统的滥用限流）。哨兵每秒自检一次，
     * 若无脑重排任务，一分钟内必然撞上限流 —— 实测就是这样刷屏的。
     * 周期任务排一次就一直有效，只有**一次性闹钟**需要在响过之后重新武装。
     */
    @Volatile
    private var armed = false

    /** 幂等地重新武装闹钟 + 周期任务。 */
    fun arm(context: Context) {
        if (armed) return
        armed = true
        runCatching { armAlarm(context) }
            .onFailure { Log.w(TAG, "cannot arm alarm", it) }
        runCatching { armJob(context) }
            .onFailure { Log.w(TAG, "cannot arm job", it) }
    }

    /** 闹钟响过之后重新武装下一次（只有闹钟需要，任务本身是周期的）。 */
    fun rearm(context: Context) {
        armed = false
        arm(context)
    }

    /** 闹钟是一次性的，响过之后由接收器再次 [arm]。 */
    private fun armAlarm(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST,
            Intent(context, ResurrectionReceiver::class.java).setAction(ACTION_RESURRECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + ALARM_INTERVAL_MILLIS,
            pending,
        )
    }

    private fun armJob(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, ResurrectionJobService::class.java))
            .setPersisted(true)
            .setPeriodic(JOB_INTERVAL_MILLIS)
            .build()
        scheduler.schedule(job)
    }

    /** 把两块"活着的证据"一起叫起来。 */
    internal fun resurrect(context: Context) {
        Log.i(TAG, "resurrect")
        PrivilegeKeepAliveService.start(context)
        KeepAliveGuardService.start(context)
        rearm(context)
    }
}

/** 闹钟到点：把哨兵与中枢一起叫起来，然后重新武装。 */
class ResurrectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ResurrectionScheduler.ACTION_RESURRECT) return
        ResurrectionScheduler.resurrect(context)
    }
}

/**
 * JobScheduler 托底：系统在满足条件时调度。
 *
 * `setPersisted(true)` 让任务在重启后仍然存在，是"应用被系统清掉"这一类场景里
 * 最省电也最可靠的兜底。
 */
class ResurrectionJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        ResurrectionScheduler.resurrect(this)
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
