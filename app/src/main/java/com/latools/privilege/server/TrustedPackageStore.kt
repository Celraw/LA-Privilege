package com.latools.privilege.server

import android.content.Context
import android.util.Log
import com.latools.privilege.grant.GrantStore

/**
 * 「完全信任」名单的**跨进程搬运**。
 *
 * ## 为什么需要这个中间层
 *
 * 判定「完全信任」要读 [GrantStore]（SharedPreferences），而**服务端进程读不到它** ——
 * `shizuku_server` 是 `app_process` 起来的 uid 2000 进程，和应用不是同一个 Linux uid。
 * 这个坑在本模块里出现过多次（见 [SignatureGuard] 关于 `ActivityThread.currentApplication()`
 * 的踩坑记录），不能再走一遍。
 *
 * 所以采用与 [ProtectionStore] 完全相同的做法：
 *
 * ```
 * 应用进程（有 Context）            服务端进程（uid 2000，无 Context）
 *   GrantStore.trusted  ──推送──▶    CommandGuard.trustedPackages   ← 判定用这一份
 * ```
 *
 * 服务端只认推过来的那一份，不去读应用存储，也就不需要新的跨进程通道。
 *
 * ## 为什么"应用进程自己也要有一份"
 *
 * 命令拦截的调用点有**两处进程**：服务端 `Service.newProcess` 和模块应用进程的
 * `PrivilegeService.guardCommand`。Kotlin 的 `object` 每进程一份，所以两边都要装，
 * 否则会出现"服务端放行、应用进程拦"（或反过来）的错位 —— 这种一半生效的守卫
 * 比没有更危险，因为排查时两边日志对不上。
 */
internal object TrustedPackageStore {

    private const val TAG = "TrustedPackageStore"

    /**
     * 「完全信任」名单的**跨进程共享文件**。
     *
     * ## 为什么非得落一个文件（这是修过的真机故障）
     *
     * 拦截发生在 uid 2000 的**服务端进程**（`Service.newProcess`），而名单是应用进程
     * 从 GrantStore 读出来的。`CommandGuard` 是 Kotlin `object` —— **每进程一份**，
     * 所以应用进程 `installTrusted()` 对服务端那一份毫无影响：服务端的名单一直是空的，
     * 于是「完全信任」对第三方应用**完全不生效**。
     *
     * 为什么不用 binder 推：那要在 vendored 的 Shizuku AIDL 上加方法，牵动整条协议；
     * 而两个进程唯一需要的只是"一份几十字节的包名列表"。
     *
     * 为什么是 `/data/local/tmp`：app 进程写不了 uid 2000 能读的私有目录
     * （`/data/data/<pkg>` 是 0700），而 `/data/local/tmp` 下的世界可读文件
     * 两边都能访问 —— 应用进程用 shell 后端写，服务端（uid 2000）直接读。
     */
    internal const val SHARED_FILE = "/data/local/tmp/latools_privilege_trusted.txt"

    /**
     * 从 [GrantStore] 读出所有被标记「完全信任」的包名，装进 [CommandGuard]，
     * 并写一份到 [SHARED_FILE] 供服务端进程读取。
     *
     * ## 家族成员为什么在 [FamilyPolicy] 那边就写进 GrantStore
     *
     * 家族成员（同签名）由 `FamilyPolicy.sync` 拿 `grantFamily()` 落成授权记录，
     * 并把 `trusted` 一起置 true —— 所以**这里只需要读一份存储**，
     * 不需要把"家族"再当第二个参数传进来。
     *
     * 这样做的好处是口径唯一：用户关掉某个家族应用的「完全信任」开关时，
     * 改的也是同一条记录的 `trusted` 字段，下一次同步自然就把它排除掉。
     * 若这里再额外并一次 `family` 集合，那个"关掉"就会被重新加回来 —— 那正是
     * "关不掉的开关"，是本工程反复强调不能做的事。
     *
     * 只读、无副作用；由应用进程在「应用启动 / 用户切换完全信任开关 /
     * 家族策略同步」时调用。
     */
    fun syncFromGrants(context: Context): Set<String> {
        val trusted = runCatching {
            GrantStore(context).all()
                .filter { it.trusted }
                .map { it.packageName }
                .filter { it.isNotBlank() }
                .toSet()
        }.getOrElse {
            Log.w(TAG, "cannot read grant store", it)
            return emptySet()
        }

        CommandGuard.installTrusted(trusted)
        // 同步写一份给服务端进程（uid 2000）。写失败只记日志：
        // 应用进程那份仍然生效，服务端会退回"只信家族"的保守状态，不会因此放行任何人。
        publishForServer(trusted)
        Log.i(TAG, "trusted packages synced: ${trusted.size} -> $trusted")
        return trusted
    }

    /**
     * 把名单写到共享文件，供 uid 2000 的服务端进程读取。
     *
     * 内容格式：每行一个包名，`#` 开头为注释。服务端按行解析，
     * 所以这里**不写 JSON** —— 少一层解析就少一处可能对不上的地方。
     */
    internal fun publishForServer(trusted: Set<String>) {
        val text = buildString {
            appendLine("# 本文件由 LA 提权模块生成，供 uid 2000 的服务端进程读取「完全信任」名单。")
            appendLine("# 手工修改会在下次同步时被覆盖。")
            trusted.sorted().forEach { appendLine(it) }
        }
        val ok = runCatching {
            com.latools.privilege.privilege.PrivilegeManager.writeFile(
                SHARED_FILE,
                text.toByteArray(),
                append = false,
            )
        }.getOrElse {
            Log.w(TAG, "cannot publish trusted list to server", it)
            false
        }
        Log.i(TAG, "trusted list published to $SHARED_FILE -> $ok")
    }
}
