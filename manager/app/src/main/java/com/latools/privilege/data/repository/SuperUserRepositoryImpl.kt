package com.latools.privilege.data.repository

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.data.model.AppInfo
import com.latools.privilege.data.model.WEBVIEW_ZYGOTE_PROFILE_KEY
import com.latools.privilege.data.model.WEBVIEW_ZYGOTE_UID
import com.latools.privilege.privilegeApp

/**
 * Backs the app list screen.
 *
 * The original implementation bound a libsu root service and asked the kernel
 * module for its allowlist. Here the list comes straight from PackageManager
 * and the per-app flag is the exported grant list, so the very same screen now
 * manages *which apps may borrow this module's privilege*.
 */
class SuperUserRepositoryImpl : SuperUserRepository {

    override suspend fun getAppList(): Result<Pair<List<AppInfo>, List<Int>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pm = privilegeApp.packageManager
                val start = SystemClock.elapsedRealtime()

                // GET_PERMISSIONS so the authorization screen can tell which
                // apps actually declare a Shizuku / Dhizuku API permission.
                val packages: List<PackageInfo> =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getInstalledPackages(
                            PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                    }

                val apps = packages.filter { pkg ->
                    val ai = pkg.applicationInfo ?: return@filter false
                    ai.uid != WEBVIEW_ZYGOTE_UID &&
                        (ai.flags and ApplicationInfo.FLAG_HAS_CODE) != 0
                }.map { pkg ->
                    val ai = pkg.applicationInfo!!
                    AppInfo(
                        label = ai.loadLabel(pm).toString(),
                        packageInfo = pkg,
                        profile = PrivilegeApi.getAppProfile(pkg.packageName, ai.uid),
                    )
                }.toMutableList()

                // WebView Zygote is a single system UID, not a per-user package.
                // Reuse the system icon so the entry still renders.
                @Suppress("DEPRECATION")
                val systemInfo = ApplicationInfo(pm.getApplicationInfo("android", 0)).apply {
                    uid = WEBVIEW_ZYGOTE_UID
                }
                val placeholder = PackageInfo().apply {
                    packageName = ""
                    applicationInfo = systemInfo
                }
                apps += AppInfo(
                    label = "WebView Zygote",
                    packageInfo = placeholder,
                    profile = PrivilegeApi.getAppProfile(WEBVIEW_ZYGOTE_PROFILE_KEY, WEBVIEW_ZYGOTE_UID),
                    profileKey = WEBVIEW_ZYGOTE_PROFILE_KEY,
                    special = true,
                )

                Log.i(TAG, "app list loaded in ${SystemClock.elapsedRealtime() - start}ms")
                Pair(apps, listOf(0))
            }
        }

    override suspend fun refreshProfiles(currentApps: List<AppInfo>): Result<List<AppInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (currentApps.isEmpty()) return@runCatching emptyList()
                currentApps.map {
                    it.copy(profile = PrivilegeApi.getAppProfile(it.profileKey, it.uid))
                }
            }
        }

    private companion object {
        const val TAG = "SuperUserRepository"
    }
}
