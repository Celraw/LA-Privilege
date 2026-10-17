package com.latools.privilege.ui.screen.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.R
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.ui.component.material.ExpressiveScaffold
import com.latools.privilege.ui.component.material.SegmentedColumn
import com.latools.privilege.ui.component.material.SegmentedListItem
import com.latools.privilege.ui.component.material.expressiveTopAppBarColors
import com.latools.privilege.ui.component.rebootlistpopup.RebootListPopup

/**
 * 首页 = **授权总览**（Material 实现）。
 *
 * 这里原先照搬 KernelSU Manager：状态卡用 `ksuVersion != null` 判"激活"，下面挂
 * 「支持我们(捐赠)」「学习 KernelSU」两张卡，再列内核版本 / LKM 更新 / GKI 警告。
 * 本模块只走 Shizuku / Dhizuku —— 两个后端全在用户态，**内核里什么都没跑**。
 * 那些卡片不是"暂时用不上"，而是在描述一套不存在的机制：留着它们，用户会被引去
 * 研究内核版本，而真正该做的是去激活 Shizuku / 授予 device owner。
 *
 * 现在的信息层次就是"一眼看清提权状态"：
 *   1. 当前后端 + 它执行命令的身份（[StatusCard]）
 *   2. 已授权应用数量（[AuthorizedAppsCard]）
 *   3. 未就绪时的授权入口引导（[ActivationGuideCard]）
 *   4. 看护进程是否在跑（[KeepAliveCard]）
 *   5. 设备/模块信息（[SystemInfoCard]，不含内核）
 */
@Composable
fun HomePagerMaterial(
    state: HomeUiState,
    actions: HomeActions,
    bottomInnerPadding: Dp,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    ExpressiveScaffold(
        topBar = { TopBar(scrollBehavior = scrollBehavior) },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            StatusCard(
                state = state,
                actions = actions,
            )
            AuthorizedAppsCard(state = state)
            KeepAliveCard(state = state)
            // 只有还缺东西时才出现：连上了就把版面还给"总览"，不再堆引导。
            ActivationGuideCard(state = state, actions = actions)
            SystemInfoCard(systemInfo = state.systemInfo)
            Spacer(
                Modifier.height(
                    bottomInnerPadding + if (!PrivilegeApi.isFullFeatured())
                        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
                )
            )
        }
    }
}

@Composable
private fun TopBar(
    scrollBehavior: TopAppBarScrollBehavior? = null
) {
    LargeFlexibleTopAppBar(
        title = { Text(stringResource(R.string.app_name)) },
        actions = { RebootListPopup() },
        colors = expressiveTopAppBarColors(),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        scrollBehavior = scrollBehavior
    )
}

/**
 * 后端状态：哪个后端、以什么身份跑。
 *
 * 整张卡可点，点了进激活页 —— 因为"看到状态不对"之后的下一步动作永远是
 * "去激活/去授权"，把入口放在状态本身比让用户自己找更直接。
 */
@Composable
private fun StatusCard(
    state: HomeUiState,
    actions: HomeActions,
) {
    val connected = state.connected

    val containerColor = if (connected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = MaterialTheme.colorScheme.contentColorFor(containerColor)

    val statusIcon = if (connected) Icons.Rounded.CheckCircle else Icons.Rounded.Block
    // 连上就报后端自己的名字（Shizuku / Dhizuku），没连上就明说"未激活"。
    // 不再有 KernelSU 那个 `ksuVersion` 判据 —— 见文件头 KDoc。
    val statusTitle = if (connected && state.activeBackend != PrivilegeBackend.NONE) {
        state.activeBackend.displayName
    } else {
        stringResource(R.string.home_not_activated)
    }
    val statusSummary = when (state.activeBackend) {
        /*
         * uid 0 说明服务端是借设备已有 root 拉起来的（激活页的「用 Root 一键激活」），
         * 这时说"以 ADB shell 身份执行"就是错的。
         */
        PrivilegeBackend.SHIZUKU -> stringResource(
            if (state.backendUid == 0) R.string.home_backend_role_root
            else R.string.home_backend_role_shizuku,
            state.backendUid,
        )
        PrivilegeBackend.DHIZUKU -> stringResource(R.string.home_backend_role_dhizuku, state.backendUid)
        PrivilegeBackend.NONE -> stringResource(R.string.home_backend_role_none)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.large,
        onClick = { actions.onInstallClick() }
    ) {
        ListItem(
            modifier = Modifier,
            leadingContent = {
                Icon(statusIcon, contentDescription = statusTitle)
            },
            trailingContent = null,
            overlineContent = null,
            supportingContent = {
                Column {
                    Text(
                        text = statusSummary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    // 后端自报的版本只在连上后才有意义；未连接时显示它是误导。
                    state.backendVersion?.let { version ->
                        Text(
                            text = stringResource(R.string.home_working_version, version),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!connected) {
                        // 状态卡本身就是入口，这里明确写出"可以点"。
                        Text(
                            text = stringResource(R.string.home_click_to_activate),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            },
            verticalAlignment = Alignment.CenterVertically,
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent,
                contentColor = contentColor,
                leadingContentColor = contentColor,
                trailingContentColor = contentColor,
                supportingContentColor = contentColor.copy(alpha = 0.7f)
            ),
            elevation = ListItemDefaults.elevation(),
            content = {
                Text(
                    text = statusTitle,
                    style = MaterialTheme.typography.titleMediumEmphasized
                )
            },
        )
    }
}

/**
 * 已授权应用数量 —— 总览里的核心数字。
 *
 * 只显示数字、不做跳转：底部导航已经有一个专门的"已授权应用"页，
 * 在这里再挂一条导航会和状态卡的入口抢注意力，也让本页多一层耦合。
 */
@Composable
private fun AuthorizedAppsCard(
    state: HomeUiState,
    modifier: Modifier = Modifier,
) {
    SegmentedColumn(modifier = modifier.fillMaxWidth()) {
        item {
            SegmentedListItem(
                headlineContent = { Text(stringResource(R.string.granted_apps)) },
                leadingContent = {
                    Icon(Icons.Filled.Shield, stringResource(R.string.granted_apps))
                },
                trailingContent = {
                    Text(
                        text = state.grantedAppCount.toString(),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                },
            )
        }
    }
}

/**
 * 看护进程状态。
 *
 * 模块的保活分两层，这里报的是**决定性的一层**：uid 2000 的 shell 看护
 * （KeepAliveManager）。应用内的双进程互拉挡得住 `kill -9` 和清后台，但挡不住
 * 真正的 `am force-stop`；只有 shell 看护能把被 force-stop 的应用拉回来。
 * 所以"看护在不在"就等于"它还在不在保护我"，而不是一句泛泛的健康声明。
 */
@Composable
private fun KeepAliveCard(
    state: HomeUiState,
    modifier: Modifier = Modifier,
) {
    val running = state.keepAliveRunning
    // 运行/未运行只靠图标着色区分，卡片容器沿用列表默认配色 ——
    // 这样它和相邻两张卡在视觉上属于同一组，不会被误读成"又一个状态大卡"。
    val accent = if (running) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }

    SegmentedColumn(modifier = modifier.fillMaxWidth()) {
        item {
            SegmentedListItem(
                headlineContent = { Text(stringResource(R.string.keep_alive_guard_text)) },
                supportingContent = {
                    Text(
                        if (running) {
                            stringResource(R.string.keep_alive_title)
                        } else {
                            stringResource(R.string.home_not_activated)
                        }
                    )
                },
                leadingContent = {
                    Icon(
                        imageVector = if (running) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = accent,
                    )
                },
            )
        }
    }
}

/**
 * 授权入口引导：把"还缺哪一步"直接摆出来。
 *
 * 只在对应那一层**还没就绪**时显示该行。两个后端互相独立（可以只用其中一个），
 * 所以这里必须分开判：Shizuku 要的是"ADB 启动服务端并授权"，Dhizuku 要的是
 * "成为设备所有者"，用户点进去之后的下一步完全不同。两个都就绪时整张卡消失。
 */
@Composable
private fun ActivationGuideCard(
    state: HomeUiState,
    actions: HomeActions,
    modifier: Modifier = Modifier,
) {
    val needsShizuku = !state.shizukuGranted
    val needsDhizuku = !state.dhizukuGranted
    if (!needsShizuku && !needsDhizuku) return

    SegmentedColumn(modifier = modifier.fillMaxWidth()) {
        if (needsShizuku) {
            item {
                SegmentedListItem(
                    onClick = { actions.onInstallClick() },
                    headlineContent = { Text(stringResource(R.string.activation_shizuku)) },
                    supportingContent = { Text(stringResource(R.string.activation_shizuku_summary)) },
                    leadingContent = {
                        Icon(Icons.Rounded.Terminal, stringResource(R.string.activation_shizuku))
                    },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                )
            }
        }
        if (needsDhizuku) {
            item {
                SegmentedListItem(
                    onClick = { actions.onInstallClick() },
                    headlineContent = { Text(stringResource(R.string.activation_dhizuku)) },
                    supportingContent = { Text(stringResource(R.string.activation_dhizuku_summary)) },
                    leadingContent = {
                        Icon(Icons.Filled.Security, stringResource(R.string.activation_dhizuku))
                    },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                )
            }
        }
    }
}

/**
 * 设备与模块信息。
 *
 * **不再有内核版本**：Shizuku / Dhizuku 都不依赖内核模块，内核版本高低不影响
 * 本模块的任何能力。SELinux / Seccomp 留着是因为它们描述的是**应用自身沙箱**的
 * 约束，而 shell 命令正是在这个沙箱边上执行 —— 排障时有用。
 */
@Composable
private fun SystemInfoCard(
    systemInfo: SystemInfo,
    modifier: Modifier = Modifier,
) {
    @Composable
    fun InfoCardItem(
        icon: ImageVector,
        label: String,
        content: String,
        modifier: Modifier = Modifier,
    ) {
        SegmentedListItem(
            modifier = modifier,
            headlineContent = { Text(text = label, style = MaterialTheme.typography.bodyLarge) },
            leadingContent = { Icon(imageVector = icon, contentDescription = label) },
            supportingContent = {
                Text(
                    text = content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }

    val selinuxDisplay = when (systemInfo.selinuxStatus) {
        "Enforcing" -> stringResource(R.string.selinux_status_enforcing)
        "Permissive" -> stringResource(R.string.selinux_status_permissive)
        "Disabled" -> stringResource(R.string.selinux_status_disabled)
        else -> stringResource(R.string.selinux_status_unknown)
    }
    val seccompDisplay = when (systemInfo.seccompStatus) {
        -1 -> stringResource(R.string.seccomp_status_not_supported)
        0 -> stringResource(R.string.seccomp_status_disabled)
        1 -> stringResource(R.string.seccomp_status_strict)
        2 -> stringResource(R.string.seccomp_status_filter)
        else -> stringResource(R.string.seccomp_status_unknown)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                InfoCardItem(
                    icon = Icons.Filled.Tag,
                    label = stringResource(R.string.home_manager_version),
                    content = systemInfo.managerVersion,
                )
            }
            item {
                InfoCardItem(
                    icon = Icons.Filled.Smartphone,
                    label = stringResource(R.string.home_device_model),
                    content = systemInfo.deviceModel,
                )
            }
            item {
                InfoCardItem(
                    icon = Icons.Filled.Fingerprint,
                    label = stringResource(R.string.home_fingerprint),
                    content = systemInfo.fingerprint,
                )
            }
        }
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                InfoCardItem(
                    icon = Icons.Filled.Security,
                    label = stringResource(R.string.home_selinux_status),
                    content = selinuxDisplay,
                )
            }
            item {
                InfoCardItem(
                    icon = Icons.Filled.FilterList,
                    label = stringResource(R.string.home_seccomp_status),
                    content = seccompDisplay,
                )
            }
        }
    }
}

private val previewSystemInfo = SystemInfo(
    managerVersion = "3.0.0 (30000)",
    deviceModel = "Google Pixel 6 Pro",
    fingerprint = "google/raven/raven:14/AP1A.240305.019:user/release-keys",
    selinuxStatus = "Enforcing",
    seccompStatus = 2
)

private fun previewConnectedState(
    backend: PrivilegeBackend = PrivilegeBackend.SHIZUKU,
    selinuxStatus: String = "Enforcing",
) = HomeUiState(
    activeBackend = backend,
    backendUid = 2000,
    backendVersion = "13.5.4",
    shizukuInstalled = true,
    shizukuRunning = true,
    shizukuGranted = true,
    dhizukuAvailable = true,
    dhizukuGranted = true,
    grantedAppCount = 3,
    keepAliveRunning = true,
    systemInfo = previewSystemInfo.copy(selinuxStatus = selinuxStatus),
)

private fun previewDisconnectedState(
    selinuxStatus: String = "Enforcing",
) = HomeUiState(
    activeBackend = PrivilegeBackend.NONE,
    shizukuInstalled = true,
    shizukuRunning = false,
    shizukuGranted = false,
    dhizukuAvailable = false,
    dhizukuGranted = false,
    grantedAppCount = 0,
    keepAliveRunning = false,
    systemInfo = previewSystemInfo.copy(selinuxStatus = selinuxStatus),
)

@Preview(name = "Home Activated", showBackground = true)
@Composable
private fun HomeScreenActivatedPreview() {
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        StatusCard(state = previewConnectedState(), actions = HomeActions({}))
        AuthorizedAppsCard(state = previewConnectedState())
        KeepAliveCard(state = previewConnectedState())
        SystemInfoCard(systemInfo = previewSystemInfo)
    }
}

@Preview(name = "Home Not Activated", showBackground = true)
@Composable
private fun HomeScreenNotActivatedPreview() {
    val state = previewDisconnectedState()
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        StatusCard(state = state, actions = HomeActions({}))
        AuthorizedAppsCard(state = state)
        KeepAliveCard(state = state)
        ActivationGuideCard(state = state, actions = HomeActions({}))
        SystemInfoCard(systemInfo = previewSystemInfo)
    }
}
