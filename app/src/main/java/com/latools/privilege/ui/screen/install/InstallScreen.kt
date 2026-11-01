package com.latools.privilege.ui.screen.install

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.dropUnlessResumed
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.navigation3.LocalNavigator
import com.latools.privilege.ui.screen.flash.FlashingStatus
import com.latools.privilege.ui.screen.flash.FlashScreenActions
import com.latools.privilege.ui.screen.flash.FlashScreenMaterial
import com.latools.privilege.ui.screen.flash.FlashScreenMiuix
import com.latools.privilege.ui.screen.flash.FlashUiState
import com.latools.privilege.ui.screen.flash.saveLog
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.basic.SnackbarHostState as MiuixSnackbarHostState

/**
 * 激活页（原 KernelSU Install 页复用）。
 *
 * 无线调试激活/配对后，不再用自绘的黑色浮层，而是直接复用模块里
 * **KSU 刷写页**的同一套 UI（顶栏状态「正在刷写/成功/失败」、等宽日志、
 * 右上角保存日志、自动滚到底）。这样激活日志的手感和安装模块完全一致。
 */
@Composable
fun InstallScreen() {
    val navigator = LocalNavigator.current
    val state = rememberActivationState()
    val onBack = dropUnlessResumed { navigator.pop() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiMode = LocalUiMode.current
    val accountPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 无论用户允许还是拒绝都继续：拒绝时 AccountFreezeActivation 会退回
        // shell 的 dumpsys account，不允许就完全没法扫描。
        state.onOneClickAccept()
    }
    val requestOneClick = {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.GET_ACCOUNTS,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            state.onOneClickAccept()
        } else {
            accountPermissionLauncher.launch(Manifest.permission.GET_ACCOUNTS)
        }
    }
    val openAccountSettings = {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(flags))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(flags))
            }
        }
        state.onOneClickDetailsDismiss()
    }

    /*
     * 激活成功后自动返回激活页（KSU 刷写完成后也是自动离开日志页）。
     * 失败不自动关：保留日志让用户/我们看失败原因；用户可以手动返回或保存日志。
     */
    LaunchedEffect(state.terminalVisible, state.flashStatus) {
        if (state.terminalVisible && state.flashStatus == FlashingStatus.SUCCESS) {
            delay(1_200)
            if (state.terminalVisible) state.closeTerminal()
        }
    }

    if (state.terminalVisible) {
        val logText = state.terminalLogs.joinToString("\n")
        val logBuilder = remember(logText) { StringBuilder(logText) }
        val flashState = FlashUiState(
            text = logText,
            flashingStatus = state.flashStatus,
        )
        val flashActions = FlashScreenActions(
            onBack = state.closeTerminal,
            onSaveLog = saveLog(logBuilder, scope) {
                Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            },
        )
        when (uiMode) {
            UiMode.Miuix -> FlashScreenMiuix(flashState, flashActions)
            UiMode.Material -> {
                val snackbarHost = remember { SnackbarHostState() }
                FlashScreenMaterial(flashState, flashActions, snackbarHost)
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (uiMode) {
            UiMode.Miuix -> {
                val snackbarHost = remember { MiuixSnackbarHostState() }
                ActivationScreenMiuix(state, onBack, snackbarHost)
            }

            UiMode.Material -> {
                val snackbarHost = remember { SnackbarHostState() }
                ActivationScreenMaterial(state, onBack, snackbarHost)
            }
        }

        /*
         * Dhizuku 激活被账户阻止后的实验性兜底。
         *
         * 用户实测：先用 Shizuku 冻结持有账户的应用，再执行 dpm set-device-owner
         * 可以通过。这里只负责发起；冻结/恢复和最后的重试都在 ActivationState 里，
         * 且一定在 finally 里恢复被冻结的包。
         */
        if (state.oneClickPrompt) {
            val blockers = state.ownerResult?.blockers.orEmpty()
            val accountBlocked = blockers.any {
                it.title.contains("账户") || it.detail.contains("账户")
            }
            /*
             * dpm 已经明确说 “there are already some accounts on the device”。
             * 用户实测冻结 22 个账户应用后这个错误依旧存在 —— 因为冻结只停进程，
             * 不删 AccountManager 记录。此时再冻一遍只会更慢，改为直接引导移除账户。
             */
            val hardAccountBlock = state.ownerResult?.rawOutput?.lowercase()?.let { raw ->
                raw.contains("there are already some accounts") ||
                    raw.contains("already some accounts") ||
                    raw.contains("accounts on the device")
            } == true
            val reasonText = buildString {
                if (blockers.isNotEmpty()) {
                    blockers.forEach { blocker ->
                        append("· ").append(blocker.title)
                        if (blocker.detail.isNotBlank()) append("：").append(blocker.detail)
                        append('\n')
                    }
                } else {
                    val raw = state.ownerResult?.rawOutput?.trim().orEmpty()
                    if (raw.isNotEmpty()) append(raw.take(500)).append('\n')
                }
            }.trim()
            val dialogText = when {
                hardAccountBlock ->
                    "dpm 明确拒绝：设备上仍然存在账户。\n\n" +
                        "冻结应用不会删除账户记录，所以「一键冻结 22 个应用」之后仍然会被拒绝。\n\n" +
                        "请打开「设置 → 账号与同步」，手动移除全部账户（含 Google / 厂商云服务），" +
                        "再回来激活。\n\n" +
                        "这一步无法由应用替你完成：第三方账户只能由用户在系统设置里移除。" +
                        if (reasonText.isNotBlank()) "\n\n失败原因：\n$reasonText" else ""
                accountBlocked ->
                    "是否尝试一键激活？\n\n" +
                        "会扫描持有账户的应用，临时停用它们，然后重试 " +
                        "dpm set-device-owner；无论成功失败都会自动恢复。\n\n" +
                        "实验性：系统账户应用可能无法冻结，激活仍可能失败；" +
                        "期间相关应用会短暂不可用。" +
                        if (reasonText.isNotBlank()) "\n\n失败原因：\n$reasonText" else ""
                else ->
                    "Dhizuku 激活失败。\n\n" +
                        "可以尝试一键激活：会扫描持有账户的应用并临时冻结，" +
                        "然后重试 dpm set-device-owner，结束后自动恢复。\n\n" +
                        "如果失败原因不是账户（例如已有设备所有者 / 双开 / 分身 / 系统策略），" +
                        "冻结可能仍然无效。\n\n" +
                        if (reasonText.isNotBlank()) "失败原因：\n$reasonText" else ""
            }

            when (uiMode) {
                UiMode.Miuix -> {
                    WindowDialog(
                        show = true,
                        title = when {
                            hardAccountBlock -> "需要先移除账户"
                            accountBlocked -> "Dhizuku 激活被账户阻止"
                            else -> "Dhizuku 激活失败"
                        },
                        onDismissRequest = state.onOneClickDismiss,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            MiuixText(dialogText)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MiuixTextButton(
                                    text = "取消",
                                    modifier = Modifier.weight(1f),
                                    onClick = state.onOneClickDismiss,
                                )
                                MiuixTextButton(
                                    text = if (hardAccountBlock) "打开账户设置" else "尝试一键激活",
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = if (hardAccountBlock) openAccountSettings else requestOneClick,
                                )
                            }
                        }
                    }
                }

                UiMode.Material -> {
                    AlertDialog(
                        onDismissRequest = state.onOneClickDismiss,
                        title = {
                            Text(
                                when {
                                    hardAccountBlock -> "需要先移除账户"
                                    accountBlocked -> "Dhizuku 激活被账户阻止"
                                    else -> "Dhizuku 激活失败"
                                }
                            )
                        },
                        text = { Text(dialogText) },
                        confirmButton = {
                            TextButton(
                                onClick = if (hardAccountBlock) openAccountSettings else requestOneClick
                            ) {
                                Text(if (hardAccountBlock) "打开账户设置" else "尝试一键激活")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = state.onOneClickDismiss) {
                                Text("取消")
                            }
                        },
                    )
                }
            }
        }

        state.oneClickDetails?.let { details ->
            when (uiMode) {
                UiMode.Miuix -> {
                    WindowDialog(
                        show = true,
                        title = "一键激活失败详情",
                        onDismissRequest = state.onOneClickDetailsDismiss,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            MiuixText(
                                text = details,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 420.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                MiuixTextButton(
                                    text = "打开账户设置",
                                    modifier = Modifier.weight(1f),
                                    onClick = openAccountSettings,
                                )
                                MiuixTextButton(
                                    text = "关闭",
                                    modifier = Modifier.weight(1f),
                                    onClick = state.onOneClickDetailsDismiss,
                                )
                            }
                        }
                    }
                }

                UiMode.Material -> {
                    AlertDialog(
                        onDismissRequest = state.onOneClickDetailsDismiss,
                        title = { Text("一键激活失败详情") },
                        text = {
                            Text(
                                text = details,
                                modifier = Modifier
                                    .heightIn(max = 420.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = state.onOneClickDetailsDismiss) {
                                Text("关闭")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = openAccountSettings) {
                                Text("打开账户设置")
                            }
                        },
                    )
                }
            }
        }
    }
}
