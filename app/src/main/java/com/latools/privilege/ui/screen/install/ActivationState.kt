package com.latools.privilege.ui.screen.install

import androidx.compose.runtime.Composable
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
import com.latools.privilege.privilege.DeviceOwnerManager
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeStatus
import com.latools.privilege.privilege.ServerActivator
import com.latools.privilege.privilege.isDhizukuActive
import com.latools.privilege.privilege.isShizukuActive
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.EnvironmentUtils
import kotlinx.coroutines.Dispatchers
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
                try {
                    if (!WirelessAdbStarter.isPaired(context)) {
                        // First tap starts the pairing handshake: the user opens
                        // the system wireless-debugging screen, reads the code
                        // and answers in the notification. A second tap connects.
                        WirelessAdbStarter.startPairing(context)
                    } else {
                        withContext(Dispatchers.IO) { WirelessAdbStarter.activate(context) }
                        PrivilegeManager.refresh()
                    }
                } finally {
                    wirelessPaired = WirelessAdbStarter.isPaired(context)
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
