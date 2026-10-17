package com.latools.privilege.ui.screen.superuser

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import com.latools.privilege.data.model.AppInfo
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.ui.component.SearchStatus
import com.latools.privilege.ui.viewmodel.AppSortConfig

@Immutable
data class GroupedApps(
    val uid: Int,
    val apps: List<AppInfo>,
    val primary: AppInfo,
    val anyAllowSu: Boolean,
    val anyCustom: Boolean,
    /*
     * 这里原有 `shouldUmount: Boolean` —— 表示"该应用需要卸载命名空间里的内核模块"，
     * 它在 Shizuku/Dhizuku 路径下恒为 false（没有任何东西挂载到应用命名空间），
     * 对应的 "UMOUNT" 状态标签因此**永远不会显示**。连同 PrivilegeApi.uidShouldUmount
     * 一起删掉了：留一个永远为 false 的标志，会让读代码的人以为这个状态真的可能发生。
     */
    val ownerName: String? = null,
    val matchedIdentifiers: Set<String> = emptySet(),
    /** Backends any app in this group currently holds. */
    val grantedBackends: Set<PrivilegeBackend> = emptySet(),
)

@Stable
data class SuperUserUiState(
    val isRefreshing: Boolean = false,
    val hasLoaded: Boolean = false,
    val groupedApps: List<GroupedApps> = emptyList(),
    val recentlyInstalledResults: List<GroupedApps> = emptyList(),
    val userIds: List<Int> = emptyList(),
    val searchStatus: SearchStatus = SearchStatus(""),
    val searchResults: List<GroupedApps> = emptyList(),
    val showSystemApps: Boolean = false,
    val showOnlyPrimaryUserApps: Boolean = false,
    val sortConfig: AppSortConfig = AppSortConfig(),
    val error: Throwable? = null
)

@Immutable
data class SuperUserActions(
    val onRefresh: () -> Unit,
    val onSearchTextChange: (String) -> Unit,
    val onSearchStatusChange: (SearchStatus) -> Unit,
    val onClearSearch: () -> Unit,
    val onToggleShowSystemApps: () -> Unit,
    val onToggleShowOnlyPrimaryUserApps: () -> Unit,
    val onUpdateSortConfig: (AppSortConfig) -> Unit,
    val onOpenProfile: (GroupedApps) -> Unit,
)

@Immutable
data class StatusMeta(
    val label: String,
    val bg: Color,
    val fg: Color
)
