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
import com.latools.privilege.BuildConfig
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.data.repository.SettingsRepository
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.getKernelVersion
import com.latools.privilege.privilegeApp
import com.latools.privilege.ui.screen.home.HomeUiState
import com.latools.privilege.ui.screen.home.SystemInfo
import com.latools.privilege.ui.screen.home.getManagerVersion
import com.latools.privilege.ui.util.checkNewVersion
import com.latools.privilege.ui.util.getSELinuxStatusRaw
import com.latools.privilege.ui.util.module.LatestVersionInfo
import com.latools.privilege.ui.util.resolveDeviceName
import com.latools.privilege.ui.util.rootAvailable

class HomeViewModel(
    private val settingsRepo: SettingsRepository = SettingsRepositoryImpl()
) : ViewModel() {

    private val _uiState = MutableStateFlow(buildState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            val baseState = withContext(Dispatchers.IO) { buildState() }
            _uiState.update { baseState }
            if (baseState.checkUpdateEnabled) {
                val latestVersionInfo = withContext(Dispatchers.IO) { checkNewVersion() }
                _uiState.update { it.copy(latestVersionInfo = latestVersionInfo) }
            }
        }
    }

    private fun buildState(): HomeUiState {
        val kernelVersion = getKernelVersion()
        val isManager = PrivilegeApi.isManager
        val privilegeStatus = PrivilegeManager.status.value
        val ksuVersion = if (isManager) PrivilegeApi.version else null
        val kernelUAPIVersion = if (isManager) PrivilegeApi.kernelUAPIVersion else null
        val managerUAPIVersion = PrivilegeApi.managerUAPIVersion
        val lkmMode = ksuVersion?.let { if (kernelVersion.isGKI()) PrivilegeApi.isLkmMode else null }
        val isRootAvailable = rootAvailable()
        val managerVersion = getManagerVersion(privilegeApp)

        return HomeUiState(
            kernelVersion = kernelVersion,
            ksuVersion = ksuVersion,
            lkmMode = lkmMode,
            isLkmBundled = lkmMode == true && PrivilegeApi.isLkmBundled,
            isManager = isManager,
            isManagerPrBuild = false,
            isKernelPrBuild = PrivilegeApi.isPrBuild,
            requiresNewKernel = isManager && PrivilegeApi.managerUAPIVersion > PrivilegeApi.kernelUAPIVersion,
            requiresNewManager = isManager && PrivilegeApi.managerUAPIVersion < PrivilegeApi.kernelUAPIVersion,
            kernelUAPIVersion = kernelUAPIVersion,
            managerUAPIVersion = managerUAPIVersion,
            isRootAvailable = isRootAvailable,
            activeBackend = privilegeStatus.activeBackend,
            backendUid = privilegeStatus.uid,
            isSafeMode = PrivilegeApi.isSafeMode,
            isLateLoadMode = PrivilegeApi.isLateLoadMode,
            checkUpdateEnabled = settingsRepo.checkUpdate,
            latestVersionInfo = LatestVersionInfo(),
            currentManagerVersionCode = managerVersion.versionCode,
            systemInfo = SystemInfo(
                kernelVersion = Os.uname().release,
                managerVersion = "${managerVersion.versionName} (${managerVersion.versionCode}-${managerUAPIVersion})",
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
