package com.latools.privilege.ui.screen.appprofile

import android.widget.Toast
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.R
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.component.dialog.ConfirmResult
import com.latools.privilege.ui.component.dialog.rememberConfirmDialog
import com.latools.privilege.ui.navigation3.LocalNavigator
import com.latools.privilege.ui.util.forceStopApp
import com.latools.privilege.ui.util.launchApp
import com.latools.privilege.ui.util.restartApp
import com.latools.privilege.ui.viewmodel.SuperUserViewModel

@Composable
fun AppProfileScreen(uid: Int) {
    val uiMode = LocalUiMode.current
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val viewModel: SuperUserViewModel = viewModel()
    val appGroupState = remember(uid) {
        derivedStateOf {
            viewModel.uiState.value.groupedApps.find { it.uid == uid } ?: SuperUserViewModel.getGroupedApp(uid)
        }
    }
    val appGroup = appGroupState.value
    val primaryAppInfo = appGroup?.primary
    if (primaryAppInfo == null) {
        LaunchedEffect(Unit) {
            navigator.pop()
        }
        return
    }

    val packageName = primaryAppInfo.profileKey
    val sharedUserId = remember(uid) {
        primaryAppInfo.packageInfo.sharedUserId
            ?: appGroup.apps.firstOrNull { it.packageInfo.sharedUserId != null }?.packageInfo?.sharedUserId
            ?: ""
    }

    val initialProfile = remember(uid, packageName, primaryAppInfo.special) {
        PrivilegeApi.getAppProfile(packageName, uid).let {
            if (primaryAppInfo.special) it.copy(allowSu = false) else it
        }
    }
    var profile by rememberSaveable(uid, packageName) {
        mutableStateOf(initialProfile)
    }

    val failToUpdateAppProfile = stringResource(R.string.failed_to_update_app_profile).format(primaryAppInfo.label)
    val suNotAllowed = stringResource(R.string.su_not_allowed).format(primaryAppInfo.label)

    fun showMessage(message: String) {
        scope.launch {
            if (uiMode == UiMode.Material) {
                snackbarHost.showSnackbar(message)
            } else {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /*
     * 「完全信任此软件」开启前的确认框。
     *
     * 用一个共享的 handle（而不是各调用点各自 remember），因为确认结果是通过
     * awaitConfirm() 返回的 —— 那样调用处可以直接 `if (result != Confirmed) return`，
     * 不必把状态机拆到回调里。
     */
    val confirmDialog = rememberConfirmDialog()

    val state = AppProfileUiState(
        uid = uid,
        packageName = packageName,
        profile = profile,
        appGroup = appGroup,
        sharedUserId = sharedUserId,
        declaredBackends = primaryAppInfo.declaredBackends,
    )

    val actions = AppProfileActions(
        onBack = dropUnlessResumed { navigator.pop() },
        onLaunchApp = ::launchApp,
        onForceStopApp = ::forceStopApp,
        onRestartApp = ::restartApp,
        onProfileChange = { updatedProfile ->
            scope.launch {
                val profileToSave = if (primaryAppInfo.special) {
                    updatedProfile.copy(allowSu = false, allowShizuku = false, allowDhizuku = false)
                } else {
                    updatedProfile
                }
                if (profileToSave.allowShizuku || profileToSave.allowDhizuku) {
                    if (uid < 2000 && uid != 1000) {
                        showMessage(suNotAllowed)
                        return@launch
                    }
                }
                if (!PrivilegeApi.setAppProfile(profileToSave)) {
                    showMessage(failToUpdateAppProfile)
                } else {
                    profile = profileToSave
                    if (uiMode == UiMode.Material) {
                        viewModel.loadAppList()
                    }
                }
            }
        },
        onTrustedChange = { targetUid, trusted ->
            scope.launch {
                /*
                 * 「完全信任此软件」是一个**降低安全性**的开关，所以：
                 *
                 *   · 打开时先弹确认框，把后果说清楚 —— 用户有权知道自己放弃了什么；
                 *   · 关闭时直接生效，不弹框 —— 收紧权限没有风险，多一次点击只会
                 *     让用户觉得麻烦，进而在下次干脆不关。
                 *
                 * 确认框用模块自己的 rememberConfirmDialog（Miuix / Material 自适应），
                 * 不另造一套 UI。
                 */
                if (trusted) {
                    val result = confirmDialog.awaitConfirm(
                        title = "完全信任「${primaryAppInfo.label}」？",
                        content = "开启后该应用可以自建 shell 服务，并且模块**不再拦截它的任何命令** —— " +
                            "包括对工具箱本身的强制停止与卸载。\n\n" +
                            "只在你确认这个应用可信、且它确实需要这些能力时才开启。",
                        markdown = false,
                        html = false,
                        confirm = "完全信任",
                        dismiss = "取消",
                    )
                    if (result != ConfirmResult.Confirmed) return@launch
                }

                if (PrivilegeApi.setAppTrusted(targetUid, trusted)) {
                    /*
                     * 重新读一次 Profile。
                     *
                     * trusted 存在授权记录里，**不是** profile 的派生字段，
                     * 所以不能只 `profile.copy(trusted = ...)` 就完事 ——
                     * 那样界面会和存储里的真实状态脱节。
                     * 重新读一遍能顺带验证"确实写进去了"。
                     */
                    profile = PrivilegeApi.getAppProfile(packageName, uid)
                } else {
                    showMessage(failToUpdateAppProfile)
                }
            }
        },
    )

    when (uiMode) {
        UiMode.Miuix -> AppProfileScreenMiuix(
            state = state,
            actions = actions,
        )

        UiMode.Material -> AppProfileScreenMaterial(
            state = state,
            actions = actions,
            snackBarHost = snackbarHost,
        )
    }
}
