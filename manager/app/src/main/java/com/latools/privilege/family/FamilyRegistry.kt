package com.latools.privilege.family

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.security.MessageDigest

/**
 * 同签名家族注册表 —— "我们自己人"的**唯一定义**。
 *
 * ## 为什么用签名而不是包名清单
 *
 * 家族成员会变（工具箱换包名、加新的自家应用），而"同签名"这个条件本身稳定且
 * **不可伪造**：攻击者拿不到我们的私钥，就永远进不了这个集合。写死包名清单的话，
 * 每加一个自家应用都要改代码、重编译，且容易漏（漏掉的后果是"自己人被当外人，
 * 拿不到默认高权限"，或者更糟——"自己人"没被纳入保护名单，可以被别的应用强停）。
 *
 * ## 它与服务端那两个守卫的关系
 *
 * 服务端进程（uid 2000，`app_process`）里有一份等价的实现
 * （`CommandGuard.sameSignaturePackages` / `SignatureGuard`），因为那里**没有 Context**，
 * 只能用隐藏的 `IPackageManager`。本类跑在**应用进程**，用公开 API 即可。
 * 两边的判定必须一致 —— 这就是为什么这里也取"全部签名者排序后拼接"的同一套算法
 * （与 `GrantStore.signingCertificateSha256` 保持一致），不要单独发明第三种写法。
 *
 * ## 已知边界
 *
 * 只统计**主用户（user 0）已安装**的包。应用分身 / 手机分身里的副本 uid 不同、
 * 签名相同，它们属于"同一个应用的不同实例"，当前按"不在家族"处理（保守）。
 */
object FamilyRegistry {

    private const val TAG = "FamilyRegistry"

    /**
     * 缓存：签名在进程生命周期内不会变，但**包集合会变**（安装/卸载/更新），
     * 所以这里缓存的是"上一次枚举的结果"，由 [invalidate] 主动失效
     * （应用启动、设置页开关、包变更广播时调用）。
     */
    @Volatile
    private var cachedFamily: Set<String>? = null

    @Volatile
    private var cachedUids: Map<String, Int> = emptyMap()

    /** 本应用自己的签名指纹（全部签名者排序拼接）。 */
    fun selfSigner(context: Context): String? = signerOf(context, context.packageName)

    /**
     * 所有与本应用同签名的已安装包（**包含本应用自己**）。
     *
     * 返回空集合只可能发生在"读不到自己的签名"这种异常状态；调用方应当把空集合
     * 当成"只有本应用自己"，而不是"所有人都是家族"——方向必须朝保守的一侧。
     */
    fun packages(context: Context, forceRefresh: Boolean = false): Set<String> {
        cachedFamily?.let { if (!forceRefresh) return it }

        val self = context.packageName
        val selfSigner = selfSigner(context)
        if (selfSigner == null) {
            Log.w(TAG, "cannot read our own signature; treating only self as family")
            return setOf(self).also { cachedFamily = it }
        }

        val installed = runCatching { allPackages(context) }.getOrElse {
            Log.w(TAG, "cannot enumerate installed packages", it)
            return setOf(self).also { cachedFamily = it }
        }

        val family = mutableSetOf(self)
        val uids = mutableMapOf<String, Int>()
        for (info in installed) {
            val pkg = info.packageName
            val signer = signerOf(context, pkg) ?: continue
            if (signer != selfSigner) continue
            family += pkg
            info.applicationInfo?.uid?.let { uid -> uids[pkg] = uid }
        }

        Log.i(TAG, "family=${family.size} members=$family")
        cachedFamily = family
        cachedUids = uids
        return family
    }

    /** 家族成员（不含本应用自己）—— 需要给它们发默认授权时用这个。 */
    fun members(context: Context, forceRefresh: Boolean = false): Set<String> =
        packages(context, forceRefresh) - context.packageName

    /** 家族成员 → uid。枚举失败时返回空表（调用方据此保持保守）。 */
    fun memberUids(context: Context, forceRefresh: Boolean = false): Map<String, Int> {
        packages(context, forceRefresh)
        return cachedUids.toMap()
    }

    fun isFamily(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packages(context).contains(packageName)
    }

    /** 该 uid 是否属于家族（可能一个 uid 有多个包）。 */
    fun isFamilyUid(context: Context, uid: Int): Boolean {
        val packages = runCatching {
            context.packageManager.getPackagesForUid(uid)
        }.getOrNull().orEmpty()
        if (packages.isEmpty()) return false
        val family = packages(context)
        return packages.any { it in family }
    }

    /** 让下一次查询重新枚举（安装/卸载/签名相关变更后调用）。 */
    fun invalidate() {
        cachedFamily = null
        cachedUids = emptyMap()
    }

    // ---------------------------------------------------------------- 内部

    private fun allPackages(context: Context): List<android.content.pm.PackageInfo> {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
    }

    /**
     * 某个包的签名指纹：**全部签名者**（`apkContentsSigners`）各自 SHA-256，
     * 字典序排序后用 `:` 拼接。
     *
     * 排序是为了让"同一个 APK 重签名后证书顺序变化"不会造成指纹漂移；
     * 与 `GrantStore.signingCertificateSha256` 是同一套算法（那边没处理多签名者，
     * 本类补齐，两边对单签名包的结果完全一致）。
     */
    private fun signerOf(context: Context, packageName: String): String? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }

        val signatures = info.signingInfo?.apkContentsSigners
            ?: @Suppress("DEPRECATION") info.signatures
            ?: return@runCatching null
        if (signatures.isEmpty()) return@runCatching null

        signatures
            .map { signature ->
                MessageDigest.getInstance("SHA-256")
                    .digest(signature.toByteArray())
                    .joinToString("") { byte -> "%02x".format(byte) }
            }
            .sorted()
            .joinToString(":")
    }.getOrNull()
}
