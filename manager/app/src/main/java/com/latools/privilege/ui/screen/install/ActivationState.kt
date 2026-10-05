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
import moe.shizuku.manager.starter.Starter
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
    val copyCommand: () -> Unit,
    val refresh: () -> Unit,
    val toggleShizuku: () -> Unit,
    val activateWireless: () -> Unit,
    val activateOwner: () -> Unit,
    val deactivateOwner: () -> Unit,
)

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
    val command = remember { "adb shell ${Starter.internalCommand}" }

    return ActivationState(
        status = status,
        isDeviceOwner = isOwner,
        command = command,
        busy = busy,
        ownerResult = ownerResult,
        wirelessPaired = wirelessPaired,
        copyCommand = { clipboard.setText(AnnotatedString(command)) },
        refresh = { PrivilegeManager.refresh() },
        toggleShizuku = {
            if (status.connected) {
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
