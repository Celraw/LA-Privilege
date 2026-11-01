package com.latools.privilege.ui.screen.install

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.adb.WirelessAdbStarter
import com.latools.privilege.privilege.AccountFreezeActivation
import com.latools.privilege.privilege.DeviceOwnerManager
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeStatus
import com.latools.privilege.privilege.ServerActivator
import com.latools.privilege.privilege.isDhizukuActive
import com.latools.privilege.privilege.isShizukuActive
import com.latools.privilege.ui.screen.flash.FlashingStatus
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.EnvironmentUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State behind the activation page (the repurposed Install page).
 *
 * Both compatibility layers are independent: each one can be activated and
 * deactivated on its own, and both at once. The Shizuku layer can additionally
 * be raised over wireless debugging, which needs no computer.
 */
class ActivationState(
    val status: PrivilegeStatus,
    val isDeviceOwner: Boolean,
    val command: String,
    val busy: Boolean,
    val ownerResult: DeviceOwnerManager.ActivationResult?,
    /** True once a wireless-debugging pairing has stored our adb key. */
    val wirelessPaired: Boolean,
    /**
     * 设备上是否存在可用的 root（Magisk / KernelSU / APatch …）。
     *
     * 为 true 时页面顶部会出现「一键激活（Root）」—— 这是三条路里唯一真正的
     * 一步操作：借设备已有的 root 把服务端拉起来，再在 root 管理器弹窗里点允许。
     */
    val rootAvailable: Boolean,
    /** root 管理器叫什么（Magisk/KernelSU/APatch），取不到为 null。仅用于文案。 */
    val rootManagerName: String?,
    /** 最近一次 root 激活的失败原因；成功或未尝试过为 null。 */
    val rootError: String?,
    /** 激活终端里显示的实时日志（内存中最近 400 行）。 */
    val terminalLogs: List<String>,
    /** 是否显示「ADB 激活终端」。点无线调试激活/配对时自动打开。 */
    val terminalVisible: Boolean,
    /** KSU 刷写样式的状态：进行中 / 成功 / 失败。 */
    val flashStatus: FlashingStatus,
    /** Dhizuku 激活被账户阻止后，是否询问“一键冻结账户应用再试一次”。 */
    val oneClickPrompt: Boolean,
    val oneClickBusy: Boolean,
    /** 一键激活的进度/结果提示（扫描、冻结、恢复）。 */
    val oneClickMessage: String?,
    /** 失败详情（冻结摘要 + dpm 原始输出），可在可滚动弹窗里查看。 */
    val oneClickDetails: String?,
    val onOneClickDetailsDismiss: () -> Unit,
    val onOneClickAccept: () -> Unit,
    val onOneClickDismiss: () -> Unit,
    val closeTerminal: () -> Unit,
    val clearTerminal: () -> Unit,
    val copyCommand: () -> Unit,
    val refresh: () -> Unit,
    val toggleShizuku: () -> Unit,
    val activateWireless: () -> Unit,
    val activateRoot: () -> Unit,
    val activateOwner: () -> Unit,
    val deactivateOwner: () -> Unit,
) {
    /**
     * Shizuku 层是否**真的**在生效。
     *
     * ⚠️ 不能用 `status.connected` 代替：那个是"**任意**后端可用"。
     * 只激活了 Dhizuku 时 `connected` 也是 true，于是 Shizuku 卡片会误报
     * "已激活 · 当前身份 uid=xxx"（而那个 uid 其实是 Dhizuku 的）——
     * 这是实际发生过的误显示。
     *
     * 判定逻辑抽在 [isShizukuActive] 里，并能被单测覆盖，避免以后又写回 connected。
     */
    val shizukuActive: Boolean get() = status.isShizukuActive()

    /** Dhizuku 层是否真的在生效（理由同 [shizukuActive]）。 */
    val dhizukuActive: Boolean get() = status.isDhizukuActive() || isDeviceOwner
}

@Composable
fun rememberActivationState(): ActivationState {
    val status by PrivilegeManager.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    var busy by remember { mutableStateOf(false) }
    var ownerResult by remember { mutableStateOf<DeviceOwnerManager.ActivationResult?>(null) }
    var isOwner by remember { mutableStateOf(DeviceOwnerManager.isDeviceOwner) }
    var wirelessPaired by remember { mutableStateOf(WirelessAdbStarter.isPaired(context)) }
    var rootError by remember { mutableStateOf<String?>(null) }
    var terminalVisible by remember { mutableStateOf(false) }
    var flashStatus by remember { mutableStateOf(FlashingStatus.FLASHING) }
    var oneClickPrompt by remember { mutableStateOf(false) }
    var oneClickBusy by remember { mutableStateOf(false) }
    var oneClickMessage by remember { mutableStateOf<String?>(null) }
    var oneClickDetails by remember { mutableStateOf<String?>(null) }
    val terminalLogs by ActivationLogStore.lines.collectAsStateWithLifecycle()

    /*
     * 配对流程是异步的：用户输入配对码后服务端才起来。终端要一直显示「进行中」，
     * 等 Shizuku 层真的连上再切到成功，而不是把“已发出配对通知”误报成失败。
     */
    LaunchedEffect(terminalVisible) {
        while (terminalVisible) {
            if (PrivilegeManager.status.value.isShizukuActive()) {
                flashStatus = FlashingStatus.SUCCESS
            }
            delay(500)
        }
    }

    /*
     * root 检测只在进页面时做一次：它只是看几个固定路径上的文件存不存在，
     * 不会触发任何授权弹窗（真正执行 su 是在用户点「一键激活」时）。
     */
    val rootAvailable = remember { EnvironmentUtils.isRooted() }
    val rootManager = remember { EnvironmentUtils.rootManagerName() }

    val command = remember { "adb shell ${Starter.internalCommand}" }

    return ActivationState(
        status = status,
        isDeviceOwner = isOwner,
        command = command,
        busy = busy,
        ownerResult = ownerResult,
        wirelessPaired = wirelessPaired,
        rootAvailable = rootAvailable,
        rootManagerName = rootManager,
        rootError = rootError,
        terminalLogs = terminalLogs,
        terminalVisible = terminalVisible,
        flashStatus = flashStatus,
        oneClickPrompt = oneClickPrompt,
        oneClickBusy = oneClickBusy,
        oneClickMessage = oneClickMessage,
        oneClickDetails = oneClickDetails,
        onOneClickDetailsDismiss = { oneClickDetails = null },
        onOneClickAccept = {
            if (!oneClickBusy) {
                oneClickPrompt = false
                oneClickBusy = true
                busy = true
                scope.launch {
                    var frozen = emptyList<String>()
                    var freezeSummary = ""
                    oneClickDetails = null
                    try {
                        oneClickMessage = "正在扫描持有账户的应用…"
                        val report = AccountFreezeActivation.freezeAccountApps(context)
                        frozen = report.frozen
                        freezeSummary = report.summary()
                        oneClickMessage = freezeSummary + "，正在重试 Dhizuku 激活…"
                        Toast.makeText(context, oneClickMessage.orEmpty(), Toast.LENGTH_SHORT).show()

                        val result = withContext(Dispatchers.IO) { DeviceOwnerManager.activate() }
                        ownerResult = result
                        isOwner = result.success || DeviceOwnerManager.isDeviceOwner
                        oneClickMessage = if (result.success) {
                            "一键激活成功"
                        } else {
                            val raw = result.rawOutput.trim().take(300)
                            if (raw.isNotEmpty()) {
                                "一键激活失败，点开详情查看系统输出"
                            } else {
                                "一键激活失败：" + result.blockers.joinToString("；") { it.title }
                            }
                        }
                        oneClickDetails = if (result.success) null else buildString {
                            append("冻结结果：").append(freezeSummary).append("\n\n")
                            append("dpm 输出：\n")
                            append(result.rawOutput.trim().ifBlank { "（无输出）" })
                            val raw = result.rawOutput.lowercase()
                            if (raw.contains("accounts on the device") ||
                                raw.contains("already some accounts") ||
                                raw.contains("已有账户")
                            ) {
                                append("\n\n结论：冻结应用不会删除 AccountManager 里的账户记录，")
                                append("device owner 检查仍然会拒绝。")
                                append("\n请打开系统「设置 → 账号与同步」移除账户后再试；")
                                append("或在已有 Dhizuku 设备所有者的情况下改用 Dhizuku 通道。")
                            }
                        }
                        Toast.makeText(context, oneClickMessage.orEmpty(), Toast.LENGTH_LONG).show()
                    } catch (t: Throwable) {
                        oneClickMessage = "一键激活异常：${t.message ?: t.javaClass.simpleName}"
                        oneClickDetails = "冻结结果：$freezeSummary\n\n异常：\n" +
                            (t.stackTraceToString().take(1500))
                        Toast.makeText(context, oneClickMessage.orEmpty(), Toast.LENGTH_LONG).show()
                    } finally {
                        // 无论激活成功失败，都必须把临时停用的账户应用恢复。
                        if (frozen.isNotEmpty()) {
                            val restored = AccountFreezeActivation.unfreeze(frozen)
                            if (restored.skipped.isNotEmpty()) {
                                Toast.makeText(
                                    context,
                                    "警告：这些应用恢复失败，请到系统设置手动启用：" +
                                        restored.skipped.joinToString(", "),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                        busy = false
                        oneClickBusy = false
                    }
                }
            }
        },
        onOneClickDismiss = { oneClickPrompt = false },
        closeTerminal = { terminalVisible = false },
        clearTerminal = { ActivationLogStore.clear() },
        copyCommand = { clipboard.setText(AnnotatedString(command)) },
        refresh = { PrivilegeManager.refresh() },
        toggleShizuku = {
            /*
             * 同样不能用 `status.connected`：Dhizuku 生效时它也为 true，
             * 那样点这个按钮会去"停止"一个根本没在跑的 Shizuku 服务端，
             * 却把 Dhizuku 的连接断掉。
             */
            if (status.isShizukuActive()) {
                scope.launch {
                    busy = true
                    withContext(Dispatchers.IO) { ServerActivator.stopServer() }
                    PrivilegeManager.unbind()
                    PrivilegeManager.refresh()
                    busy = false
                }
            } else {
                PrivilegeManager.refresh()
                PrivilegeManager.requestPermission()
            }
        },
        activateWireless = {
            scope.launch {
                busy = true
                terminalVisible = true
                flashStatus = FlashingStatus.FLASHING
                ActivationLogStore.clear()
                ActivationLogStore.append("UI", "开始无线调试激活")
                try {
                    if (!WirelessAdbStarter.isPaired(context)) {
                        // First tap starts the pairing handshake: the user opens
                        // the system wireless-debugging screen, reads the code
                        // and answers in the notification. A second tap connects.
                        ActivationLogStore.append("UI", "尚未配对：启动配对服务，等待系统配对码")
                        WirelessAdbStarter.startPairing(context)
                    } else {
                        ActivationLogStore.append("UI", "已配对：开始发现连接端口并启动服务端")
                        withContext(Dispatchers.IO) {
                            WirelessAdbStarter.activate(context).onFailure {
                                ActivationLogStore.append("错误", it.message ?: it.javaClass.simpleName)
                            }
                        }
                        PrivilegeManager.refresh()
                    }
                } catch (t: Throwable) {
                    ActivationLogStore.append("错误", t.message ?: t.javaClass.simpleName)
                } finally {
                    wirelessPaired = WirelessAdbStarter.isPaired(context)
                    ActivationLogStore.append("UI", "无线激活流程结束（paired=$wirelessPaired）")
                    busy = false
                }
            }
        },
        activateRoot = {
            scope.launch {
                busy = true
                rootError = null
                try {
                    /*
                     * 这一步会弹出 root 管理器的授权框，用户点「允许」后 su 才返回。
                     * 所以界面必须提前进入 busy 状态，否则看起来像没反应。
                     */
                    val result = ServerActivator.startViaRoot()
                    if (result.isSuccess) {
                        // su 返回 ≠ 服务端就绪，必须等它真的连上
                        ServerActivator.awaitServer()
                    } else {
                        rootError = result.exceptionOrNull()?.message
                    }
                } finally {
                    PrivilegeManager.refresh()
                    busy = false
                }
            }
        },
        activateOwner = {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { DeviceOwnerManager.activate() }
                ownerResult = result
                isOwner = result.success || DeviceOwnerManager.isDeviceOwner
                /*
                 * 只要失败就给出“一键冻结账户应用再试一次”的选项。
                 *
                 * 不能只匹配 blockers 里是否含“账户”：dpm 的 OEM 输出经常是一句
                 * 未识别的拒绝（此时 diagnose 给的是“未识别的拒绝原因”），
                 * 用户实际仍然被账户挡住，却永远看不到这个入口。
                 */
                oneClickPrompt = !result.success
                busy = false
            }
        },
        deactivateOwner = {
            busy = true
            scope.launch {
                withContext(Dispatchers.IO) { DeviceOwnerManager.deactivate() }
                isOwner = DeviceOwnerManager.isDeviceOwner
                ownerResult = null
                busy = false
            }
        },
    )
}
