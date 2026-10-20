package com.latools.privilege.privilege

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log

/**
 * 开机自启的执行宿主。
 *
 * 放在 Service 里而不是直接在 [com.latools.privilege.receiver.BootReceiver] 里跑：
 * 广播接收器只有约 10 秒，而开机后系统拉起 adbd、扫描回环端口、等服务端 binder
 * 加起来的预算远超这个窗口。Service 可以活得更久，也能在失败时发通知。
 */
class AdbBootService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) {
            Log.i(TAG, "already running, ignore duplicate start")
            return START_NOT_STICKY
        }
        running = true
        Thread {
            try {
                // 等系统把 adbd / 无线调试服务拉起来，太快会扫不到端口
                SystemClock.sleep(FIRST_ATTEMPT_DELAY_MS)
                var success = false
                for (attempt in 1..MAX_ATTEMPTS) {
                    Log.i(TAG, "attempt $attempt")
                    success = runCatching { AdbBootAutoStart.run(this) }.getOrDefault(false)
                    if (success) break
                    if (attempt < MAX_ATTEMPTS) SystemClock.sleep(RETRY_DELAY_MS)
                }
                Log.i(TAG, "finished, success=$success")
            } finally {
                running = false
                stopSelf()
            }
        }.apply { name = "adb-boot-autostart" }.start()
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "AdbBootService"
        private const val FIRST_ATTEMPT_DELAY_MS = 60_000L
        private const val RETRY_DELAY_MS = 15_000L
        private const val MAX_ATTEMPTS = 3

        @Volatile private var running = false

        fun start(context: Context) {
            runCatching {
                context.applicationContext.startService(Intent(context, AdbBootService::class.java))
            }.onFailure { Log.w(TAG, "start failed: ${it.message}") }
        }
    }
}