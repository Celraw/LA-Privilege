package com.latools.privilege.ui.screen.appprofile

import androidx.compose.runtime.Immutable
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.ui.screen.superuser.GroupedApps

@Immutable
data class AppProfileUiState(
    val uid: Int,
    val packageName: String,
    val profile: PrivilegeApi.Profile,
    val appGroup: GroupedApps,
    val sharedUserId: String,
    /**
     * Backends this app declares. Only these get a switch, so an app that asks
     * for Dhizuku alone never shows a Shizuku toggle, and vice versa.
     */
    val declaredBackends: Set<PrivilegeBackend> = emptySet(),
) {
    val isUidGroup get() = appGroup.apps.size > 1

    val declaresShizuku get() = PrivilegeBackend.SHIZUKU in declaredBackends

    val declaresDhizuku get() = PrivilegeBackend.DHIZUKU in declaredBackends
}

@Immutable
data class AppProfileActions(
    val onBack: () -> Unit,
    val onLaunchApp: (String, Int) -> Unit,
    val onForceStopApp: (String, Int) -> Unit,
    val onRestartApp: (String, Int) -> Unit,
    val onViewTemplate: (String) -> Unit,
    val onManageTemplate: () -> Unit,
    val onProfileChange: (PrivilegeApi.Profile) -> Unit,
)
