package com.latools.privilege.server

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import rikka.hidden.compat.PackageManagerApis

/**
 * 命令拦截守卫 —— 阻止"通过本模块强停受保护应用"。
 *
 * ## 它挡的是什么
 *
 * 一个持有 Shizuku 权限的恶意应用，最直接的"删除防护软件"手段是执行：
 *
 * ```
 * am force-stop com.latools.app      # 先停掉工具箱，它的保活/守护就全废了
 * pm disable-user com.latools.app    # 或直接停用
 * pm uninstall com.latools.app       # 卸载
 * ```
 *
 * 这些命令都要经过服务端的 [Service.newProcess]，所以在那里拦下来最直接。
 *
 * ## ⚠️ 为什么"在命令层拦截"是**第二道**、不是第一道
 *
 * 命令层的检查**可以被绕过** —— 恶意应用可以从服务端申请一个 UserService
 * （它自己的类跑在 uid 2000 里），然后在那个进程里执行同样的命令：
 *
 * ```
 * 服务端 → UserService(uid 2000, 恶意代码) → Runtime.exec("am force-stop ...")
 *                                              ↑ 完全不经过本模块
 * ```
 *
 * 所以**第一道闸门必须是 [SignatureGuard.checkUserServiceCaller]**（谁能申请
 * UserService）。本类只负责兜住"直接调用 newProcess"这条路 —— 两道一起才成立，
 * 单靠任何一道都有洞。
 *
 * ## 为什么用"包名解析"而不是精确匹配整条命令
 *
 * 命令是字符串数组，写法可以无穷变：
 *   · `am force-stop com.x` / `/system/bin/am force-stop com.x`
 *   · `am force-stop --user 0 com.x`
 *   · `sh -c "am force-stop com.x"`（整条塞进一个参数）
 *   · `am force-stop 'com.x'`（带引号）
 * 精确匹配会被随手绕过。这里改用**先判断"是不是强停类命令"，
 * 再在整条命令的文本里找受保护包名**，覆盖面大得多。
 *
 * 仍然不是万无一失（例如用变量拼接、base64 解码后再执行），但那些写法
 * 已经超出"脚本小子拿别人写的病毒"的范畴了。**不要把它宣传成绝对防护。**
 */
object CommandGuard {

    private const val TAG = "CommandGuard"

    /** 拒绝时的固定前缀，便于客户端识别并给出可操作提示。 */
    const val DENY_PREFIX = "Privilege Denial: "

    /**
     * 受保护的包名。
     *
     * 这些应用不允许被本模块执行"强制停止 / 停用 / 卸载 / 清除数据"类操作。
     * 由 [init] 在服务端启动时注入（服务端没有 Context，拿不到自己的包名）。
     */
    @Volatile
    private var protectedPackages: Set<String> = emptySet()

    /**
     * 「自己人」——被拒绝时**豁免**的调用方（同签名家族 + 本模块自己）。
     *
     * ## 为什么需要"豁免"这个概念，而不是"谁都不许强停家族"
     *
     * 家族成员之间互相重启/强停是**正常功能**（工具箱重启自己、模块重启工具箱），
     * 按签名把它们和自己一视同仁地拦掉，会把正常功能一起打死 —— 那种"安全"
     * 用户第一件事就是想办法关掉它。
     *
     * 要拦的是**外部软件拿我们的特权去杀自己人**：那不是功能，那是攻击。
     * 而调用方是不是同签名，是**不可伪造**的判据（攻击者没有我们的私钥），
     * 所以"按签名豁免"不会留下可绕过的口子。
     *
     * 注意 self 也在豁免集合里：应用进程内我们自己发起、没有 Binder 事务的调用
     * （用户在界面上点"强行停止/重启"）归到自己名下，不该被自己的守卫拦下。
     */
    @Volatile
    private var exemptCallers: Set<String> = emptySet()

    /** 只打一次"守卫未初始化"的告警，避免每条命令都刷屏。 */
    @Volatile
    private var warnedUninitialized = false

    /**
     * 运行时追加的受保护包（来自 LA 工具箱专属通道的 `setProtected`）。
     *
     * 与 [protectedPackages] 分开存，是为了保住一条边界：**初始化出来的名单是
     * "我们自己的代码 + 家族"，运行时名单只允许做加法**。允许运行时把包从
     * 受保护名单里"摘掉"就等于把闸门交给调用方 —— 攻击者只要先摘掉目标再动手。
     * 所以 [protect] 只接受 `protect = true`，`false` 只是把运行时追加项移除，
     * 动不了初始化出来的那一份。
     */
    @Volatile
    private var dynamicProtected: Set<String> = emptySet()

    /**
     * 是否需要拦截。
     *
     * `false` 时本守卫完全放行 —— 这是**默认值**，因为服务端可能被单独启动
     * （例如排查问题时手动 `app_process`），此时不该因为守卫没初始化就把
     * 所有命令都拒掉。但注意：初始化失败会打印警告，便于发现。
     */
    @Volatile
    private var enabled = false

    /**
     * 必须加 `@JvmOverloads`：调用方是 Java（`ShizukuService.main`），
     * 而 Kotlin 的默认参数在 Java 侧不会自动生成重载 ——
     * 不加会得到一个很迷惑的编译错误："无法将类 CommandGuard 中的方法 init
     * 应用到给定类型"，看不出是默认参数的问题。
     *
     * ## 受保护名单 = 同签名家族 + 额外指定
     *
     * [extraProtected] 只是补充（工具箱），**主要成员是动态枚举出来的**：
     * 所有与本模块同签名的已安装应用。
     *
     * 为什么按签名划边界：同签名意味着"这是我们发布的代码"，它们是一个整体 ——
     * 用户装的是工具箱，模块只是其中一个部件；任何一个家族成员被别的应用
     * 强停/卸载，整套防护都会缺一块。固定包名清单则每加一个家族应用
     * 都要改代码重编译，容易漏。
     */
    @JvmOverloads
    fun init(selfPackageName: String, extraProtected: Set<String> = emptySet()) {
        val family = sameSignaturePackages(selfPackageName)
        protectedPackages = (extraProtected + family + selfPackageName)
            .filter { it.isNotBlank() }
            .toSet()
        /*
         * 豁免集合 = 家族 + 模块自己 + **extraProtected**。
         *
         * ⚠️ 这里必须把 extraProtected 也并进来，不能再只写 `family + selfPackageName`。
         * 真机故障就是这么来的：`ShizukuService.main` 传入的 extraProtected 是
         * 工具箱包名（`com.latools.app`），它进了 protectedPackages 却**没进豁免**，
         * 于是工具箱被登记成"要保护的对象"、同时又被当成"外人"去审 ——
         * 自己人执行自己的功能被自己的守卫拦下（BLOCKED(tamper)）。
         *
         * extraProtected 的语义本来就是"我们自己的、要保护的应用"，
         * 它当然也该是我们信任的调用方，两个集合按同一条边界划分才不会自相矛盾。
         */
        exemptCallers = (family + selfPackageName + extraProtected)
            .filter { it.isNotBlank() }
            .toSet()
        enabled = protectedPackages.isNotEmpty()
        /*
         * 这条日志带一个独特标记（"GUARD-BUILD-2"）。
         *
         * 为什么需要它：服务端是 app_process 起的长驻进程，改了代码之后
         * **必须重启服务端才会生效** —— 否则设备上跑的还是旧代码，而症状
         * 看起来像"拦截没生效"，很容易误判成逻辑写错了。
         * 有个唯一标记就能一眼确认当前跑的是哪一版。
         */
        Log.i(
            TAG,
            "GUARD-BUILD-3 server-init enabled=$enabled family=${family.size} " +
                "exempt=$exemptCallers protected=$protectedPackages",
        )
    }

    /**
     * **应用进程专用**初始化。
     *
     * ## 为什么必须有这一条（这是之前最大的一个漏洞）
     *
     * [check] 的三处调用点里有两处（`PrivilegeManager.exec` 与
     * `PrivilegeService.guardCommand`）跑在**应用进程**，而 [init] 只在
     * `ShizukuService.main`（uid 2000 的 `app_process` 进程）里被调用。
     * Kotlin 的 `object` 是**每个进程一份**，于是应用进程里 `enabled` 一直是默认的
     * false，那两处拦截**全部直接放行** —— 而它们恰恰是"第三方通过本模块执行命令"
     * 和"Dhizuku 后端执行命令"的唯一收口点。
     *
     * 症状很有迷惑性：日志里看不到任何拦截记录，看起来像是"判定条件没命中"，
     * 实际是"守卫根本没启用"。
     *
     * ## 家族名单为什么由调用方传入
     *
     * 本类自己的枚举（[sameSignaturePackages]）走隐藏 `IPackageManager`，
     * 那是**服务端没有 Context 时唯一可行的路**。应用进程里已经有更合适的权威来源
     * ——`FamilyRegistry`（公开 API + 缓存）。让它算好传进来，避免两处各自枚举
     * 一份、时间点不同还会漂移。
     */
    @JvmOverloads
    fun initFromApp(
        selfPackageName: String,
        family: Set<String>,
        extraProtected: Set<String> = emptySet(),
    ) {
        protectedPackages = (extraProtected + family + selfPackageName)
            .filter { it.isNotBlank() }
            .toSet()
        // 与 init 同口径：extraProtected 既是受保护对象，也是被信任的调用方。
        exemptCallers = (family + selfPackageName + extraProtected)
            .filter { it.isNotBlank() }
            .toSet()
        enabled = true
        Log.i(
            TAG,
            "GUARD-BUILD-3 app-init enabled=$enabled exempt=$exemptCallers " +
                "protected=$protectedPackages",
        )
    }

    /**
     * 枚举所有与本模块**同签名**的已安装应用。
     *
     * ## 为什么动态枚举
     *
     * 这个家族会变（工具箱换包名、加新的家族应用）。写死的话每变一次都要
     * 改代码、重编译、重装。而"同签名"这个条件本身稳定且**不可伪造** ——
     * 攻击者拿不到我们的私钥，就永远进不了这个集合。
     *
     * ## 取签名的方式
     *
     * 用隐藏的 `IPackageManager`（[PackageManagerApis]）而不是 Context ——
     * 本类会跑在 `app_process` 起的服务端进程里，那里**没有 Context**。
     * 这个坑在 [SignatureGuard] 里踩过一次（用 `ActivityThread.currentApplication()`
     * 拿到 null，导致守卫拒绝一切），别改回去。
     *
     * 枚举失败时返回空集合：调用方会把 [selfPackageName] 兜底加进去，
     * 所以模块自己仍受保护 —— 不会因为枚举失败变成"名单为空 → 全部放行"。
     */
    private fun sameSignaturePackages(selfPackageName: String): List<String> = runCatching {
        val selfSignature = signatureBytesOf(selfPackageName) ?: return@runCatching emptyList()

        val flags = (
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS
            ).toLong()
        val packages = PackageManagerApis.getInstalledPackagesNoThrow(flags, USER_ID)
            ?: return@runCatching emptyList()

        packages.mapNotNull { info ->
            val pkg = info?.packageName ?: return@mapNotNull null
            if (pkg == selfPackageName) return@mapNotNull null
            val signature = signingCertificateOf(info) ?: return@mapNotNull null
            pkg.takeIf { signature.contentEquals(selfSignature) }
        }
    }.getOrElse {
        Log.w(TAG, "cannot enumerate same-signature packages", it)
        emptyList()
    }

    /** 单个包的签名证书字节（首个签名者）。 */
    private fun signatureBytesOf(packageName: String): ByteArray? = runCatching {
        val info = PackageManagerApis.getPackageInfoNoThrow(
            packageName,
            PackageManager.GET_SIGNING_CERTIFICATES.toLong(),
            USER_ID,
        ) ?: return@runCatching null
        signingCertificateOf(info)
    }.getOrNull()

    /**
     * 从 PackageInfo 里取出签名证书字节。
     *
     * API 28 起 `signatures` 被 `signingInfo` 取代，但不同 ROM 上可能只有
     * 其中一个有值 —— 所以两个都试，与 [SignatureGuard] 的做法保持一致。
     */
    private fun signingCertificateOf(info: PackageInfo): ByteArray? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.let { return it.toByteArray() }
        }
        @Suppress("DEPRECATION")
        return info.signatures?.firstOrNull()?.toByteArray()
    }

    /**
     * 把一条命令的判定目标集合取出来。
     *
     * 初始化名单（家族 + 自己 + 额外指定）**永远在内**，运行时名单只能追加 ——
     * 见 [dynamicProtected] 的说明。
     */
    private fun effectiveProtected(): Set<String> =
        if (dynamicProtected.isEmpty()) protectedPackages else protectedPackages + dynamicProtected

    // ------------------------------------------------------------ 运行时名单

    /**
     * 追加/移除一个运行时受保护包（LA 工具箱专属通道用）。
     *
     * @param protect `true` 追加；`false` 只移除**运行时追加**的那一项，
     *   初始化出来的家族名单不受影响（这正是我们不能允许"把目标摘出名单"的原因）。
     */
    fun protect(packageName: String, protect: Boolean) {
        if (packageName.isBlank()) return
        dynamicProtected = if (protect) {
            dynamicProtected + packageName
        } else {
            dynamicProtected - packageName
        }
        Log.i(TAG, "runtime protected -> $dynamicProtected")
    }

    /** 一次性替换运行时名单（进程启动时从存储恢复）。 */
    fun installDynamic(packages: Set<String>) {
        dynamicProtected = packages.filter { it.isNotBlank() }.toSet()
        Log.i(TAG, "runtime protected restored -> $dynamicProtected")
    }

    /** 当前生效的受保护包（初始化名单 + 运行时名单）。 */
    fun protectedSnapshot(): Set<String> = effectiveProtected()

    // ------------------------------------------------ 系统应用名单（按设备枚举）

    /** 系统应用包名缓存；首次用到时才枚举（避免进程启动时扫一遍包列表）。 */
    @Volatile
    private var systemPackagesCache: Set<String> = emptySet()

    /** 缓存时间戳，用于定期重建（用户可能在两次之间安装了系统应用更新）。 */
    @Volatile
    private var systemPackagesStamp: Long = 0L

    /** 缓存有效期：系统应用集合很少变，一分钟重建一次足够。 */
    private const val SYSTEM_PACKAGES_TTL_MS = 60_000L

    /**
     * 设备上的**系统应用**包名集合。
     *
     * ## 为什么必须实时枚举，不能写死
     *
     * 不同 ROM 的系统应用集合差很大（MIUI/HyperOS 有自己一大套），写死一份必然
     * 要么漏掉真正需要保护的系统应用、要么把普通应用当成系统应用误伤。
     * 所以这里用 `FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP` 从设备上现取 ——
     * 也就是"受保护方由设备自己提供"。
     *
     * ## 为什么带缓存
     *
     * `check()` 是每条命令都要走的热路径，而枚举包列表要跨进程问 PackageManager。
     * 用 60s 的 TTL：既不会每条命令都问，也不会长期用一份过期名单。
     *
     * 枚举失败时返回空集合 —— 方向是"少拦"，因为拿不到名单时把命令全拒会直接
     * 让所有应用瘫掉；而且危险命令那条规则不依赖这个名单，仍然生效。
     */
    private fun systemPackages(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - systemPackagesStamp < SYSTEM_PACKAGES_TTL_MS) return systemPackagesCache

        // flags 传 0 即可：getInstalledPackages 默认就带 applicationInfo，
        // 而我们要的正是 applicationInfo.flags 里的 FLAG_SYSTEM 位。
        val flags = 0L
        val packages = runCatching {
            PackageManagerApis.getInstalledPackagesNoThrow(flags, USER_ID)
                .asSequence()
                .filter { info ->
                    val ai = info.applicationInfo ?: return@filter false
                    (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 ||
                        (ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                }
                .mapNotNull { it.packageName }
                .toSet()
        }.getOrElse {
            Log.w(TAG, "cannot enumerate system packages", it)
            emptySet()
        }

        systemPackagesCache = packages
        systemPackagesStamp = now
        Log.i(TAG, "system packages enumerated -> ${packages.size}")
        return packages
    }

    /**
     * 「完全信任」的包名集合 —— 用户显式授权的、以及同签名家族的成员。
     *
     * ## 语义
     *
     * 命中这个集合 = **不做任何命令拦截**（豁免 [CommandPolicy.isSecurityTamper]
     * 与 [CommandPolicy.findTarget] 两道判定）。
     *
     * ## 为什么需要它（真机踩到的真实故障）
     *
     * 工具箱通过模块去开自己的无障碍服务，命令是
     * `settings put secure accessibility_enabled 1` —— 它命中了下面的
     * 「篡改安全设置」规则，调用方还明确是 `com.latools.app`：
     *
     *   W CommandGuard: Privilege Denial: 命令被拦截 ... （调用方 com.latools.app）
     *   I CommandAudit: uid=10399 | com.latools.app | BLOCKED(tamper)
     *
     * 也就是说：**自己人执行自己的功能，被自己的守卫拦掉了**。豁免集合
     * [exemptCallers] 当时只含"同签名家族 + 模块自己"，而工具箱既没被算进家族，
     * 也不在任何豁免里 —— 它只被登记成了"受保护对象"。
     *
     * 所以这里补上第三条放行来源：**用户显式「完全信任」**，
     * 并让家族成员默认进入这个集合（用户可在应用详情页单独关掉）。
     *
     * 由 [TrustedPackageStore] 从应用进程推送过来（服务端没有 Context，读不到存储）。
     */
    @Volatile
    private var trustedPackages: Set<String> = emptySet()

    /**
     * 共享文件最近一次被读取时的 lastModified。
     *
     * 与 [TrustedPackageStore] 里的路径必须一致；用来避免每条命令都重读文件
     * （拦截是热路径）。
     */
    @Volatile
    private var trustedFileStamp: Long = 0L

    /** 一次性替换「完全信任」名单（应用进程同步过来时调用）。 */
    fun installTrusted(packages: Set<String>) {
        trustedPackages = packages.filter { it.isNotBlank() }.toSet()
        Log.i(TAG, "trusted packages installed -> $trustedPackages")
    }

    /**
     * 从共享文件刷新「完全信任」名单。
     *
     * ## 为什么需要（真机故障）
     *
     * `trustedPackages` 是进程内变量，而拦截发生在**另一个进程**（uid 2000 的服务端）。
     * 应用进程 `installTrusted()` 之后，服务端那份仍然是空的 —— 于是用户点了
     * "完全信任"却照样被拦，且日志上完全看不出原因（服务端只显示"名单为空"）。
     *
     * 共享文件由 [TrustedPackageStore] 用 shell 写入（app 进程写不了 uid 2000 能读的
     * 私有目录，反过来 uid 2000 能读 `/data/local/tmp` 下的世界可读文件），
     * 这是两个进程之间最省事、不需要新增 ABI 的通道。
     *
     * ## 为什么要按 mtime 缓存
     *
     * `check()` 在每条命令上都会调，直接读文件会让每条命令多一次 IO。
     * 文件很小（几十字节），但拦截是热路径，按 mtime 判断"没变就不重读"值得。
     */
    private fun refreshTrustedFromSharedFile() {
        runCatching {
            val file = java.io.File(TrustedPackageStore.SHARED_FILE)
            if (!file.exists()) return@runCatching
            val modified = file.lastModified()
            if (modified == trustedFileStamp) return@runCatching
            trustedFileStamp = modified

            val packages = file.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
            if (packages != trustedPackages) {
                trustedPackages = packages
                Log.i(TAG, "trusted packages refreshed from shared file -> $packages")
            }
        }.onFailure { Log.w(TAG, "cannot read trusted shared file", it) }
    }

    /** 当前「完全信任」名单（供诊断/界面展示）。 */
    fun trustedSnapshot(): Set<String> = trustedPackages

    /**
     * 检查一条命令，命中则抛 [SecurityException]。
     *
     * @param cmd `Runtime.exec` 的参数数组（原样传入，不做拆分猜测）
     * @param callerUid 调用方 uid。默认取当前 Binder 事务的调用方；**异步执行路径
     *   （把命令搬到协程里）必须显式传入**，否则会读到"我们自己"，被当成自己人放行。
     */
    /** 每个 (uid, 目标包) 最近的组件禁用时间戳，用于识别“批量禁用组件”攻击。 */
    private val recentComponentDisables = ConcurrentHashMap<String, ArrayDeque<Long>>()

    private const val BATCH_WINDOW_MS = 10_000L
    private const val BATCH_COMPONENT_THRESHOLD = 5

    /**
     * 判断这条命令是否属于「同一个目标被连续禁用多个组件」的批量攻击。
     *
     * @return true = 应拦截
     */
    private fun detectBatchComponentDisable(
        uid: Int,
        caller: String?,
        cmd: Array<String>?,
        full: String,
    ): Boolean {
        if (cmd == null) return false
        val lower = full.lowercase()
        val isDisable = lower.contains("pm disable") ||
            lower.contains("disable-user") ||
            lower.contains("pm suspend") ||
            lower.contains("setcomponentenabledsetting")
        if (!isDisable) return false

        // 只认 pkg/Component 形式；包级 disable-user 不算（正常应用管理器常用）
        val targets = Regex("([A-Za-z][A-Za-z0-9_.]*)/(?:\\.[A-Za-z0-9_.$]+)")
            .findAll(full)
            .map { it.groupValues[1] }
            .filter { it.contains('.') && !it.startsWith("android.") }
            .toList()
        if (targets.isEmpty()) return false

        val now = System.currentTimeMillis()
        for (pkg in targets.distinct()) {
            val key = "$uid|$pkg"
            val dq = recentComponentDisables.getOrPut(key) { ArrayDeque() }
            synchronized(dq) {
                dq.addLast(now)
                while (dq.isNotEmpty() && now - dq.first > BATCH_WINDOW_MS) dq.removeFirst()
                if (dq.size >= BATCH_COMPONENT_THRESHOLD) {
                    Log.w(TAG, "batch disable detected caller=${caller ?: "uid=$uid"} target=$pkg count=${dq.size}")
                    return true
                }
            }
        }
        return false
    }
    @JvmOverloads
    fun check(cmd: Array<String>?, callerUid: Int = Binder.getCallingUid()) {
        if (cmd == null || cmd.isEmpty()) return
        if (!enabled) {
            /*
             * 未初始化时放行，但**必须留痕**。
             *
             * 放行是刻意的：单独用 app_process 拉起服务端排查问题时，不该因为
             * 守卫没初始化就让所有命令都失败。但静默是危险的 —— 应用进程漏了
             * init 的那段时间，症状就是"拦截一条日志都没有"，看起来像判定条件
             * 没命中，实际是守卫根本没启用。所以这里每个进程只告警一次。
             */
            if (!warnedUninitialized) {
                warnedUninitialized = true
                Log.w(
                    TAG,
                    "guard NOT initialized in this process; commands are NOT inspected here. " +
                        "expected init() in the server process and initFromApp() in the app process",
                )
            }
            return
        }

        /*
         * 把参数拼成一个字符串来判断。
         *
         * 用空格拼接是安全的：包名里不可能有空格，而我们要找的就是包名。
         * 反过来（先按空格拆再逐段比）会因为引号/转义而漏判。
         */
        val full = cmd.joinToString(" ")

        /*
         * 归因：尽力而为，查不到就如实说查不到。
         *
         * `callerUid` 默认取 `Binder.getCallingUid()`：应用直接调用时它就是真实调用方，
         * 而**经 UserService 转发**的命令（那是 uid 2000 的进程）看起来就是 shell ——
         * 模块的 UserServiceRecord 里没有记录发起包名，所以这里如实返回 null，
         * 由弹窗展示"uid=2000（无法确定具体应用）"，而不是编一个包名骗用户。
         *
         * 允许调用方显式传入 uid，是为了覆盖**异步路径**：`execAsync` 把执行放进
         * 协程后，工作线程上已经没有 Binder 事务，再取 `Binder.getCallingUid()`
         * 只会得到"我们自己"—— 那会让豁免判定把攻击者当自己人。
         */
        val uid = callerUid
        val caller = callerPackageOf(uid)

        /*
         * 入口日志。
         *
         * 它的作用是回答一个反复出现的问题："拦截到底有没有被调用到？"
         *   · 有这行、没有拒绝日志 → 守卫工作了，是**判定条件**没命中；
         *   · 完全没有这行          → 这条路径根本没经过守卫（出口接错了）。
         * 这两种情况的修法完全不同，没有这行就只能靠猜。
         * 这里把调用方包名一并打出来，是因为"是不是自己人"直接决定后面走哪条分支。
         */
        Log.i(TAG, "check caller=${caller ?: "uid=$uid"} cmd=${full.take(200)}")

        /*
         * 判定交给 [CommandPolicy]（纯函数，有单测覆盖）。
         * 本类只负责必须依赖 Android 的部分：取调用方、判断豁免、发通知、抛异常。
         *
         * 用空格拼接全部参数再交给它：包名里不可能有空格，
         * 反过来（先按空格拆再逐段比）会因为引号/转义而漏判。
         */
        /*
         * 自己人（同签名家族）与「完全信任」的应用**完全免检**，最早豁免。
         *
         * 判定逻辑搬到 [TrustPolicy]（纯函数，有单测）：这里只负责取调用方、
         * 给日志、发审计。三条放行来源见该对象的说明。
         *
         * ⚠️ 必须在下面的 `isSecurityTamper` **之前** return：
         * 那条规则不依赖包名（它按动作判），豁免放在后面就得在两处各写一遍，
         * 迟早漏一处 —— 而漏的后果正是这次的真机故障（工具箱被自己人拦下）。
         */
        if (TrustPolicy.isFullyTrusted(caller, exemptCallers, trustedPackages)) {
            val reason = if (caller != null && caller in exemptCallers) "family" else "trusted"
            Log.i(TAG, "allow $reason caller=$caller cmd=${full.take(200)}")
            CommandAudit.record("guard", uid, caller, full, "ALLOW($reason)")
            return
        }

        /*
         * 兜底：内名单可能还没被推送（服务端进程比应用进程先起，或应用刚重启）。
         *
         * 服务端进程**读不到**应用的 SharedPreferences，但 [SignatureGuard] 里有一条
         * 已经验证可用的读取路径（`ActivityThread.currentApplication()` + GrantStore），
         * 复用那一条，不再造第二套。
         *
         * 只在"内名单里没有"时才查，所以正常路径（家族/已推送的应用）不会多付这次开销；
         * 读不到时它返回 false，方向仍是保守的（继续走拦截判定），不会变成放行缺口。
         */
        if (caller != null && SignatureGuard.isTrustedPackage(caller)) {
            Log.i(TAG, "allow trusted(via grant store) caller=$caller cmd=${full.take(200)}")
            CommandAudit.record("guard", uid, caller, full, "ALLOW(trusted-store)")
            return
        }

        /*
         * 把最新名单从共享文件拉一次（见 [TrustedPackageStore]）。
         *
         * 为什么必须这样做：本对象是 Kotlin `object`，**每个进程一份**。
         * 应用进程调用 `installTrusted()` 只改了它自己那份，而真正拦截命令的
         * `Service.newProcess` 跑在 uid 2000 的服务端进程里 —— 那份 `trustedPackages`
         * 一直是空集合，于是"完全信任"对第三方应用**完全不生效**（用户报的原话：
         * "完全信任还是会拦截应用"）。共享文件是这两个进程之间唯一不需要新 ABI 的通道。
         */
        refreshTrustedFromSharedFile()

        /*
         * 受保护包只需要算一次：下面两条规则（篡改、目标匹配）都用它。
         * 原先在篡改分支里现算，现在提到前面，避免每条命令重复计算集合。
         */
        val protectedNow = effectiveProtected()

        /*
         * 这里原先还有一条「危险命令」规则（写分区 / mkfs / remount rw / rm /system /
         * setenforce，后来又扩到 pm install / dpm set-device-owner 等），**已整体移除**：
         *
         *   · 本模块的常规后端是 ADB shell(uid 2000)。root 专属的命令它根本执行不了，
         *     拦了也是白拦 —— 系统自己就会拒绝；
         *   · 而扩到 shell 真能执行的动作（装包、改设备所有者）之后，副作用是整个通道
         *     对正常工具失去价值：安装器不能装 APK、模块管理器不能装模块、应用管理器
         *     不能动应用。用户的原话："做了之后 Shell 没有用了"。
         *
         * 保留的拦截只针对**误伤面可控**的两类：
         *   1. 冻结/停用**系统应用**（见下一条，保护的是设备本身）；
         *   2. 动**我们自己的**安全状态（篡改规则）。
         */

        /*
         * 冻结/停用**系统应用**：拦。
         *
         * 保护对象是设备本身 —— 系统应用被停用可能导致系统功能异常甚至起不来。
         * 名单来自设备实时枚举（[systemPackages]），不写死：
         * 不同 ROM 的系统应用集合差很多，写死一份必然要么漏、要么误伤。
         */
        CommandPolicy.findSystemAppTarget(full, systemPackages())?.let { sysTarget ->
            val reason = "命令被拦截：不允许停用/冻结系统应用 $sysTarget" +
                "（调用方 ${caller ?: "uid=$uid"}）"
            Log.w(TAG, DENY_PREFIX + reason + " cmd=" + full.take(300))
            CommandAudit.record("guard", uid, caller, full, "BLOCKED(system-app=$sysTarget)")
            BlockedEventNotifier.notify(
                target = sysTarget, command = full, uid = uid, caller = caller,
            )
            throw SecurityException(DENY_PREFIX + reason)
        }

        /*
         * 按**意图**拦截「改我们自己人安全状态」的命令。
         *
         * 为什么不能只靠下面的 findTarget：关无障碍、改输入法这类手法**不出现我们的包名**
         * （它只是把我们的服务从列表里删掉），包名匹配永远看不见它。
         * 所以这里看动作 + 敏感设置键；**动词类额外要求点名受保护包** ——
         * 否则会把第三方 Shizuku 应用管理它自己的正常操作也拦掉（真机故障）。
         */
        /*
         * 批量禁用组件检测（2026-10）。
         *
         * 攻击样本（如「终末神明 Ultra」）的手法：拿到 Shizuku 后先枚举全部应用，
         * 再对某个安全软件逐个执行 `pm disable <pkg>/<component>`，把它的无障碍、
         * 保活、开机接收器全部关掉。命令层单条看都不违规（目标不是受保护包），
         * 但「同一个目标在 10 秒内被禁用 >= 5 个组件」是明确攻击特征。
         *
         * 只统计**带组件名**的 disable（pkg/Component）：冰箱/Scene 这类正常应用管理器
         * 通常只发一条包级 disable-user，不会命中，避免误伤。
         */
        if (detectBatchComponentDisable(uid, caller, cmd, full)) {
            Log.w(TAG, DENY_PREFIX + "batch disable blocked caller=${caller ?: "uid=$uid"} cmd=" + full.take(300))
            CommandAudit.record("guard", uid, caller, full, "BLOCKED(batch-disable)")
            BlockedEventNotifier.notify(
                target = caller ?: "uid=$uid",
                command = full,
                uid = uid,
                caller = caller,
            )
            throw SecurityException(
                DENY_PREFIX + "命令被拦截：检测到批量禁用应用组件（疑似借助 ADB 权限攻击安全软件）",
            )
        }

        if (CommandPolicy.isSecurityTamper(full, protectedNow)) {
            // 能指名道姓就指（命令里出现了受保护包名）；否则退化成"受保护家族"里的一员 ——
            // 弹窗至少要告诉用户"有人想动你们的安全设置"，而不是抛个没有对象的名词。
            val tamperTarget = effectiveProtected()
                .firstOrNull { full.lowercase().contains(it.lowercase()) }
                ?: effectiveProtected().firstOrNull()
            val tamperReason = "命令被拦截：不允许通过本模块修改受保护应用的安全设置" +
                "（权限 / 无障碍 / 后台策略 / 设备管理员）（调用方 ${caller ?: "uid=$uid"}）"
            Log.w(TAG, DENY_PREFIX + tamperReason + " cmd=" + full.take(300))
            CommandAudit.record("guard", uid, caller, full, "BLOCKED(tamper)")
            if (tamperTarget != null) {
                BlockedEventNotifier.notify(
                    target = tamperTarget, command = full, uid = uid, caller = caller,
                )
            }
            throw SecurityException(DENY_PREFIX + tamperReason)
        }

        val target = CommandPolicy.findTarget(full, effectiveProtected())
        if (target == null) {
            // 没命中受保护目标也入审计：用户要的是"每个软件在我们通道上执行了什么"，
            // 只记拦截会让很多真相（对手的试探、踩点）看不到。
            CommandAudit.record("guard", uid, caller, full, "ALLOW")
            return
        }

        val reason = "命令被拦截：不允许通过本模块对受保护应用 $target 执行强制停止/停用/卸载类操作" +
            "（调用方 ${caller ?: "uid=$uid"}）"
        Log.w(TAG, DENY_PREFIX + reason + " cmd=" + full.take(300))

        // 通知模块界面弹提示。必须在抛异常之前做 —— 抛出后这行就执行不到了。
        CommandAudit.record("guard", uid, caller, full, "BLOCKED target=$target")
        BlockedEventNotifier.notify(target = target, command = full, uid = uid, caller = caller)

        throw SecurityException(DENY_PREFIX + reason)
    }

    /**
     * 由 uid 反查包名。
     *
     * 用隐藏的 `IPackageManager`（`PackageManagerApis`）而不是 Context ——
     * 本类跑在 `app_process` 起的服务端进程里，**没有 Context**。
     * 这个坑在 [SignatureGuard] 里踩过一次（用 `ActivityThread.currentApplication()`
     * 拿到 null，导致守卫拒绝一切），别再改回去。
     *
     * uid 是 shell（2000）或 root（0）时返回 null：那说明命令是经 UserService
     * 转发的，源头应用不可知。
     */
    private fun callerPackageOf(uid: Int): String? {
        if (uid <= 0 || uid == 1000 || uid == 2000) return null
        return runCatching {
            PackageManagerApis.getPackagesForUidNoThrow(uid)?.firstOrNull()
        }.getOrNull()
    }

    /*
     * 「破坏性动词」与「包名匹配」的判定**全部搬到 [CommandPolicy] 了**。
     *
     * 搬家的理由不是分层好看，而是可验证性：留在这里就必须走 Binder / 包管理，
     * 只能靠"真机上装一个敌对应用"来回归；而那段逻辑是最需要反复回归的
     * （漏判 = 攻击者得手，误判 = 用户去关掉防护）。现在是纯函数 + 单测。
     */
}

/** user 0：模块与家族应用都只装在主用户下（与 SignatureGuard 一致）。 */
private const val USER_ID = 0
