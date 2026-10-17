package com.latools.privilege.privilege

import com.latools.privilege.privilegeApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.shizuku.manager.starter.Starter
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Builds the one-shot ADB command that starts our vendored shell server.
 *
 * The server runs as the ADB shell user (uid 2000) and is what gives this app
 * its own privilege — no Shizuku app has to be installed. It mirrors what
 * Shizuku's own starter does: run `app_process` against our APK and load the
 * server main class.
 *
 * One caveat drives the shape of the command: `app_process` only reads the dex
 * files listed in CLASSPATH, and a modern APK is split across ~20 of them.
 * Pointing CLASSPATH at the APK therefore only exposes the primary dex, so the
 * command first unpacks every `classes*.dex` into a directory and puts all of
 * them on CLASSPATH.
 */
object ServerActivator {

    /** Main class of the vendored Shizuku server, living inside our APK. */
    const val SERVER_MAIN_CLASS = "rikka.shizuku.server.ShizukuService"

    /**
     * Process name the server actually runs under.
     *
     * The activation path goes through `libshizuku.so` (Shizuku's own starter),
     * which names the process `shizuku_server`; the manual `app_process`
     * command below uses [MANUAL_PROCESS_NAME] instead. Both have to be
     * recognized, because a server started by hand is still a server.
     */
    const val SERVER_PROCESS_NAME = "shizuku_server"

    /** Process name used by [buildOnDeviceCommand]. */
    const val MANUAL_PROCESS_NAME = "com.latools.privilege:server"

    /** Scratch directory the dex files are unpacked into. */
    const val DEX_DIR = "/data/local/tmp/latools-privilege"

    /** Path of the installed APK, used as the source of the dex files. */
    val apkPath: String
        get() = privilegeApp.applicationInfo.sourceDir

    /**
     * Stop the shell server — this is what "取消激活" does for the Shizuku
     * layer.
     *
     * The reliable way is to ask the server to exit: it knows it is ours, so
     * nothing depends on guessing a process name - which is exactly what broke
     * here before, because the name was taken from the manual command while the
     * running process is the one `libshizuku.so` starts. Killing by name stays
     * as the fallback for when the binder is already gone but the process is
     * not.
     */
    fun stopServer(): Boolean {
        val exited = runCatching {
            Shizuku.exit()
            true
        }.getOrDefault(false)
        if (exited) return true

        return runCatching {
            // pidof matches the process name, not the command line, so the
            // shell running this very command cannot match itself.
            PrivilegeManager.exec(
                "kill -9 \$(pidof $SERVER_PROCESS_NAME) 2>/dev/null; " +
                    "kill -9 \$(pidof $MANUAL_PROCESS_NAME) 2>/dev/null; true"
            ).isSuccess
        }.getOrDefault(false)
    }

    /**
     * On-device command (no `adb` prefix). Unpacks the dex files, then starts
     * the server with all of them on CLASSPATH.
     */
    fun buildOnDeviceCommand(): String = buildString {
        append("rm -rf $DEX_DIR; mkdir -p $DEX_DIR; ")
        append("cd $DEX_DIR && unzip -o -q '$apkPath' 'classes*.dex'; ")
        append("CLASSPATH=\$(ls $DEX_DIR/*.dex | tr '\\n' ':') ")
        append("app_process /system/bin --nice-name=$MANUAL_PROCESS_NAME $SERVER_MAIN_CLASS")
    }

    /**
     * The exact command the user runs once from a computer with adb, or from a
     * terminal on the device where root is available.
     */
    fun buildStartCommand(): String = "adb shell \"${buildOnDeviceCommand()}\""

    /** Same thing, but kept running in the background so adb can disconnect. */
    fun buildBackgroundStartCommand(): String =
        "adb shell \"nohup sh -c '${buildOnDeviceCommand()}' > /data/local/tmp/latools-privilege.log 2>&1 &\""

    // ---- 用设备上已有的 root 一键启动 --------------------------------------

    /** 等 root 管理器弹出授权框的上限。用户可能正在看那条弹窗。 */
    private const val ROOT_GRANT_TIMEOUT_SECONDS = 60L

    /**
     * 用**设备上已有的 root**（Magisk / KernelSU / APatch …）一键启动服务端。
     *
     * ## 这是最省事的一条路
     *
     * 另外两条路（无线调试、电脑执行命令）都要用户手动做几步；如果设备本来就已经 root 了，
     * 那么直接借那份已有的 root 把服务端拉起来就行 —— 用户只需点一下，
     * 再在 root 管理器的弹窗里点「允许」。这正是 Shizuku 原版「Start via root」的做法。
     *
     * ## 为什么走 `su -c` 而不是自己 setuid
     *
     * App 进程无法提权，只能请外部 root 管理器代跑 —— `su -c <cmd>` 就是那个标准入口，
     * 权限弹窗也由管理器负责（它记得用户的授权决定），我们不该绕过它。
     *
     * ## 为什么**不加** nohup / 后台符（踩过的坑）
     *
     * 第一版写成了 `nohup <cmd> > log 2>&1 &`，看着"更稳"，其实是错的：
     * 加了 `&` 之后 `su` 立刻返回 0，**启动器到底成没成功无从得知** ——
     * 失败也会被当成成功；输出还被重定向走，连错误信息都拿不到。
     *
     * 实际上 `libshizuku.so` 启动器**自己会 fork 出服务端然后退出**。
     * 无线调试那条路就是这么用的：`AdbClient.shellCommand(Starter.internalCommand)`
     * 一直读到输出里出现 `shizuku_starter exit with 0` 就算启动完成。
     * 所以这里前台执行、把输出读干即可。
     *
     * 之后由 [awaitServer] 轮询确认服务端真的连上了（"启动成功" ≠ "已就绪"）。
     */
    suspend fun startViaRoot(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            /*
             * 直接前台执行，**不加 nohup / 后台符**。
             *
             * 第一版写成了 `nohup <cmd> > log 2>&1 &`，看着更稳，其实是错的：
             * 加 `&` 后 su 立刻返回 0，启动器成没成功无从得知，失败也当成功。
             *
             * 实际上 libshizuku.so 启动器**自己会 fork 出服务端然后退出** ——
             * 无线调试那条路就是 `shellCommand(Starter.internalCommand)` 一直读到
             * `shizuku_starter exit with 0` 就算完成。所以这里读干输出、看退出码即可。
             *
             * 自己拼命令而不用 Starter.internalCommand，是为了给路径加引号：
             * 形如 `/data/app/~~xxx==/...` 的路径目前不含空格，但未加引号的
             * `=`/`~` 在 root shell 里是否被特殊处理取决于实现，加引号没有代价。
             */
            val cmd = "'${Starter.userCommand}' --apk='${privilegeApp.applicationInfo.sourceDir}'"

            val process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()

            // 读干 stdout：不读的话管道写满会让 su 卡住
            val output = process.inputStream.bufferedReader().use { it.readText() }

            val finished = process.waitFor(ROOT_GRANT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                error("等待 root 授权超时（${ROOT_GRANT_TIMEOUT_SECONDS}s）")
            }
            val code = process.exitValue()
            if (code != 0) {
                // 用户在 root 管理器里点了「拒绝」通常就是非 0
                error("root 拒绝了本次操作或启动失败（exit=$code）${output.take(200)}")
            }
            output
        }
    }

    /**
     * 轮询等待服务端可用。
     *
     * 启动是异步的（`su` 返回 ≠ 服务端已就绪），所以必须主动等一会儿 ——
     * 否则界面会立刻显示"激活失败"，而其实再等 1 秒就好了。
     */
    suspend fun awaitServer(timeoutMs: Long = 10_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            PrivilegeManager.refresh()
            if (PrivilegeManager.status.value.connected) return true
            delay(300)
        }
        return false
    }
}
