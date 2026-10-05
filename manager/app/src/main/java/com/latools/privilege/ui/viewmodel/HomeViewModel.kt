package com.latools.privilege.ui.viewmodel

import android.os.Build
import android.system.Os
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilegeApp
import com.latools.privilege.ui.screen.home.HomeUiState
import com.latools.privilege.ui.screen.home.SystemInfo
import com.latools.privilege.ui.screen.home.getManagerVersion
import com.latools.privilege.ui.util.getSELinuxStatusRaw
import com.latools.privilege.ui.util.resolveDeviceName

class HomeViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(buildState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            val baseState = withContext(Dispatchers.IO) { buildState() }
            _uiState.update { baseState }
        }
    }

    private fun buildState(): HomeUiState {
        val isManager = PrivilegeApi.isManager
        val privilegeStatus = PrivilegeManager.status.value
        val ksuVersion = if (isManager) PrivilegeApi.version else null
        val managerVersion = getManagerVersion(privilegeApp)

        return HomeUiState(
            ksuVersion = ksuVersion,
            activeBackend = privilegeStatus.activeBackend,
            backendUid = privilegeStatus.uid,
            systemInfo = SystemInfo(
                kernelVersion = Os.uname().release,
                managerVersion = "${managerVersion.versionName} (${managerVersion.versionCode}-${PrivilegeApi.managerUAPIVersion})",
                deviceModel = resolveDeviceName(),
                fingerprint = Build.FINGERPRINT,
                selinuxStatus = getSELinuxStatusRaw(),
                seccompStatus = runCatching {
                    Os.prctl(21 /* PR_GET_SECCOMP */, 0, 0, 0, 0)
                }.getOrDefault(-1),
            ),
        )
    }
}
