package com.latools.privilege.ui.screen.install

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.privilege.DeviceOwnerManager
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeStatus
import com.latools.privilege.privilege.ServerActivator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State behind the activation page (the repurposed Install page).
 *
 * Both compatibility layers are independent: each one can be activated and
 * deactivated on its own, and both at once.
 */
class ActivationState(
    val status: PrivilegeStatus,
    val isDeviceOwner: Boolean,
    val command: String,
    val busy: Boolean,
    val ownerResult: DeviceOwnerManager.ActivationResult?,
    val copyCommand: () -> Unit,
    val refresh: () -> Unit,
    val toggleShizuku: () -> Unit,
    val activateOwner: () -> Unit,
    val deactivateOwner: () -> Unit,
)

@Composable
fun rememberActivationState(): ActivationState {
    val status by PrivilegeManager.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var busy by remember { mutableStateOf(false) }
    var ownerResult by remember { mutableStateOf<DeviceOwnerManager.ActivationResult?>(null) }
    var isOwner by remember { mutableStateOf(DeviceOwnerManager.isDeviceOwner) }
    val command = remember { ServerActivator.buildStartCommand() }

    return ActivationState(
        status = status,
        isDeviceOwner = isOwner,
        command = command,
        busy = busy,
        ownerResult = ownerResult,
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
