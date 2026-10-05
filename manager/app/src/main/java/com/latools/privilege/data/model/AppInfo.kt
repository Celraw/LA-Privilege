package com.latools.privilege.data.model

import android.content.pm.PackageInfo
import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import com.latools.privilege.PrivilegeApi

const val WEBVIEW_ZYGOTE_UID = 1053
const val WEBVIEW_ZYGOTE_PROFILE_KEY = "webview_zygote"

/**
 * API permissions an app declares when it wants to borrow Shizuku or Dhizuku.
 * Only apps carrying one of these can talk to the hub at all, so the
 * authorization screen filters everything else out.
 */
private val PRIVILEGE_API_PERMISSIONS = setOf(
    "moe.shizuku.manager.permission.API_V23",
    "moe.shizuku.manager.permission.API",
    "com.rosan.dhizuku.permission.API",
)

@Parcelize
data class AppInfo(
    val label: String,
    val packageInfo: PackageInfo,
    val profile: PrivilegeApi.Profile?,
    val profileKey: String = packageInfo.packageName,
    val special: Boolean = false,
) : Parcelable {
    val packageName: String
        get() = packageInfo.packageName

    val displayIdentifier: String
        get() = if (special) profileKey else packageName
    val uid: Int
        get() = packageInfo.applicationInfo!!.uid

    val isWebViewZygote: Boolean
        get() = special && uid == WEBVIEW_ZYGOTE_UID

    /**
     * Whether this app declares a Shizuku or Dhizuku API permission.
     *
     * Needs the package list to have been loaded with
     * [android.content.pm.PackageManager.GET_PERMISSIONS]; without that flag
     * the requested permissions are not populated and this stays false.
     */
    val requestsPrivilegeApi: Boolean
        get() = packageInfo.requestedPermissions?.any { it in PRIVILEGE_API_PERMISSIONS } == true

    val allowSu: Boolean
        get() = !isWebViewZygote && profile != null && profile.allowSu
    val hasCustomProfile: Boolean
        get() {
            if (profile == null) {
                return false
            }

            return if (isWebViewZygote) {
                !profile.nonRootUseDefault
            } else if (profile.allowSu) {
                !profile.rootUseDefault
            } else {
                !profile.nonRootUseDefault
            }
        }
}
