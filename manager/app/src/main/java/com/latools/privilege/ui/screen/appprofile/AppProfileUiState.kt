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
    val onProfileChange: (PrivilegeApi.Profile) -> Unit,
    /**
     * 切换「完全信任此软件」。
     *
     * 刻意**不放进 [onProfileChange]**：那个回调走的是 backend 授权链
     * （`setAppProfile` 会按 declaredBackends 逐项 reconcile），
     * 而「完全信任」不在那条链上 —— 混在一起会导致改信任状态时
     * 顺带重算 backend 授权，反过来也一样。
     *
     * 参数是 `uid`：信任状态按 uid 存储，而不是按 Profile 对象。
     */
    val onTrustedChange: (Int, Boolean) -> Unit = { _, _ -> },
)
