package com.latools.privilege.ui.grantrequest

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.component.grantrequest.MaterialGrantRequestSheet
import com.latools.privilege.ui.component.grantrequest.MiuixGrantRequestSheet
import com.latools.privilege.ui.component.grantrequest.rememberApplicationInfo
import com.latools.privilege.ui.component.grantrequest.resolveGrantRequest
import com.latools.privilege.ui.theme.PrivilegeTheme
import com.latools.privilege.ui.theme.ThemeController
import android.util.Log

/**
 * Half-screen authorization sheet drawn on top of the app that asked for
 * privilege.
 *
 * The activity is themed translucent and paints no background of its own, so
 * the app underneath stays visible while the sheet covers the lower half - the
 * same shape InstallerX-Revived uses for its install sheet. Starting an
 * activity from the background is otherwise forbidden, which is why the hub
 * needs the overlay permission before it can rely on this path.
 *
 * ## 关闭后为什么要主动把调用方拉回前台
 *
 * 这个页面的 Activity 有 `singleInstance` + `taskAffinity=""`，
 * 而它是由 **Service 上下文**启动的（`getGrantIntent()`），必然带
 * `FLAG_ACTIVITY_NEW_TASK` —— 三者叠加的结果是它跑在**自己独立的任务**里。
 *
 * 用户实测到的现象：**点「拒绝」后直接退回桌面**，而不是回到原来的应用。
 * 原因就是弹窗任务关闭后变空，系统找不回下面那个调用方任务。
 *
 * 所以这里记下调用方的 taskId（由 `PrivilegeService.getGrantIntent()` 用
 * `ActivityManager.getRunningTasks` 取到并塞进 Intent），关闭时显式
 * `moveTaskToFront` 把它拉回来。
 *
 * 为什么不改成"让弹窗加入调用方任务"：那需要去掉 `NEW_TASK`，
 * 而 Service 侧启动 Activity 时这个 flag 是必需的（没有 Activity 上下文）。
 * 靠 taskAffinity 去"猜"系统行为在不同 ROM 上并不一致 ——
 * 与其赌，不如关掉时**明确地**把用户送回他原来的应用。
 */
class GrantRequestActivity : ComponentActivity() {

    private var shownUid: Int? = null

    /**
     * 调用方的任务 id，-1 表示没拿到（例如从通知进入、或系统限制查询）。
     * 拿不到时不做任何事 —— 退化成原来的行为（回桌面），
     * 而不是乱跳到一个无关的任务。
     */
    private var callerTaskId: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != ACTION_REQUEST_PERMISSION) {
            finish()
            return
        }
        val requestedUid = intent.getIntExtra(EXTRA_REQUEST_UID, -1)
        val launchToken = intent.getStringExtra(EXTRA_LAUNCH_TOKEN)
        if (requestedUid < 0 || launchToken.isNullOrBlank()) {
            finish()
            return
        }
        callerTaskId = intent.getIntExtra(EXTRA_CALLER_TASK_ID, -1)
        setContent {
            GrantRequestOverlay(
                requestedUid = requestedUid,
                launchToken = launchToken,
                onShown = { shownUid = it },
                onFinished = { finishAndReturnToCaller() },
            )
        }
    }

    /**
     * 关闭弹窗并把用户送回调用方应用。
     *
     * 顺序很重要：**先 finish 再 moveTaskToFront**。
     * 反过来的话，弹窗还盖在上面，用户会看到自己的应用被"压在下面"一闪，
     * 观感像是没反应。
     */
    private fun finishAndReturnToCaller() {
        finish()
        val taskId = callerTaskId
        if (taskId <= 0) return
        runCatching {
            val am = getSystemService(ActivityManager::class.java) ?: return
            am.moveTaskToFront(taskId, ActivityManager.MOVE_TASK_NO_USER_ACTION)
        }.onFailure {
            // 调用方任务可能已经被用户关掉、或被系统回收。
            // 这不是错误，只是没得可回 —— 静默即可，不要弹提示打扰用户。
            Log.d(TAG, "cannot return to caller task $taskId: ${it.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "GrantRequestActivity"

        const val ACTION_REQUEST_PERMISSION =
            "com.latools.privilege.action.REQUEST_PERMISSION"
        const val EXTRA_REQUEST_UID = "com.latools.privilege.extra.REQUEST_UID"
        const val EXTRA_LAUNCH_TOKEN = "com.latools.privilege.extra.LAUNCH_TOKEN"

        /** 调用方的任务 id；由服务端在构造 Intent 时填入。 */
        const val EXTRA_CALLER_TASK_ID = "com.latools.privilege.extra.CALLER_TASK_ID"

        /**
         * @param callerTaskId 调用方所在任务；传 -1 表示未知（见类注释）
         */
        fun createIntent(
            context: Context,
            uid: Int,
            launchToken: String,
            callerTaskId: Int = -1,
        ): Intent =
            Intent(context, GrantRequestActivity::class.java).apply {
                action = ACTION_REQUEST_PERMISSION
                putExtra(EXTRA_REQUEST_UID, uid)
                putExtra(EXTRA_LAUNCH_TOKEN, launchToken)
                putExtra(EXTRA_CALLER_TASK_ID, callerTaskId)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION,
                )
            }
    }

    override fun onDestroy() {
        // Dismissed without an answer (back gesture, or the task going away):
        // deny it so the client is never left waiting on a callback forever.
        shownUid?.let { uid ->
            PendingGrantRequests.peek(uid)?.let { PendingGrantRequests.resolve(uid, false) }
        }
        super.onDestroy()
    }
}

@Composable
private fun GrantRequestOverlay(
    requestedUid: Int,
    launchToken: String,
    onShown: (Int) -> Unit,
    onFinished: () -> Unit,
) {
    val requests by PendingGrantRequests.requests.collectAsStateWithLifecycle()
    val request = requests.firstOrNull {
        it.uid == requestedUid && it.launchToken == launchToken
    }

    // Nothing left to ask: drop the overlay instead of showing an empty sheet.
    LaunchedEffect(request) {
        if (request == null) onFinished()
    }
    if (request == null) return

    LaunchedEffect(request.uid) { onShown(request.uid) }

    val context = LocalContext.current
    val appInfo = rememberApplicationInfo(request.packageName)
    val settingsRepo = remember { SettingsRepositoryImpl() }
    val appSettings = remember { ThemeController.getAppSettings() }
    val uiMode = remember { UiMode.fromValue(settingsRepo.uiMode) }

    var submitting by remember(request.uid) { mutableStateOf(false) }

    val onDecision: (Boolean) -> Unit = { granted ->
        if (!submitting) {
            submitting = true
            resolveGrantRequest(context, request, granted)
            onFinished()
        }
    }

    PrivilegeTheme(appSettings = appSettings, uiMode = uiMode) {
        // Deliberately no background here: the window is translucent and the
        // sheet brings its own scrim, so the requesting app stays visible.
        Box(modifier = Modifier.fillMaxSize()) {
            when (uiMode) {
                UiMode.Miuix -> MiuixGrantRequestSheet(request, appInfo, submitting, onDecision)
                UiMode.Material -> MaterialGrantRequestSheet(request, appInfo, submitting, onDecision)
            }
        }
    }
}
