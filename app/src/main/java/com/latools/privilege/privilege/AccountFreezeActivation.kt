package com.latools.privilege.privilege

import android.accounts.AccountManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.latools.privilege.privilegeApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 实验性「激活前临时冻结有账户的应用」。
 *
 * 背景：部分 ROM 的 `dpm set-device-owner` 会因为账户数据库里还有账户而拒绝。
 * 用户实测：用 Shizuku 先 `pm disable-user` 掉持有账户的应用，再执行
 * `dpm set-device-owner`，可以通过；激活完再 `pm enable` 恢复。
 *
 * 本类只负责扫描、冻结、恢复；激活本身仍由 [DeviceOwnerManager.activate] 执行。
 * 全部命令走当前已激活的 Shizuku shell 后端。
 *
 * 注意：冻结不会删除 AccountManager 里的账户记录，所以这是**厂商 ROM 行为差异**
 * 下的实验性兜底，不保证所有设备都能成功；调用方必须让用户二次确认，并负责
 * 在 finally 里恢复。
 */
object AccountFreezeActivation {

    private const val TAG = "AccountFreezeActivation"

    /**
     * 第三方 Shizuku 兜底后端只创建一次。
     * 之前每执行一条命令都 new 一个 ShizukuBackend，会反复 bindUserService，
     * 冻结十几个包时延迟被成倍放大。
     */
    private val fallbackShizuku: ShizukuBackend? by lazy {
        runCatching { ShizukuBackend(privilegeApp) }.getOrNull()
    }

    data class Report(
        val frozen: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        val error: String? = null,
    ) {
        fun summary(): String = buildString {
            append("冻结 ${frozen.size} 个账户应用")
            if (skipped.isNotEmpty()) append("，跳过 ${skipped.size} 个")
            if (error != null) append("：$error")
        }
    }

    /**
     * 扫描持有账户的包并临时停用。
     *
     * 只冻结「确实能映射到已安装包」的账户应用；系统关键组件（设置/电话/系统UI/
     * 桌面/输入法/本模块/Shizuku/Dhizuku）不冻结，避免激活失败后设备不可用。
     */
    suspend fun freezeAccountApps(context: Context): Report = withContext(Dispatchers.IO) {
        runCatching {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val packages = discoverAccountPackages(context)
            if (packages.isEmpty()) return@runCatching Report(error = "未发现可映射的账户应用")
            val skipped = packages.filter { isProtected(it, context.packageName) }.toMutableList()
            val targets = packages.filterNot { isProtected(it, context.packageName) }
            if (targets.isEmpty()) {
                return@runCatching Report(skipped = skipped, error = "账户应用都是系统关键组件，已跳过")
            }

            /*
             * 一条 shell 里连续执行，而不是每个包一次 Binder IPC。
             *
             * 之前每个包一次 exec + 一次 Shizuku 往返，10~20 个账户应用就要等十几秒；
             * 批量后只有一次进程启动/一次 IPC。pm disable-user 在同一个 shell 里
             * 按顺序执行，失败也会继续下一条。
             */
            val command = targets.joinToString("; ") { "pm disable-user --user 0 $it" }
            val result = exec(command)
            val frozen = if (result.isSuccess) targets else {
                // 批量命令整体失败时退回逐个执行，至少知道哪些成功。
                targets.filter { pkg -> exec("pm disable-user --user 0 $pkg").isSuccess }
            }
            if (frozen.isNotEmpty()) {
                // 让 AccountManager/系统有一点时间观察到停用状态，再跑 dpm。
                kotlinx.coroutines.delay(700)
            }
            Log.i(
                TAG,
                "freeze took ${android.os.SystemClock.elapsedRealtime() - startedAt}ms " +
                    "frozen=$frozen skipped=$skipped",
            )
            Report(frozen = frozen, skipped = skipped)
        }.getOrElse { Report(error = it.message ?: it.javaClass.simpleName) }
    }

    /** 恢复所有临时冻结的包；必须在 finally 里调用。 */
    suspend fun unfreeze(packages: List<String>): Report = withContext(Dispatchers.IO) {
        if (packages.isEmpty()) return@withContext Report()
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val command = packages.joinToString("; ") { "pm enable --user 0 $it" }
        val batch = runCatching { exec(command) }.getOrNull()
        val restored: List<String>
        val failed: List<String>
        if (batch?.isSuccess == true) {
            restored = packages
            failed = emptyList()
        } else {
            // 批量恢复失败时逐个重试，避免有应用留在停用状态。
            val ok = mutableListOf<String>()
            val bad = mutableListOf<String>()
            for (pkg in packages) {
                if (runCatching { exec("pm enable --user 0 $pkg").isSuccess }.getOrDefault(false)) {
                    ok += pkg
                } else {
                    bad += pkg
                }
            }
            restored = ok
            failed = bad
        }
        Log.i(
            TAG,
            "unfreeze took ${android.os.SystemClock.elapsedRealtime() - startedAt}ms " +
                "restored=$restored failed=$failed",
        )
        Report(frozen = restored, skipped = failed, error = if (failed.isEmpty()) null else "部分应用恢复失败")
    }

    private fun discoverAccountPackages(context: Context): Set<String> {
        val installed = installedPackages(context)
        val packages = linkedSetOf<String>()

        // 路径 1：AccountManager（有 GET_ACCOUNTS 时最准确）
        runCatching {
            val am = context.getSystemService(Context.ACCOUNT_SERVICE) as? AccountManager ?: return@runCatching
            for (desc in am.authenticatorTypes.orEmpty()) {
                val count = runCatching { am.getAccountsByType(desc.type).size }.getOrDefault(0)
                if (count > 0) packages += desc.packageName
            }
        }

        // 路径 2：dumpsys account 的 type=...（不需要运行时权限；按账户类型映射包名）
        if (packages.isEmpty()) {
            runCatching {
                val dump = exec("dumpsys account").stdoutText
                val types = Regex("type=([A-Za-z0-9_.]+)").findAll(dump)
                    .mapNotNull { it.groupValues.getOrNull(1) }
                    .toSet()
                for (type in types) {
                    resolveType(type, installed)?.let { packages += it }
                }
            }
        }
        return packages.filter { it in installed }.toSet().also {
            Log.i(TAG, "discoverAccountPackages: ${packages.size} raw, ${it.size} mapped -> $it")
        }
    }

    private fun installedPackages(context: Context): Map<String, ApplicationInfo> {
        val pm = context.packageManager
        val list = if (android.os.Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        return list.mapNotNull { pkg ->
            pkg.applicationInfo?.let { pkg.packageName to it }
        }.toMap()
    }

    /**
     * 账户类型 → 包名。
     *
     * 多数账户类型就是包名（com.whatsapp / com.tencent.mm）；Google 等少数用短类型，
     * 这里做已知映射，再退到"最长已安装包前缀"匹配。
     */
    private fun resolveType(type: String, installed: Map<String, ApplicationInfo>): String? {
        val known = mapOf(
            "com.google" to "com.google.android.gms",
            "com.google.android" to "com.google.android.gms",
            "com.android.exchange" to "com.google.android.gm",
        )
        known[type]?.takeIf { it in installed }?.let { return it }
        if (type in installed) return type
        /*
         * 两个方向都要试：
         *   type 是包的父前缀：com.google → com.google.android.gms（短类型）
         *   包是 type 的父前缀：com.foo.account → com.foo（少见）
         * 短类型优先选最短的已安装包，避免把 com.google.android.gms 误投到
         * 另一个更长的 Google 组件。
         */
        installed.keys
            .filter { it == type || it.startsWith("$type.") }
            .minByOrNull { it.length }
            ?.let { return it }
        return installed.keys
            .filter { type == it || type.startsWith("$it.") }
            .maxByOrNull { it.length }
    }

    /**
     * 先走模块自己的特权后端；失败时再走第三方 Shizuku 客户端。
     *
     * 这样即使用户没有把本模块激活成 Shizuku 服务端，只要原版 Shizuku /
     * 兼容客户端还在运行并授权了本模块，冻结/账户查询仍能执行。
     */
    private fun exec(command: String): ShellResult {
        val primary = PrivilegeManager.exec(command)
        if (primary.isSuccess) return primary
        return runCatching { fallbackShizuku?.exec(command) }.getOrNull()
            ?.takeIf { it.isSuccess }
            ?: primary
    }

    private fun isProtected(pkg: String, self: String): Boolean = pkg == self ||
        pkg == "com.latools.app" ||
        pkg == "moe.shizuku.privileged.api" ||
        pkg == "com.rosan.dhizuku" ||
        pkg == "android" ||
        pkg.startsWith("com.android.systemui") ||
        pkg.startsWith("com.android.settings") ||
        pkg.startsWith("com.android.phone") ||
        pkg.startsWith("com.android.server.telecom") ||
        pkg.contains("launcher", ignoreCase = true) ||
        pkg.contains("inputmethod", ignoreCase = true) ||
        pkg.startsWith("com.android.inputmethod")
}
