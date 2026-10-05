package com.latools.privilege.grant

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.latools.privilege.privilege.PrivilegeBackend
import org.json.JSONArray
import org.json.JSONObject

/** One app that is allowed to borrow this module's privilege. */
data class GrantRecord(
    val uid: Int,
    val packageName: String,
    val label: String,
    val grantedAt: Long,
    val lastUsedAt: Long = 0L,
    /**
     * The backends this app may borrow.
     *
     * Shizuku and Dhizuku are granted independently, so an app that only
     * declares one of them can only ever hold that one.
     */
    val backends: Set<PrivilegeBackend> = emptySet(),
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

    fun all(): List<GrantRecord> {
        val raw = prefs.getString(KEY_GRANTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                GrantRecord(
                    uid = obj.optInt("uid", -1),
                    packageName = obj.optString("packageName"),
                    label = obj.optString("label"),
                    grantedAt = obj.optLong("grantedAt", 0L),
                    lastUsedAt = obj.optLong("lastUsedAt", 0L),
                    backends = readBackends(obj),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun find(uid: Int): GrantRecord? = all().firstOrNull { it.uid == uid }

    fun isGranted(uid: Int, backend: PrivilegeBackend): Boolean =
        all().any { it.uid == uid && backend in it.backends }

    /** Any backend at all — used by the list to flag an app as authorised. */
    fun isGranted(uid: Int): Boolean = all().any { it.uid == uid && it.backends.isNotEmpty() }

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
    ) {
        val existing = find(uid)
        val records = all().filterNot { it.uid == uid }.toMutableList()
        records += GrantRecord(
            uid = uid,
            packageName = packageName.ifBlank { existing?.packageName.orEmpty() },
            label = label.ifBlank { existing?.label.orEmpty() },
            grantedAt = existing?.grantedAt ?: now,
            lastUsedAt = existing?.lastUsedAt ?: 0L,
            backends = (existing?.backends ?: emptySet()) + backend,
        )
        persist(records)
    }

    /** Revokes [backend]; the record disappears once it holds no backend. */
    fun revoke(uid: Int, backend: PrivilegeBackend) {
        val existing = find(uid) ?: return
        val remaining = existing.backends - backend
        val records = all().filterNot { it.uid == uid }.toMutableList()
        if (remaining.isNotEmpty()) {
            records += existing.copy(backends = remaining)
        }
        persist(records)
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
                    put(
                        "backends",
                        JSONArray().apply { record.backends.forEach { put(it.id) } },
                    )
                }
            )
        }
        prefs.edit().putString(KEY_GRANTS, array.toString()).apply()
    }

    private companion object {
        const val PREFS = "latools_privilege_grants"
        const val KEY_GRANTS = "grants"
    }
}
