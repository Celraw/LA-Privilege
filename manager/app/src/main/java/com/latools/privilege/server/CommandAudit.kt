package com.latools.privilege.server

import android.content.Context
import android.util.Log
import com.latools.privilege.privilege.PrivilegeManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 命令审计 —— **谁、在哪个进程、执行了什么、结果如何**。
 *
 * ## 为什么要单独一个审计而不是复用守卫日志
 *
 * 守卫日志（`CommandGuard: check caller=… cmd=…`）只在"命令进入守卫"时打印，
 * 而且和判定逻辑混在一起：排查"某个软件到底用什么手法停我们工具箱"时，
 * 需要的是**只按调用方聚合**的一行式记录，不夹带判定细节。
 *
 * 更关键的是：光有 logcat 不够 —— 用户不一定接 adb，而且 logcat 环形缓冲随时被冲掉。
 * 所以这里双写：
 *
 *   · **logcat**（tag `CommandAudit`）：两个进程都能用，服务端进程（uid 2000，没有
 *     Context）也能留痕；
 *   · **文件**（应用外部私有目录，adb 与应用都能读）：应用进程负责落盘，按 1MB 轮转，
 *     这样"某软件在我们通道上执行过什么"可以直接事后翻。
 *
 * ## 记录什么、不记录什么
 *
 * 记：时间、来源（哪个通道）、调用方 uid 与包名、命令原文（截断）、判定结果。
 * 不记：命令输出。输出可能包含用户隐私（文件内容、账号），审计的目的只是
 * "谁试图用我们的特权做什么"，不需要把执行结果也存下来。
 */
object CommandAudit {

    private const val TAG = "CommandAudit"

    /** 单条命令保留的最大长度：够看清意图，又不至于把日志撑爆。 */
    private const val MAX_COMMAND_LENGTH = 400

    /** 落盘文件按这个大小轮转（超过就改名成 .1 并重开）。 */
    private const val MAX_FILE_BYTES = 1L * 1024 * 1024

    private const val FILE_NAME = "command-audit.log"

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var logFile: File? = null

    /**
     * 服务端进程（uid 2000，没有 Context）的落盘位置。
     *
     * 与看护脚本同目录、同样用中性短名：这个文件里写着"哪个包用什么命令停过我们"，
     * 属于敏感信息，放在普通应用读不到的 `/data/local/tmp` 下正合适
     * （该目录是 0711 root:shell）。
     */
    private val shellFile = File("/data/local/tmp/.sk/a")

    /** 服务端那份日志的路径（供 [serverTail] / [clearServer] 用）。 */
    private const val SHELL_FILE = "/data/local/tmp/.sk/a"

    /** 应用进程初始化时调用；服务端进程没有 Context，走 [shellFile]。 */
    fun init(context: Context) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            logFile = File(dir, FILE_NAME)
        }.onFailure { Log.w(TAG, "cannot prepare audit file", it) }
    }

    /** 审计文件路径（给用户看的）。 */
    fun filePath(): String? = (logFile ?: shellFile).absolutePath

    /** 实际可写的落盘文件：应用进程用 Context 目录，服务端进程用 /data/local/tmp。 */
    private fun resolveFile(): File? {
        logFile?.let { return it }
        return runCatching {
            shellFile.parentFile?.takeIf { !it.exists() }?.mkdirs()
            shellFile
        }.getOrNull()
    }

    /**
     * 记一条。
     *
     * @param source 通道：`aidl-sync` / `aidl-async` / `guard` / `watchdog`
     * @param decision `ALLOW` / `ALLOW(family)` / `BLOCKED` / `-13` 之类
     */
    fun record(
        source: String,
        uid: Int,
        packageName: String?,
        command: String,
        decision: String,
    ) {
        val line = buildString {
            append(timeFormat.format(Date()))
            append(" | ").append(source)
            append(" | uid=").append(uid)
            append(" | ").append(packageName ?: "-")
            append(" | ").append(decision)
            append(" | ").append(oneLine(command).take(MAX_COMMAND_LENGTH))
        }

        // logcat 一定记：服务端进程没有 Context，这是它唯一的出口。
        Log.i(TAG, line)

        val file = resolveFile() ?: return
        runCatching {
            if (file.length() > MAX_FILE_BYTES) {
                val backup = File(file.parentFile, "$FILE_NAME.1")
                runCatching { backup.delete() }
                runCatching { file.renameTo(backup) }
            }
            file.appendText(line + "\n")
        }.onFailure { Log.w(TAG, "cannot append audit line", it) }
    }

    /** 把命令里的换行压成 `\n` 字面量，保证"一条命令一行"，便于 grep。 */
    private fun oneLine(command: String): String =
        command.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n")

    /**
     * 读最后 [lines] 行（运行日志页面用）。
     *
     * [excludePackages] 用来把**我们自己的命令**过滤掉：模块内部的探活、模块列表、
     * 白名单设置这些每条都会进审计，不滤掉的话真正要看的"外部应用干了什么"
     * 会被淹掉。
     *
     * ⚠️ 过滤只比对**包名字段**（第 4 列），不能对整行做 `contains`：
     * 别的应用执行的命令里完全可能写着 `com.latools.privilege`（那正是攻击），
     * 按整行过滤会把最该看到的记录藏起来。
     */
    fun tail(
        lines: Int = 300,
        excludePackages: Set<String> = emptySet(),
    ): List<String> {
        val file = logFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            val source = if (excludePackages.isEmpty()) {
                file.readLines()
            } else {
                file.readLines().filter { line -> packageFieldOf(line) !in excludePackages }
            }
            if (source.size <= lines) source else source.takeLast(lines)
        }.getOrDefault(emptyList())
    }

    /** 清空审计文件（页面上的「清空」按钮）。 */
    fun clear(): Boolean {
        val file = logFile ?: return false
        return runCatching {
            if (file.exists() && !file.delete()) return@runCatching false
            file.createNewFile()
        }.isSuccess
    }

    /**
     * 服务端进程（uid 2000）那份日志。
     *
     * ⚠️ 不需要 adb —— **我们本来就有 shell 身份**：模块自己的用户服务
     * （`com.latools.privilege:privileged`）就是 uid 2000，直接 `tail` 一下就能读。
     * 之前把它写成"只能用 adb 看"是偷懒：既然有后端，就不该让用户去连电脑。
     *
     * 只有后端没连上时才会返回空表 —— 那时 UI 会照实显示"暂无记录"。
     */
    fun serverTail(
        lines: Int = 300,
        excludePackages: Set<String> = emptySet(),
    ): List<String> = runCatching {
        val raw = PrivilegeManager.exec("tail -n $lines '$SHELL_FILE' 2>/dev/null").stdoutText
        val source = raw.lines().filter { it.isNotBlank() }
        if (excludePackages.isEmpty()) source
        else source.filter { line -> packageFieldOf(line) !in excludePackages }
    }.getOrDefault(emptyList())

    /** 清空服务端那份日志（同样走 shell 后端，不需要 adb）。 */
    fun clearServer(): Boolean = runCatching {
        PrivilegeManager.exec(": > '$SHELL_FILE' 2>/dev/null; true").isSuccess
    }.getOrDefault(false)

    /** 第 4 列是包名：`时间 | 通道 | uid | 包名 | 判定 | 命令`。 */
    private fun packageFieldOf(line: String): String? = line.split(" | ").getOrNull(3)
}
