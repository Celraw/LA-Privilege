package com.latools.privilege.server

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Process
import android.util.Log
import rikka.hidden.compat.PackageManagerApis
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.util.UserHandleCompat

/**
 * 签名白名单守卫 —— 决定**谁可以使用本模块提供的特权服务**。
 *
 * ## 规则（只有一条）
 *
 * 调用方应用的签名证书必须与**本模块自己的签名证书一致**。
 * 不相同 → 拒绝，并说明原因。
 *
 * ## 为什么用"和模块自己比"而不是写死工具箱的哈希
 *
 * 两者等价（模块与工具箱同签），但前者的维护成本低得多：
 *   · 换密钥时**不需要改任何代码** —— 重签两个 APK 即可；
 *   · 写死哈希的话，一旦换签名就会静默拒绝所有人，
 *     而且报错看不出是"密钥换了"还是"真的被攻击"，极难排查。
 *
 * ## 为什么必须在**服务端进程**里判断
 *
 * 这个类跑在 uid 2000 的服务端进程（`shizuku_server`）中，是唯一权威的判定点：
 *
 * 1. 客户端的判定不可信 —— 客户端被攻破后可以随便说自己检查过了；
 * 2. **`enforceCallingPermission()` 对 uid 2000 有短路**：
 *    ```java
 *    if (callingUid == OsUtils.getUid()) return;   // 不检查任何权限
 *    ```
 *    而 UserService 本身就是 uid 2000 的进程，所以恶意应用只要拿到一个
 *    UserService，就能用它内部的 shell 身份绕过一切权限检查。
 *    这就是为什么**闸门必须设在"谁能申请 UserService"这一层**。
 *
 * ## ⚠️ 拿 PackageManager 的正确方式（我在这里踩过坑，别再改回去）
 *
 * 服务端是 `app_process` 启动的，**没有 Context**。所以这里**必须**用
 * `rikka.hidden.compat.PackageManagerApis`（直接走隐藏的 IPackageManager），
 * **不能**用 `ActivityThread.currentApplication().packageManager`。
 *
 * 实测教训：用 `currentApplication()` 时它在服务端进程里返回 null，
 * 于是每次调用都走到"读不到签名"分支 → 按保守策略**拒绝一切** →
 * 把模块自己的 shell 通道整个堵死，表现为"设备所有者激活失败、
 * 所有特权操作都失败"。日志：
 *
 *   W SignatureGuard: Privilege Denial: 无法读取本模块的签名，为避免误放行，已拒绝本次调用
 *   W ShizukuBackend: java.lang.SecurityException: Privilege Denial: ...
 *
 * ## 已知边界（必须如实说明，不要模糊）
 *
 * 这里拦的是"通过本模块申请特权"的调用方。以下情况拦不住：
 *   · 设备上还装着**其它** Shizuku 提供方 —— 对方根本不经过本模块；
 *   · 调用方有 root。
 */
object SignatureGuard {

    private const val TAG = "SignatureGuard"

    /** 被拒绝时抛出的异常信息前缀，便于客户端识别并给出可操作提示。 */
    const val DENY_PREFIX = "Privilege Denial: "

    /**
     * 工具箱包名 —— 它的用户服务无条件放行。
     *
     * 与 `ServerConstants.TOOLBOX_APPLICATION_ID` 必须一致；
     * 这里独立写一份是为了让本对象不依赖 Shizuku 服务端的常量类
     * （便于单测直接构造，也避免循环依赖）。
     */
    private const val TOOLBOX_PACKAGE = "com.latools.app"

    /** 缓存"允许的签名"（本模块自己的）。签名在进程生命周期内不会变，缓存安全。 */
    @Volatile
    private var allowedSignature: ByteArray? = null

    @Volatile
    private var selfPackageName: String? = null

    /** 服务端进程启动时由 `ShizukuService.main` 调用注入自己的包名。 */
    fun init(packageName: String) {
        selfPackageName = packageName
        allowedSignature = null
    }

    /**
     * 判定调用方是否放行。
     *
     * @return true 放行；拒绝时抛 [SecurityException]（信息可直接展示给用户）
     */
    fun check(callingUid: Int) {
        /*
         * 服务端自己调用自己：放行。
         *
         * 这一条不能省：服务端内部（例如起进程后回调）会以自身 uid 发起调用，
         * 不放过会把模块自己的正常流程也挡死。
         *
         * ⚠️ 危险面：UserService 也是 uid 2000，同样命中这条捷径 ——
         * 所以 [checkUserServiceCaller] 必须在更早的位置用**包名**再校验一次。
         */
        if (callingUid == Process.myUid()) return

        val allowed = allowedSignature ?: loadSelfSignature()
        if (allowed == null) {
            // 读不到自己的签名属于异常状态。此时必须拒绝而不是放行 ——
            // "读不到就放行"是典型的静默降级，会让守卫在异常情况下完全失效。
            deny("无法读取本模块的签名，为避免误放行，已拒绝本次调用")
        }

        val callerPackage = packageNameForUid(callingUid)
            ?: deny("无法确定调用方身份（uid=$callingUid）")

        val callerSignature = signatureOf(callerPackage)
            ?: deny("无法读取调用方 $callerPackage 的签名")

        if (!allowed.contentEquals(callerSignature)) {
            // 日志只记包名不记哈希：哈希对排查没帮助，反而在 bug 报告里泄露指纹。
            Log.w(TAG, "deny: $callerPackage (uid=$callingUid) signature mismatch")

            /*
             * 弹窗通知 —— 覆盖"已授权但签名不符的应用直接调用模块接口"这条路
             * （例如它不创建用户服务，而是直接调 exec）。
             *
             * 与 [checkUserServiceCaller] 里那处是**两个不同的入口**，都要通知：
             * 少了任何一处，对应路径上的拦截就会静默发生、用户看不到。
             */
            BlockedEventNotifier.notify(
                target = ServerConstants.TOOLBOX_APPLICATION_ID,
                command = "尝试调用本模块的特权接口（已被签名校验拒绝）",
                uid = callingUid,
                caller = callerPackage,
            )

            deny("调用方 $callerPackage 的签名与本模块不一致。本模块只向同签名的应用提供服务。")
        }

        Log.i(TAG, "allow: $callerPackage (uid=$callingUid)")
    }

    /**
     * UserService 专用校验 —— 比 [check] 更严一层。
     *
     * ## 这里的规则（B 方案 + 用户单独授权）
     *
     * ```
     * 1. 服务包名 == 模块自己      → 放行（模块的 shell 后端靠它）
     * 2. 服务包名 == 工具箱        → 放行（自己的应用）
     * 3. 该应用被用户标记「完全信任」→ 放行（见 GrantStore.trusted）
     * 4. 其它                       → 拒绝 + 弹窗
     * ```
     *
     * ## 为什么默认拒绝这项能力
     *
     * 用户服务会把**该应用自己的代码**加载进 uid 2000 的进程。之后它在那个
     * 进程里执行什么，模块**完全看不见** —— 这是实测结论，不是推测：
     *
     *   攻击测试件（同签名）→ 用户服务创建成功
     *   → 它在进程内执行 `am force-stop com.latools.app`
     *   → 命令执行成功（code=0），而模块的命令拦截**一条日志都没有**
     *
     * 也就是说：一旦放行这一项，[CommandGuard] 提供的所有命令拦截对该应用
     * 都失效。所以它不能是默认能力，只能由用户在应用详情页**逐个**开启。
     *
     * ## 为什么用户仍需要这个开关
     *
     * 有些应用（文件管理器、应用管理工具）的实现方式就是自建 shell 服务，
     * 不给这条能力它们完全没法工作。总开关一刀切会让这些应用彻底不可用，
     * 所以留一条**由用户显式承担风险**的路：知道自己在信任什么，才点下去。
     *
     * 其余应用仍然可以正常使用模块 —— 只是必须走 `IPrivilegeService.exec()`，
     * 那条路上命令经过模块，能审计、能拦截。
     */
    fun checkUserServiceCaller(callingUid: Int, servicePackage: String) {
        check(callingUid)

        val self = selfPackageName
        if (servicePackage == self) return

        // 工具箱：自己的应用，直接放行（它正是靠这条通道工作的）。
        if (servicePackage == TOOLBOX_PACKAGE) return

        /*
         * 用户为该应用单独开启的「完全信任」。
         *
         * 读的是应用进程写的存储 —— 服务端和模块同属一个 APK、同一个
         * Linux 用户下的两个进程，SharedPreferences 是同一份文件。
         *
         * 用 servicePackage 而不是 callingUid 查：调用方可能通过中间进程转发，
         * 真正要被加载代码的是 servicePackage 那个应用。
         */
        if (isTrustedByUser(servicePackage)) {
            Log.i(TAG, "allow user service for $servicePackage: user marked it fully trusted")
            return
        }

        Log.w(TAG, "deny user service for $servicePackage (uid=$callingUid): not fully trusted")

        /*
         * 弹窗通知 —— 这是"应用想自建 shell 服务但没被信任"的那一刻。
         * 放在 deny() 之前，deny 抛异常后就执行不到了。
         */
        BlockedEventNotifier.notify(
            target = ServerConstants.TOOLBOX_APPLICATION_ID,
            command = "尝试自建 shell 用户服务（未获「完全信任」授权，已拒绝）",
            uid = callingUid,
            caller = servicePackage,
        )

        deny(
            "拒绝为 $servicePackage 启动用户服务：本模块默认不允许应用自建 shell 服务。" +
                "如确需使用，请在模块的「授权应用」里为该应用开启「完全信任」。"
        )
    }

    /**
     * 查询该应用是否被用户标记为「完全信任」。
     *
     * 服务端进程**没有 Context**，但 GrantStore 需要一个 Context 才能拿到
     * SharedPreferences 目录。这里用 `ActivityThread.currentApplication()`
     * （相对于 Context 缺失的常规解法，ShizukuService 在 attachApplication 时
     * 已经绑过应用对象，所以通常能拿到）。
     *
     * ⚠️ 拿不到时返回 **false**（保守）：读不到信任状态就不能放行 ——
     * 这类"读不到就拒绝"的方向是对的，反过来会变成一个静默的提权缺口。
     * 注意与 SignatureGuard 里那次踩坑区分：那里的 bug 是**用错了获取
     * PackageManager 的方式**导致永远读不到、进而拒绝一切；这里拿不到
     * 只影响"完全信任"这一个开关，其余放行路径（模块自己 / 工具箱）不受影响。
     */
    private fun isTrustedByUser(packageName: String): Boolean = isTrustedPackage(packageName)

    /**
     * 某个包是否被用户标记为「完全信任」。
     *
     * 公开给 [CommandGuard] 复用：**服务端进程读 GrantStore 的路径只应该有这一条**。
     * 两处各写一份（一处用 ActivityThread、一处用别的取 Context 的办法）迟早漂移，
     * 而漂移的症状是"自建服务放行了、命令还是被拦"，极难排查。
     *
     * 仍然遵守同样的保守方向：读不到 → false。这里读不到只影响"用户手动信任
     * 的第三方应用"这一条路径；同签名家族与工具箱不受影响（它们在 exempt 名单里）。
     */
    fun isTrustedPackage(packageName: String): Boolean = runCatching {
        val app = Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? android.app.Application
            ?: return@runCatching false

        val uid = PackageManagerApis.getPackageUid(packageName, 0L, 0)
        if (uid <= 0) return@runCatching false

        com.latools.privilege.grant.GrantStore(app).isTrusted(uid)
    }.getOrDefault(false)

    // ---------------------------------------------------------------- 内部

    private fun deny(reason: String): Nothing {
        Log.w(TAG, DENY_PREFIX + reason)
        throw SecurityException(DENY_PREFIX + reason)
    }

    /** 本模块自身的签名（首个签名者的证书字节）。 */
    private fun loadSelfSignature(): ByteArray? {
        val pkg = selfPackageName ?: return null
        return signatureOf(pkg)?.also { allowedSignature = it }
    }

    /**
     * 读某个包的签名证书字节（首个签名者）。读不到返回 null。
     *
     * 走 `PackageManagerApis`（隐藏 IPackageManager），**不用 Context** ——
     * 服务端进程没有 Context，见类注释里的踩坑记录。
     */
    private fun signatureOf(packageName: String): ByteArray? = runCatching {
        val info: PackageInfo = PackageManagerApis.getPackageInfoNoThrow(
            packageName,
            SIGNATURE_FLAGS.toLong(),
            0, // user 0：模块与工具箱都只装在主用户下
        ) ?: return@runCatching null

        firstSignerBytes(info)
    }.getOrNull()

    /**
     * 取首个签名者的证书字节。
     *
     * API 28+ 用 `signingInfo`（对应 `GET_SIGNING_CERTIFICATES`），
     * 老版本回退到已废弃的 `signatures`（对应 `GET_SIGNATURES`）。
     * 两条路都保留是有意的：minSdk 是 31，理论上只需要前者，
     * 但部分 ROM 在 `signingInfo` 上返回 null，回退一次能少一类"读不到签名"的误拒。
     */
    private fun firstSignerBytes(info: PackageInfo): ByteArray? {
        val fromSigningInfo = info.signingInfo
            ?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
            ?.firstOrNull()
            ?.toByteArray()
        if (fromSigningInfo != null) return fromSigningInfo

        @Suppress("DEPRECATION")
        return info.signatures?.firstOrNull()?.toByteArray()
    }

    /** 由 uid 反查包名。用隐藏 API，不依赖 Context。 */
    private fun packageNameForUid(uid: Int): String? = runCatching {
        PackageManagerApis.getPackagesForUidNoThrow(uid)?.firstOrNull()
    }.getOrNull()

    /** 避免与其它文件里的同名常量混淆，集中定义签名查询用的 flag。 */
    private val SIGNATURE_FLAGS: Int = PackageManager.GET_SIGNING_CERTIFICATES
}
