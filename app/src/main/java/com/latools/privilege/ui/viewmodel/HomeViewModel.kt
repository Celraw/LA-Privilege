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
import com.latools.privilege.privilege.KeepAliveManager
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilegeApp
import com.latools.privilege.ui.screen.home.HomeUiState
import com.latools.privilege.ui.screen.home.SystemInfo
import com.latools.privilege.ui.screen.home.getManagerVersion
import com.latools.privilege.ui.util.getSELinuxStatusRaw
import com.latools.privilege.ui.util.resolveDeviceName

class HomeViewModel : ViewModel() {

    /*
     * ⚠️ 初始状态必须是"轻量"的。
     *
     * ViewModel 在主线程构造，而 buildState() 里有两件重活：
     *   · getSELinuxStatusRaw() —— 走 Shizuku 执行 `getenforce`（一次 IPC + 进程启动）
     *   · getSuperuserCount()   —— getInstalledPackages() + 对每个声明了后端权限的应用 IPC
     * 直接在主线程跑，进首页就会明显卡一下。所以先用占位值把界面撑起来，
     * 真实数据在 init 的后台刷新里补齐（[refresh] 已经在 Dispatchers.IO 上执行）。
     */
    private val _uiState = MutableStateFlow(buildState(initial = true))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val baseState = withContext(Dispatchers.IO) { buildState() }
            _uiState.update { baseState }
        }
    }

    /**
     * @param initial 为 true 时跳过需要 IPC/shell 的字段，只做本地廉价读取
     */
    private fun buildState(initial: Boolean = false): HomeUiState {
        val privilegeStatus = PrivilegeManager.status.value
        val managerVersion = getManagerVersion(privilegeApp)

        return HomeUiState(
            /*
             * 这里不再有 ksuVersion / kernelVersion 两个字段。
             *
             * 首页原先拿 `ksuVersion != null` 当"已激活"的判据，并展示内核版本。
             * 但本模块只走 Shizuku / Dhizuku，两个后端都在用户态 —— 没有任何东西
             * 跑在内核里，也就没有"内核版本够不够"这回事。留着一个永远问不出答案的
             * 判据，只会让用户以为还得去配内核模块。
             *
             * 现在唯一的状态来源是 PrivilegeManager 真实的连接状态。
             */
            activeBackend = privilegeStatus.activeBackend,
            backendUid = privilegeStatus.uid,
            backendVersion = privilegeStatus.backendVersion,
            shizukuInstalled = privilegeStatus.shizukuInstalled,
            shizukuRunning = privilegeStatus.shizukuRunning,
            shizukuGranted = privilegeStatus.shizukuGranted,
            dhizukuAvailable = privilegeStatus.dhizukuAvailable,
            dhizukuGranted = privilegeStatus.dhizukuGranted,
            grantedAppCount = if (initial) 0 else PrivilegeApi.getSuperuserCount(),
            /*
             * 看护报的是 uid 2000 的 shell 看护（KeepAliveManager）有没有被下发成功。
             *
             * 刻意不报应用内的双进程互拉（KeepAliveGuardService）：那一层只能在
             * 同一 uid 内互拉，扛不住真正的 `am force-stop`；只有 shell 看护能把它
             * 拉回来。所以它才是"看护真的在保护我"的证据，报另一层等于把话说满。
             */
            keepAliveRunning = runCatching { KeepAliveManager.isRunning }.getOrDefault(false),
            systemInfo = SystemInfo(
                managerVersion = "${managerVersion.versionName} (${managerVersion.versionCode}-${PrivilegeApi.managerUAPIVersion})",
                deviceModel = resolveDeviceName(),
                fingerprint = Build.FINGERPRINT,
                // `getenforce` 要经 Shizuku 执行，首帧不等它
                selinuxStatus = if (initial) "Unknown" else getSELinuxStatusRaw(),
                seccompStatus = runCatching {
                    Os.prctl(21 /* PR_GET_SECCOMP */, 0, 0, 0, 0)
                }.getOrDefault(-1),
            ),
        )
    }
}
