package com.latools.privilege.grant

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.latools.privilege.privilege.PrivilegeBackend
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** One app that is allowed to borrow this module's privilege. */
data class GrantRecord(
    val uid: Int,
    val packageName: String,
    val label: String,
    val grantedAt: Long,
    val lastUsedAt: Long = 0L,
    /** SHA-256 of the package signing certificate at the time of approval. */
    val signerSha256: String = "",
    /**
     * The backends this app may borrow.
     *
     * Shizuku and Dhizuku are granted independently, so an app that only
     * declares one of them can only ever hold that one.
     */
    val backends: Set<PrivilegeBackend> = emptySet(),
    /** Explicit user block; unlike revocation, this suppresses future prompts. */
    val blocked: Boolean = false,
    /**
     * 「完全信任此软件」—— 用户单独为这个应用开的开关。
     *
     * ## 它解锁的是什么，为什么需要单独开
     *
     * 授权（[backends]）只给"让模块替你执行命令"的能力：命令经过模块，
     * 模块能审计、能拦截。
     *
     * 而"自建 shell 服务"（Shizuku 的 `bindUserService`）是另一回事：模块会把
     * **该应用自己的代码**加载进 uid 2000 的进程，之后它在那个进程里执行什么
     * 命令，模块**完全看不见** —— 实测确认过：应用在用户服务里执行
     * `am force-stop com.latools.app` 能成功，而模块的命令拦截一条日志都没有。
     *
     * 所以这个能力默认**关闭**，只能由用户在应用详情页手动开启，且必须是
     * 明确知道自己在信任什么的前提下。开启后该应用就绕过了模块能提供的一切
     * 命令拦截 —— 这是用户自己的选择，但绝非默认。
     *
     * ⚠️ 判定在服务端进程（uid 2000）里做，那里读的就是这份存储。
     */
    val trusted: Boolean = false,
    /**
     * 这条记录是「同签名家族默认高权限」策略给的，而不是用户手动批准的。
     *
     * 关闭家族开关时**只撤这类记录**，用户明确点过的授权保持不动 ——
     * 否则"关掉家族默认"会顺手把用户辛苦批的那几个应用也一起废掉。
     */
    val autoGranted: Boolean = false,
)

/**
 * Persisted list of apps the user has authorised to use the central privilege
 * service.
 *
 * Keys are uids because that is what [android.os.Binder.getCallingUid] gives us
 * when another app binds to the exported service; which backends each record
 * may use is tracked per record.
 */
class GrantStore(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 解析缓存：`all()` 原来每次调用都 `JSONArray(raw)` 一遍，并对每条记录做
     * PackageManager + 签名 SHA-256 校验。应用列表为每个应用调用 3~4 次
     * `isGranted/isBlocked/grantedApps`，400 个应用就是上千次 JSON 解析与签名计算 ——
     * 这是授权页/首页“有点卡”的主要来源。
     *
     * 缓存放在 companion：调用方经常每次 `new GrantStore(context)`，实例级缓存无效。
     * raw 字符串同时作为版本号，持久化时同步刷新；同一进程内立即失效。
     */
    fun all(): List<GrantRecord> {
        val raw = prefs.getString(KEY_GRANTS, null) ?: return emptyList()
        synchronized(cacheLock) {
            if (raw == cachedRaw && cachedRecords != null &&
                SystemClock.elapsedRealtime() - cachedAt < CACHE_TTL_MS
            ) {
                return cachedRecords!!
            }
        }
        val records = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val record = GrantRecord(
                    uid = obj.optInt("uid", -1),
                    packageName = obj.optString("packageName"),
                    label = obj.optString("label"),
                    grantedAt = obj.optLong("grantedAt", 0L),
                    lastUsedAt = obj.optLong("lastUsedAt", 0L),
                    signerSha256 = obj.optString("signerSha256"),
                    backends = readBackends(obj),
                    blocked = obj.optBoolean("blocked", false),
                    trusted = obj.optBoolean("trusted", false),
                    autoGranted = obj.optBoolean("autoGranted", false),
                )
                record.takeIf(::isCurrentIdentity)
            }
        }.getOrDefault(emptyList())
        synchronized(cacheLock) {
            cachedRaw = raw
            cachedRecords = records
            cachedAt = SystemClock.elapsedRealtime()
        }
        return records
    }

    fun find(uid: Int): GrantRecord? = all().firstOrNull { it.uid == uid }

    fun isGranted(uid: Int, backend: PrivilegeBackend): Boolean =
        all().any { it.uid == uid && backend in it.backends }

    /**
     * 该应用是否被用户标记为「完全信任」。
     *
     * 调用方是服务端进程里的签名守卫：只有这里返回 true，
     * 才允许该应用创建自己的 shell 用户服务（见 SignatureGuard.checkUserServiceCaller）。
     */
    fun isTrusted(uid: Int): Boolean = all().any { it.uid == uid && it.trusted }

    /** Any backend at all — used by the list to flag an app as authorised. */
    fun isGranted(uid: Int): Boolean = all().any { it.uid == uid && it.backends.isNotEmpty() }

    fun isBlocked(uid: Int): Boolean = all().any { it.uid == uid && it.blocked }

    /**
     * Grants [backend] to [uid] while keeping whatever it already held, so
     * enabling Shizuku never silently revokes Dhizuku.
     */
    fun grant(
        uid: Int,
        packageName: String,
        label: String,
        backend: PrivilegeBackend,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val existing = find(uid)
        val signerSha256 = signingCertificateSha256(packageName)
            ?: return false
        val records = all().filterNot { it.uid == uid }.toMutableList()
        records += GrantRecord(
            uid = uid,
            packageName = packageName.ifBlank { existing?.packageName.orEmpty() },
            label = label.ifBlank { existing?.label.orEmpty() },
            grantedAt = existing?.grantedAt ?: now,
            lastUsedAt = existing?.lastUsedAt ?: 0L,
            signerSha256 = signerSha256,
            backends = (existing?.backends ?: emptySet()) + backend,
            blocked = false,
            // 显式批准：即使家族开关后面被关掉，这条记录也不该被撤销。
            autoGranted = false,
            trusted = existing?.trusted ?: false,
        )
        persist(records)
        return true
    }

    /**
     * 家族策略专用：给同签名成员写「默认高权限」记录，并标记为 [GrantRecord.autoGranted]。
     *
     * 与 [grant] 有三处不同，都是有意为之：
     *   · **只增不减** —— 不会撤销用户已经点过的授权；
     *   · 已经存在的**显式**记录保持 `autoGranted = false`，
     *     避免"策略反过来接管了用户的决定"（否则关掉开关会把用户的手动授权一起撤掉）；
     *   · **默认 `trusted = true`** —— 同签名 = 我们自己发布的代码，
     *     按产品约定默认给「完全信任」（模块不对它的命令做任何拦截）。
     *
     * ## 为什么"默认信任"也要尊重用户已做的选择
     *
     * 只在记录**不存在**时给 true；已经存在的记录沿用它的 `trusted`
     * （`existing?.trusted ?: true`）。这样用户手动关掉某个家族应用的开关之后，
     * 后续每次同步都不会把它又掰回去 —— 那会变成一个关不掉的开关。
     *
     * @return true 表示记录发生了变化（新增，或后端集合扩大）
     */
    fun grantFamily(
        uid: Int,
        packageName: String,
        label: String,
        backends: Set<PrivilegeBackend>,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        if (backends.isEmpty()) return false
        val existing = find(uid)
        val wanted = (existing?.backends ?: emptySet()) + backends
        /*
         * 后端集合已经一致就什么都不用做 —— 包括"这条是用户显式批准的"那种情况：
         * 我们**永远不会**把显式记录改写成 autoGranted，所以此时确实无事可做。
         * 返回 false 而不是 true，是因为调用方用返回值统计"本次改了几条"，
         * 报个假的变更数会让日志（以及后面的诊断）失去意义。
         */
        if (existing != null && wanted == existing.backends) return false

        val signerSha256 = existing?.signerSha256
            ?: signingCertificateSha256(packageName)
            ?: return false
        val records = all().filterNot { it.uid == uid }.toMutableList()
        records += GrantRecord(
            uid = uid,
            packageName = packageName.ifBlank { existing?.packageName.orEmpty() },
            label = label.ifBlank { existing?.label.orEmpty() },
            grantedAt = existing?.grantedAt ?: now,
            lastUsedAt = existing?.lastUsedAt ?: 0L,
            signerSha256 = signerSha256,
            backends = wanted,
            blocked = false,
            // 新记录默认完全信任；已有记录尊重用户当前的选择。
            trusted = existing?.trusted ?: true,
            autoGranted = existing?.autoGranted ?: true,
        )
        persist(records)
        return true
    }

    /**
     * 撤销「家族策略给的」授权记录。
     *
     * @return true 表示确实有一条策略记录被撤销（调用方据此决定要不要回收服务端记录）；
     *         用户显式批准的记录返回 false 且**保持不动**。
     */
    fun revokeAutoGranted(uid: Int): Boolean {
        val existing = find(uid) ?: return false
        if (!existing.autoGranted) return false
        persist(all().filterNot { it.uid == uid })
        return true
    }

    /** Revokes [backend]; the record disappears once it holds no backend. */
    fun revoke(uid: Int, backend: PrivilegeBackend) {
        val existing = find(uid) ?: return
        val remaining = existing.backends - backend
        val records = all().filterNot { it.uid == uid }.toMutableList()
        if (remaining.isNotEmpty() || existing.blocked) {
            records += existing.copy(backends = remaining)
        }
        persist(records)
    }

    /**
     * 切换「完全信任此软件」。
     *
     * ## 为什么修改已有记录而不是新建
     *
     * 这个开关只对**已经授权过**的应用有意义（没授权的应用连 exec 都用不了，
     * 更谈不上自建 shell 服务）。所以要求记录已经存在，避免凭空造出一条
     * "未授权但被信任"的矛盾状态。
     *
     * @return false 表示该应用还没有授权记录，或签名已失效
     */
    fun setTrusted(uid: Int, trusted: Boolean): Boolean {
        val existing = find(uid) ?: return false
        val records = all().filterNot { it.uid == uid }.toMutableList()
        records += existing.copy(trusted = trusted)
        persist(records)
        return true
    }

    fun setBlocked(
        uid: Int,
        packageName: String,
        label: String,
        blocked: Boolean,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val existing = find(uid)
        val signerSha256 = signingCertificateSha256(packageName) ?: return false
        val records = all().filterNot { it.uid == uid }.toMutableList()
        val updated = GrantRecord(
            uid = uid,
            packageName = packageName,
            label = label,
            grantedAt = existing?.grantedAt ?: now,
            lastUsedAt = existing?.lastUsedAt ?: 0L,
            signerSha256 = signerSha256,
            backends = if (blocked) emptySet() else existing?.backends.orEmpty(),
            blocked = blocked,
            // 这两个字段必须显式带过来：setBlocked 是重建记录，
            // 漏掉就等于"屏蔽一下再解除，信任状态和家族来源标记被静默清空"。
            trusted = existing?.trusted ?: false,
            autoGranted = existing?.autoGranted ?: false,
        )
        if (updated.backends.isNotEmpty() || updated.blocked) records += updated
        persist(records)
        return true
    }

    /** Drops the record entirely. */
    fun revokeAll(uid: Int) {
        persist(all().filterNot { it.uid == uid })
    }

    fun touch(uid: Int, now: Long = System.currentTimeMillis()) {
        val records = all().map { if (it.uid == uid) it.copy(lastUsedAt = now) else it }
        persist(records)
    }

    fun clear() {
        prefs.edit().remove(KEY_GRANTS).apply()
        synchronized(cacheLock) {
            cachedRaw = null
            cachedRecords = null
        }
    }

    /** Resolve a label for a uid, used when recording a fresh grant. */
    fun describe(uid: Int): Pair<String, String> {
        val pm = context.packageManager
        val packages = pm.getPackagesForUid(uid).orEmpty()
        val pkg = packages.firstOrNull().orEmpty()
        if (pkg.isEmpty()) return "" to "uid $uid"
        val label = runCatching {
            // ApplicationInfoFlags is API 33+, while we support API 31+.
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
        return pkg to label
    }

    private fun readBackends(obj: JSONObject): Set<PrivilegeBackend> {
        val array = obj.optJSONArray("backends") ?: return emptySet()
        return buildSet {
            for (index in 0 until array.length()) {
                val backend = PrivilegeBackend.fromId(array.optString(index))
                if (backend != PrivilegeBackend.NONE) add(backend)
            }
        }
    }

    private fun persist(records: List<GrantRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(
                JSONObject().apply {
                    put("uid", record.uid)
                    put("packageName", record.packageName)
                    put("label", record.label)
                    put("grantedAt", record.grantedAt)
                    put("lastUsedAt", record.lastUsedAt)
                    put("signerSha256", record.signerSha256)
                    put("blocked", record.blocked)
                    put("trusted", record.trusted)
                    put("autoGranted", record.autoGranted)
                    put(
                        "backends",
                        JSONArray().apply { record.backends.forEach { put(it.id) } },
                    )
                }
            )
        }
        val text = array.toString()
        prefs.edit().putString(KEY_GRANTS, text).apply()
        synchronized(cacheLock) {
            cachedRaw = text
            cachedRecords = records
            cachedAt = SystemClock.elapsedRealtime()
        }
    }

    /** Reject restored, stale or UID-reused grants before they reach a caller. */
    private fun isCurrentIdentity(record: GrantRecord): Boolean {
        if (record.uid < 0 || record.packageName.isBlank() || record.signerSha256.isBlank()) return false
        val info = runCatching { context.packageManager.getApplicationInfo(record.packageName, 0) }
            .getOrNull() ?: return false
        if (info.uid != record.uid) return false
        return signingCertificateSha256(record.packageName) == record.signerSha256
    }

    private fun signingCertificateSha256(packageName: String): String? = runCatching {
        val pm = context.packageManager
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val signatures = packageInfo.signingInfo?.apkContentsSigners.orEmpty()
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

    private companion object {
        const val PREFS = "latools_privilege_grants"
        const val KEY_GRANTS = "grants"

        /** 进程内解析缓存；raw 字符串作为版本号，跨实例共享。 */
        private val cacheLock = Any()
        private var cachedRaw: String? = null
        private var cachedRecords: List<GrantRecord>? = null
        private var cachedAt = 0L

        /**
         * 2 秒 TTL：授权撤销要尽快在服务端生效，不能让另一个进程长期读到旧缓存。
         * 2 秒内 UI 的数百次 isGranted/isBlocked 调用复用同一份解析结果。
         */
        private const val CACHE_TTL_MS = 2_000L
    }
}
