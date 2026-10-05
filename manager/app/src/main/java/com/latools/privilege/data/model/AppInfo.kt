package com.latools.privilege.data.model

import android.content.pm.PackageInfo
import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeBackend

const val WEBVIEW_ZYGOTE_UID = 1053
const val WEBVIEW_ZYGOTE_PROFILE_KEY = "webview_zygote"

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
     * Backends this app declares by requesting the matching API permission.
     *
     * Needs the package list to have been loaded with
     * [android.content.pm.PackageManager.GET_PERMISSIONS]; without that flag the
     * requested permissions are not populated and this stays empty. Only these
     * backends can ever be granted to the app.
     */
    val declaredBackends: Set<PrivilegeBackend>
        get() = PrivilegeBackend.declaredBy(packageInfo.requestedPermissions?.toList())

    val requestsPrivilegeApi: Boolean
        get() = declaredBackends.isNotEmpty()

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
