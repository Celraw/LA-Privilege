package com.latools.privilege.privilege

import android.content.Context
import android.util.Log
import com.latools.privilege.family.FamilyRegistry
import com.latools.privilege.server.WakeTokenStore

/**
 * shell 侧家族看护（uid 2000）—— 唯一能扛住**真正的 `am force-stop`** 的一层。
 *
 * 为什么必须有它：`am force-stop` 会把应用置为 `stopped=true`，此后它自己无法再被
 * 广播/服务唤醒，应用内的双进程互拉也一起死。只有跑在 **uid 2000** 的守护不受影响，
 * 可以显式 `am start` 把应用拉回来（显式启动会清掉 `stopped`）。
 *
 * 抗"对手很强"的三个设计（对照游龙护盾的做法实测有效）：
 *  1. **中性命名**：目录 `/data/local/tmp/.sk`、shell 副本 `b`，进程名/路径不含
 *     `latools`/`privilege`/`watchdog` 之类关键词，`ps | grep latools` 扫不到；
 *  2. **两份互相看护**：a/b 互查 pidfile，杀一个另一个 1 秒内把它拉起来；
 *  3. **三种状态都能恢复**：`stopped=true` → `am start`；`enabled=2/3` → `pm enable`；
 *     `suspended=true` → `pm unsuspend`。
 *
 * ⚠️ 判断"应用在不在"不能用 `pidof`：Linux `comm` 只有 15 字节，`com.latools.app`
 * 正好 15 字节，`com.latools.app:protection` 截断后同名 —— 主进程死了会被误判成活着。
 * 脚本用 `ps -A -o NAME` + `grep -qx` 做整行精确匹配。
 */
object KeepAliveManager {

    private const val TAG = "KeepAliveManager"
    private const val WORK_DIR = "/data/local/tmp/.sk"
    private const val SHELL_COPY = "$WORK_DIR/b"
    private const val SCRIPT_PATH = "$WORK_DIR/c"
    private const val LOG_PATH = "$WORK_DIR/l"
    private const val INTERVAL_SECONDS = 2
    private const val LOG_MAX_BYTES = 128 * 1024

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var running = false

    /** 「静默唤醒」令牌；null 表示尚未交换（此时回退 `am start`）。 */
    @Volatile
    private var wakeToken: String? = null

    /** 令牌的合法形态：64 位 hex。拼进 shell 前必须校验，防注入。 */
    private val WAKE_TOKEN_REGEX = Regex("^[a-f0-9]{64}$")

    val isRunning: Boolean get() = running

    fun start(context: Context) {
        val packages = watchList(context)
        if (packages.isEmpty()) {
            Log.w(TAG, "watch list empty; watchdog not started")
            return
        }
        /*
         * 取「静默唤醒」令牌。
         *
         * ⚠️ 必须过 [WAKE_TOKEN_REGEX]：它要被拼进 shell 脚本，含引号/分号的令牌
         * 能改掉整段脚本。令牌来自共享存储（由工具箱经签名校验通道写入），
         * 但"来自自己人"不等于"可以做注入假设" —— 这是本工程一贯的原则。
         * 不合法就当没有令牌，看护回退到 `am start`。
         */
        wakeToken = runCatching { WakeTokenStore.load(context) }
            .getOrNull()
            ?.takeIf { WAKE_TOKEN_REGEX.matches(it) }

        runCatching {
            if (!installScript(packages)) return@runCatching
            whitelist(packages)
            val command = buildString {
                append("chmod 700 '$SHELL_COPY' '$SCRIPT_PATH' 2>/dev/null; ")
                // nohup + setsid + 全套重定向：不脱离会话或不重定向，本次 exec 会一直
                // 读到子进程的管道 EOF，卡满 60s 超时。
                append("nohup setsid '$SHELL_COPY' '$SCRIPT_PATH' a >/dev/null 2>&1 </dev/null &")
            }
            val result = PrivilegeManager.exec(command)
            running = result.isSuccess
            lastError = if (result.isSuccess) null else result.mergedText.ifBlank { "启动看护失败" }
            Log.i(TAG, "watchdog start ok=${result.isSuccess} packages=$packages")
        }.onFailure {
            lastError = it.message
            Log.w(TAG, "cannot start watchdog", it)
        }
    }

    /** 取消激活时停掉两份实例。 */
    fun stop() {
        running = false
        runCatching {
            PrivilegeManager.exec(
                "for f in '$WORK_DIR'/?.pid; do " +
                    "[ -f \"\$f\" ] && kill \$(cat \"\$f\") 2>/dev/null; rm -f \"\$f\"; done; true"
            )
            Log.i(TAG, "watchdog stopped")
        }.onFailure { Log.w(TAG, "cannot stop watchdog", it) }
    }

    fun tailLog(lines: Int = 60): String = runCatching {
        PrivilegeManager.exec("tail -n $lines '$LOG_PATH' 2>/dev/null").stdoutText
    }.getOrDefault("")

    /** 清空看护日志（日志页的「清空」按钮）。 */
    fun clearLog(): Boolean = runCatching {
        PrivilegeManager.exec(": > '$LOG_PATH' 2>/dev/null; true").isSuccess
    }.getOrDefault(false)

    // ---------------------------------------------------------------- 内部

    /** 看护名单 = 同签名家族（含 LA 工具箱）+ 本模块自己。 */
    private fun watchList(context: Context): List<String> {
        val family = runCatching { FamilyRegistry.packages(context) }.getOrDefault(emptySet())
        return (family + context.packageName)
            .filter { it.isNotBlank() && PACKAGE_NAME_REGEX.matches(it) }
            .distinct()
            .sorted()
    }

    private fun installScript(packages: List<String>): Boolean {
        if (!PrivilegeManager.writeFile(
                SCRIPT_PATH, buildScript(packages).toByteArray(), append = false,
            )
        ) {
            lastError = "写入看护脚本失败"
            Log.w(TAG, lastError ?: "写入看护脚本失败")
            return false
        }
        // shell 副本只为一个中性进程名：`ps` 里看到的是 "b"，不是一眼可辨的 "sh"。
        PrivilegeManager.exec(
            "cp -f /system/bin/sh '$SHELL_COPY' 2>/dev/null || cp -f /system/bin/toybox '$SHELL_COPY' 2>/dev/null; true"
        )
        return true
    }

    /** 省电白名单 + 后台运行许可：挡的是**系统**（厂商冻结/回收），不是对手。 */
    private fun whitelist(packages: List<String>) {
        val command = buildString {
            for (pkg in packages) {
                append("dumpsys deviceidle whitelist +$pkg >/dev/null 2>&1; ")
                append("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ")
            }
            append("true")
        }
        runCatching { PrivilegeManager.exec(command) }
            .onFailure { Log.w(TAG, "cannot whitelist family packages", it) }
    }

    /**
     * 生成看护脚本。包名先过正则再拼进脚本 —— 这是唯一把外部数据拼进 shell 的地方，
     * "来自系统"不等于"可以不做检查"：一条引号就能改掉整段脚本。
     *
     * 令牌同理：只接受 64 位 hex（[WAKE_TOKEN_REGEX]），不满足就**不拼进脚本**，
     * 看护回退到 `am start`。这是刻意的 —— 令牌一旦含引号/分号就能改掉整段脚本，
     * 而它来自共享存储，不能假定"一定干净"。
     */
    private fun buildScript(packages: List<String>): String {
        val list = packages.joinToString(" ")
        val token = wakeToken ?: ""
        return """
            #!/system/bin/sh
            # 家族看护（shell 身份）。用法: sh 本脚本 a|b —— 两个角色互相看护。
            ROLE=${'$'}1
            DIR=$WORK_DIR
            SH=$SHELL_COPY
            WAKE_TOKEN="$token"
            SELF="${'$'}DIR/${'$'}ROLE.pid"
            PEER="${'$'}DIR/${'$'}([ "${'$'}ROLE" = a ] && echo b || echo a).pid"
            PEER_ROLE=${'$'}([ "${'$'}ROLE" = a ] && echo b || echo a)
            LOG="${'$'}DIR/l"
            TARGETS="$list"

            log() { echo "${'$'}(date +%m-%d\ %H:%M:%S) [${'$'}ROLE] ${'$'}*" >> "${'$'}LOG"; }

            if [ -f "${'$'}LOG" ] && [ ${'$'}(wc -c < "${'$'}LOG" 2>/dev/null || echo 0) -gt $LOG_MAX_BYTES ]; then
              tail -n 200 "${'$'}LOG" > "${'$'}LOG.t" 2>/dev/null && mv "${'$'}LOG.t" "${'$'}LOG"
            fi

            # 单实例：同角色已有活着的实例就不再起第二个。
            if [ -f "${'$'}SELF" ]; then
              OLD=${'$'}(cat "${'$'}SELF" 2>/dev/null)
              [ -n "${'$'}OLD" ] && kill -0 "${'$'}OLD" 2>/dev/null && exit 0
            fi
            echo ${'$'}${'$'} > "${'$'}SELF"

            alive() { ps -A -o NAME 2>/dev/null | grep -qx "${'$'}1"; }

            revive() {
              PKG="${'$'}1"
              EN=${'$'}(dumpsys package "${'$'}PKG" 2>/dev/null | grep -m1 -o 'enabled=[0-9]' | cut -d= -f2)
              case "${'$'}EN" in
                2|3) log "enable ${'$'}PKG"; pm enable "${'$'}PKG" >/dev/null 2>&1 ;;
              esac
              if dumpsys package "${'$'}PKG" 2>/dev/null | grep -q 'suspended=true'; then
                log "unsuspend ${'$'}PKG"; pm unsuspend "${'$'}PKG" >/dev/null 2>&1
              fi
              log "revive ${'$'}PKG"
              # ⚠️ 这里**只拉起进程，不拉起界面**。
              #
              # 原来用的是 `monkey -p "${'$'}PKG" -c android.intent.category.LAUNCHER 1`
              # —— monkey 的语义就是"点一下桌面图标"，必然把界面强制切到前台，
              # 用户每次都看到窗口被抢走（实测反馈："每次都要强制跳转"）。
              #
              # 现在改为调用工具箱专门提供的「静默唤醒」Provider：
              #   content call --uri content://<pkg>.wake --method wake --arg <令牌>
              # 它的 onCreate 只会启动保活前台服务，**绝不 startActivity**。
              #
              # 鉴权是双因子（Provider 内部校验）：
              #   1) 调用方 uid 必须是 2000（shell，即本进程）；
              #   2) 必须出示令牌 —— 该令牌由工具箱每次安装随机生成，
              #      经"已按签名校验"的 ILaToolsService 通道交换过来。
              # 签名级权限在这里用不了：shell 是系统密钥签的，与工具箱签名不同。
              #
              # 兜底：Provider 没通（旧版工具箱 / 令牌未交换）时才退回 `am start`。
              # 注意**不再回退到 monkey** —— 宁可退回会切前台的 am start，
              # 也不要回到"模拟点桌面图标"那种必然抢焦点的写法。
              if [ -n "${'$'}WAKE_TOKEN" ]; then
                if content call --uri "content://${'$'}PKG.wake" --method wake --arg "${'$'}WAKE_TOKEN" >/dev/null 2>&1; then
                  return 0
                fi
                log "wake provider failed for ${'$'}PKG, falling back to am start"
              fi
              C=${'$'}(cmd package resolve-activity --brief "${'$'}PKG" 2>/dev/null | tail -n 1)
              [ -n "${'$'}C" ] && am start -n "${'$'}C" >/dev/null 2>&1
            }

            log "start pid=${'$'}${'$'} targets=[${'$'}TARGETS]"
            i=0
            while true; do
              # ① 同伴还在不在：杀一个，另一个 1 秒内把它拉起来。
              P=${'$'}(cat "${'$'}PEER" 2>/dev/null)
              if [ -z "${'$'}P" ] || ! kill -0 "${'$'}P" 2>/dev/null; then
                log "peer ${'$'}PEER_ROLE down, respawn"
                nohup "${'$'}SH" "$SCRIPT_PATH" "${'$'}PEER_ROLE" >/dev/null 2>&1 </dev/null &
                sleep 1
              fi
              # ② 每个家族应用在不在。
              for PKG in ${'$'}TARGETS; do
                alive "${'$'}PKG" || revive "${'$'}PKG"
              done
              i=${'$'}((i+1))
              [ ${'$'}((i % 900)) -eq 0 ] && log "alive ${'$'}((i * $INTERVAL_SECONDS))s"
              sleep $INTERVAL_SECONDS
            done
        """.trimIndent()
    }

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
}
