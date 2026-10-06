package com.latools.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcelable
import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import com.latools.privilege.PrivilegeApi.Profile.RootProfileFlag
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilegeApp

/**
 * The API surface the whole UI talks to.
 *
 * Historically this object was the JNI bridge straight into the KernelSU
 * kernel module. It is now a **facade over Shizuku / Dhizuku**: the shape of
 * every member is unchanged so the Manager UI keeps working untouched, but all
 * data comes from [PrivilegeManager] and the exported grant list instead of a
 * kernel supercall. Nothing here requires root.
 */
object PrivilegeApi {

    /** Kept for callers that gate features on a minimum "uapi" version. */
    const val MINIMAL_SUPPORTED_KERNEL = 0

    /** Address space the privileged helper runs in (ADB shell, not root). */
    const val KERNEL_SU_DOMAIN = "u:r:shell:s0"

    const val ROOT_UID = 0
    const val ROOT_GID = 0

    /** uid Shizuku uses when it was started over ADB. */
    const val SHELL_UID = 2000

    const val FLAG_KSU_NO_NEW_PRIVS = 1L

    /**
     * Contract version of this facade. Kernel and manager sides are always the
     * same build here, which keeps the "kernel/manager out of sync" banners in
     * the UI from ever firing.
     */
    const val API_VERSION = 1

    private val prefs: android.content.SharedPreferences
        get() = privilegeApp.getSharedPreferences("privilege_api", Context.MODE_PRIVATE)

    private val status get() = PrivilegeManager.status.value

    // ---- backend status ----------------------------------------------------

    /** Non-negative when a backend is connected, -1 otherwise. */
    val version: Int get() = if (status.connected) API_VERSION else -1

    /** Replaces the old "is the kernel module loaded" check. */
    val isManager: Boolean get() = status.connected

    val isSafeMode: Boolean get() = false

    val isLkmMode: Boolean get() = false

    val isLkmBundled: Boolean get() = false

    val isLateLoadMode: Boolean get() = false

    val isPrBuild: Boolean get() = false

    val kernelUAPIVersion: Int get() = API_VERSION

    val managerUAPIVersion: Int get() = API_VERSION

    fun isFullFeatured(): Boolean = isManager

    // ---- per-app grants (used to be the root allowlist) --------------------

    /** Number of apps currently authorised to borrow this module's privilege. */
    fun getSuperuserCount(): Int = PrivilegeManager.grantedAppCount()

    fun uidShouldUmount(uid: Int): Boolean = false

    /**
     * Profile of an app: [Profile.allowSu] now means "this app may use the
     * central privilege service".
     */
    fun getAppProfile(key: String?, uid: Int): Profile {
        val resolvedUid = if (uid > 0) uid else resolveUid(key.orEmpty())
        val record = PrivilegeManager.grantedApps().firstOrNull { it.uid == resolvedUid }
        val allowShizuku = PrivilegeManager.isGrantedFor(resolvedUid, PrivilegeBackend.SHIZUKU)
        val allowDhizuku = PrivilegeManager.isGrantedFor(resolvedUid, PrivilegeBackend.DHIZUKU)
        val blocked = PrivilegeManager.isBlocked(resolvedUid)
        return Profile(
            name = key ?: record?.packageName.orEmpty(),
            currentUid = if (resolvedUid > 0) resolvedUid else 0,
            allowSu = allowShizuku || allowDhizuku,
            allowShizuku = allowShizuku,
            allowDhizuku = allowDhizuku,
            blocked = blocked,
        )
    }

    fun setAppProfile(profile: Profile?): Boolean {
        if (profile == null) return false
        val uid = if (profile.currentUid > 0) profile.currentUid else resolveUid(profile.name)
        if (uid <= 0) return false

        val (packageName, label) = PrivilegeManager.describeUid(uid)
        val resolvedName = packageName.ifBlank { profile.name }

        if (!PrivilegeManager.setBlocked(uid, resolvedName, label, profile.blocked)) return false
        if (profile.blocked) return true

        // An app can only ever hold the backends it declares, so reconcile
        // against those instead of trusting the incoming flags one by one.
        val declared = PrivilegeManager.declaredBackends(resolvedName)
        declared.forEach { backend ->
            val wanted = when (backend) {
                PrivilegeBackend.SHIZUKU -> profile.allowShizuku
                PrivilegeBackend.DHIZUKU -> profile.allowDhizuku
                PrivilegeBackend.NONE -> false
            }
            if (wanted) {
                if (!PrivilegeManager.grantApp(uid, resolvedName, label, backend)) return false
            } else {
                PrivilegeManager.revokeApp(uid, backend)
            }
        }
        return true
    }

    fun getUserName(uid: Int): String? = runCatching {
        privilegeApp.packageManager.getPackagesForUid(uid)?.firstOrNull()
    }.getOrNull()

    // ---- feature toggles ---------------------------------------------------
    //
    // These used to poke kernel feature flags. They are kept because the
    // settings UI drives them, but they now only persist a local preference.

    fun isSuEnabled(): Boolean = prefs.getBoolean(KEY_SU_ENABLED, true)

    fun setSuEnabled(enabled: Boolean): Boolean {
        prefs.edit().putBoolean(KEY_SU_ENABLED, enabled).apply()
        return true
    }

    fun isKernelUmountEnabled(): Boolean = prefs.getBoolean(KEY_KERNEL_UMOUNT, true)

    fun setKernelUmountEnabled(enabled: Boolean): Boolean {
        prefs.edit().putBoolean(KEY_KERNEL_UMOUNT, enabled).apply()
        return true
    }

    fun isSelinuxHideEnabled(): Boolean = prefs.getBoolean(KEY_SELINUX_HIDE, false)

    fun setSelinuxHideEnabled(enabled: Boolean): Int {
        prefs.edit().putBoolean(KEY_SELINUX_HIDE, enabled).apply()
        return 0
    }

    private const val NON_ROOT_DEFAULT_PROFILE_KEY = "$"
    private const val NOBODY_UID = 9999

    fun setDefaultUmountModules(umountModules: Boolean): Boolean {
        prefs.edit().putBoolean(KEY_DEFAULT_UMOUNT, umountModules).apply()
        return true
    }

    fun isDefaultUmountModules(): Boolean = prefs.getBoolean(KEY_DEFAULT_UMOUNT, true)

    private const val KEY_SU_ENABLED = "su_enabled"
    private const val KEY_KERNEL_UMOUNT = "kernel_umount"
    private const val KEY_SELINUX_HIDE = "selinux_hide"
    private const val KEY_DEFAULT_UMOUNT = "default_umount"

    private fun resolveUid(packageName: String): Int {
        if (packageName.isBlank()) return -1
        return runCatching {
            val pm = privilegeApp.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            info.uid
        }.getOrDefault(-1)
    }

    @Keep
    @Immutable
    @Parcelize
    @Serializable
    data class Profile(
        // and there is a default profile for root and non-root
        val name: String,
        // current uid for the package, this is convivent for kernel to check
        // if the package name doesn't match uid, then it should be invalidated.
        val currentUid: Int = 0,

        // if this is true, the app may borrow this module's privilege
        val allowSu: Boolean = false,

        // Per-backend grants. allowSu stays as the "holds anything at all"
        // summary; these two are what the switches actually drive.
        val allowShizuku: Boolean = false,
        val allowDhizuku: Boolean = false,
        val blocked: Boolean = false,

        // these are used for root profile
        val rootUseDefault: Boolean = true,
        val uid: Int = ROOT_UID,
        val gid: Int = ROOT_GID,
        val groups: List<Int> = mutableListOf(),
        val capabilities: List<Int> = mutableListOf(),
        val context: String = KERNEL_SU_DOMAIN,
        val namespace: Int = Namespace.INHERITED.ordinal,

        val nonRootUseDefault: Boolean = true,
        val umountModules: Boolean = true,
        var rules: String = "", // this field is save in ksud!!

        val flags: Long = FLAG_KSU_NO_NEW_PRIVS,
    ) : Parcelable {
        @Keep
        enum class RootProfileFlag(val display: String, val desc: Int) {
            NO_NEW_PRIVS(
                "NO_NEW_PRIVS",
                R.string.profile_flags_desc_no_new_privs
            )
        }

        enum class Namespace {
            INHERITED,
            GLOBAL,
            INDIVIDUAL,
        }

        constructor() : this("")
    }
}

fun List<RootProfileFlag>.toRawFlags(): Long =
    fold(0L) { acc, flag -> acc.or(1L.shl(flag.ordinal)) }

fun List<RootProfileFlag>.toOrdinalList(): List<Int> =
    map { it.ordinal }

fun Long.toRootProfileFlags(): List<RootProfileFlag> =
    RootProfileFlag.entries.filter { 1L.shl(it.ordinal).and(this) != 0L }.toList()
