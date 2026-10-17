package com.latools.privilege.ui.screen.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.R
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.ui.component.rebootlistpopup.RebootListPopupMiuix
import com.latools.privilege.ui.theme.LocalEnableBlur
import com.latools.privilege.ui.theme.isInDarkTheme
import com.latools.privilege.ui.util.BlurredBar
import com.latools.privilege.ui.util.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 首页 = **授权总览**（Miuix 实现）。
 *
 * 与 [HomePagerMaterial] 保持同样的信息层次，只是换了 Miuix 的组件。
 * 原先这里是 KernelSU 那套「支持我们(捐赠) / 学习 KernelSU / GKI 警告 / LKM 更新 /
 * 内核版本」—— 全部删掉，理由见 [HomePagerMaterial] 的 KDoc 与 [HomeUiState]。
 */
@Composable
fun HomePagerMiuix(
    state: HomeUiState,
    actions: HomeActions,
    bottomInnerPadding: Dp,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive) Color.Transparent else colorScheme.surface
    Scaffold(
        topBar = {
            TopBar(
                scrollBehavior = scrollBehavior,
                backdrop = backdrop,
                barColor = barColor,
            )
        },
        popupHost = { },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    ) { innerPadding ->
        Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(horizontal = 12.dp),
                contentPadding = innerPadding,
                overscrollEffect = null,
            ) {
                item {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StatusCard(
                            state = state,
                            actions = actions,
                        )
                        AuthorizedAppsCard(
                            state = state,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        KeepAliveCard(
                            state = state,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        // 只有还缺东西时才出现：连上了就把版面还给"总览"。
                        ActivationGuideCard(
                            state = state,
                            actions = actions,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SystemInfoCard(
                            systemInfo = state.systemInfo,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(
                            Modifier.height(
                                bottomInnerPadding + if (!PrivilegeApi.isFullFeatured())
                                    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    BlurredBar(backdrop) {
        TopAppBar(
            color = barColor,
            title = stringResource(R.string.app_name),
            actions = {
                RebootListPopupMiuix()
            },
            scrollBehavior = scrollBehavior
        )
    }
}

/**
 * 后端状态：哪个后端、以什么身份跑。
 *
 * 连上时用大字 + 强调底色，让人一眼看到"现在是谁在替我执行命令"；没连上时退回
 * 普通的错误提示卡，并把"可以点"写出来 —— 这张卡本身就是授权/激活入口。
 */
@Composable
private fun StatusCard(
    state: HomeUiState,
    actions: HomeActions,
) {
    Column {
        if (state.connected) {
            val workingText = when (state.activeBackend) {
                PrivilegeBackend.NONE -> stringResource(id = R.string.home_backend_none)
                else -> state.activeBackend.displayName
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = when {
                            isDynamicColor -> colorScheme.secondaryContainer
                            isInDarkTheme() -> Color(0xFF1A3825)
                            else -> Color(0xFFDFFAE4)
                        }
                    ),
                    onClick = { actions.onInstallClick() },
                    pressFeedbackType = PressFeedbackType.Tilt
                ) {
                    Box {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .offset(27.dp, 31.dp),
                            contentAlignment = Alignment.BottomEnd
                        ) {
                            Icon(
                                modifier = Modifier.size(110.dp),
                                imageVector = Icons.Rounded.CheckCircleOutline,
                                tint = if (isDynamicColor) {
                                    colorScheme.primary.copy(alpha = 0.8f)
                                } else {
                                    Color(0xFF36D167)
                                },
                                contentDescription = null
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp, 14.dp),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Column {
                                Text(
                                    text = workingText,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    text = when (state.activeBackend) {
                                        /*
                                         * uid 0 说明服务端是借设备已有 root 拉起来的
                                         * （激活页的「用 Root 一键激活」），
                                         * 这时说"以 ADB shell 身份执行"就是错的。
                                         */
                                        PrivilegeBackend.SHIZUKU -> stringResource(
                                            if (state.backendUid == 0) R.string.home_backend_role_root
                                            else R.string.home_backend_role_shizuku,
                                            state.backendUid,
                                        )
                                        PrivilegeBackend.DHIZUKU -> stringResource(
                                            R.string.home_backend_role_dhizuku, state.backendUid
                                        )
                                        PrivilegeBackend.NONE -> stringResource(
                                            R.string.home_backend_role_none
                                        )
                                    },
                                    fontSize = 15.sp,
                                )
                                // 后端版本只在连上后才有意义。
                                state.backendVersion?.let { version ->
                                    Text(
                                        text = stringResource(R.string.home_working_version, version),
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Card(
                onClick = { actions.onInstallClick() },
                pressFeedbackType = PressFeedbackType.Tilt
            ) {
                BasicComponent(
                    title = stringResource(R.string.home_not_activated),
                    summary = stringResource(R.string.home_backend_role_none),
                    startAction = {
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            stringResource(R.string.home_not_activated),
                            modifier = Modifier.padding(end = 16.dp),
                            tint = colorScheme.onBackground,
                        )
                    }
                )
            }
        }
    }
}

/**
 * 已授权应用数量 —— 总览里的核心数字。
 *
 * 数字放在尾部而不是新开一行：这一页是"总览"，要的是一眼扫完，
 * 不是把授权应用列表再搬一遍（那个列表在底部导航的独立页里）。
 */
@Composable
private fun AuthorizedAppsCard(
    state: HomeUiState,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        BasicComponent(
            title = stringResource(R.string.granted_apps),
            startAction = {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = stringResource(R.string.granted_apps),
                    modifier = Modifier.padding(end = 12.dp),
                    tint = colorScheme.onBackground,
                )
            },
            endActions = {
                Text(
                    text = state.grantedAppCount.toString(),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onBackground,
                )
            },
        )
    }
}

/**
 * 看护进程状态。
 *
 * 报的是 uid 2000 的 shell 看护（KeepAliveManager）—— 只有它扛得住真正的
 * `am force-stop`，所以它才是"看护真的在保护我"的证据。
 */
@Composable
private fun KeepAliveCard(
    state: HomeUiState,
    modifier: Modifier = Modifier,
) {
    val running = state.keepAliveRunning

    Card(modifier = modifier) {
        BasicComponent(
            title = stringResource(R.string.keep_alive_guard_text),
            summary = if (running) {
                stringResource(R.string.keep_alive_title)
            } else {
                stringResource(R.string.home_not_activated)
            },
            startAction = {
                Icon(
                    imageVector = if (running) Icons.Rounded.CheckCircleOutline else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 12.dp),
                    tint = if (running) colorScheme.primary else colorScheme.error,
                )
            },
        )
    }
}

/**
 * 授权入口引导：把"还缺哪一步"直接摆出来。
 *
 * 两个后端互相独立，所以分开判：Shizuku 要的是"ADB 启动服务端并授权"，
 * Dhizuku 要的是"成为设备所有者"，点进去之后的下一步完全不同。
 * 两个都就绪时整张卡不出现。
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

    Card(modifier = modifier) {
        if (needsShizuku) {
            ArrowPreference(
                title = stringResource(R.string.activation_shizuku),
                summary = stringResource(R.string.activation_shizuku_summary),
                startAction = {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = stringResource(R.string.activation_shizuku),
                        modifier = Modifier.padding(end = 6.dp),
                        tint = colorScheme.onBackground,
                    )
                },
                onClick = actions.onInstallClick,
            )
        }
        if (needsDhizuku) {
            ArrowPreference(
                title = stringResource(R.string.activation_dhizuku),
                summary = stringResource(R.string.activation_dhizuku_summary),
                startAction = {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = stringResource(R.string.activation_dhizuku),
                        modifier = Modifier.padding(end = 6.dp),
                        tint = colorScheme.onBackground,
                    )
                },
                onClick = actions.onInstallClick,
            )
        }
    }
}

/**
 * 设备与模块信息。
 *
 * **不再有内核版本**：Shizuku / Dhizuku 都不依赖内核模块。SELinux / Seccomp 留着，
 * 是因为它们描述的是应用自身沙箱的约束，而 shell 命令就在这个沙箱边上执行 —— 排障有用。
 */
@Composable
private fun SystemInfoCard(
    systemInfo: SystemInfo,
    modifier: Modifier = Modifier,
) {
    @Composable
    fun InfoText(
        icon: ImageVector,
        title: String,
        content: String,
        bottomPadding: Dp = 24.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = bottomPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(24.dp),
                tint = colorScheme.onSurface,
            )
            Column {
                Text(
                    text = title,
                    fontSize = MiuixTheme.textStyles.headline1.fontSize,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Text(
                    text = content,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                InfoText(
                    icon = Icons.Filled.Tag,
                    title = stringResource(R.string.home_manager_version),
                    content = systemInfo.managerVersion,
                )
                InfoText(
                    icon = Icons.Filled.Smartphone,
                    title = stringResource(R.string.home_device_model),
                    content = systemInfo.deviceModel,
                )
                InfoText(
                    icon = Icons.Filled.Fingerprint,
                    title = stringResource(R.string.home_fingerprint),
                    content = systemInfo.fingerprint,
                    bottomPadding = 0.dp,
                )
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                InfoText(
                    icon = Icons.Filled.Security,
                    title = stringResource(R.string.home_selinux_status),
                    content = selinuxDisplay,
                )
                InfoText(
                    icon = Icons.Filled.FilterList,
                    title = stringResource(R.string.home_seccomp_status),
                    content = seccompDisplay,
                    bottomPadding = 0.dp,
                )
            }
        }
    }
}

private val previewSystemInfo = SystemInfo(
    managerVersion = "3.0.0 (30000)",
    deviceModel = "Xiaomi 17 Pro Max",
    fingerprint = "Xiaomi/popsicle/popsicle:16/BQ2A.250705.001-BP2A.250605.031.A3/OS3.0.313.0.WPBCNXM:user/release-keys",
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
        modifier = Modifier.padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(state = previewConnectedState(), actions = HomeActions({}))
        AuthorizedAppsCard(state = previewConnectedState(), modifier = Modifier.fillMaxWidth())
        KeepAliveCard(state = previewConnectedState(), modifier = Modifier.fillMaxWidth())
        SystemInfoCard(systemInfo = previewSystemInfo, modifier = Modifier.fillMaxWidth())
    }
}

@Preview(name = "Home Not Activated", showBackground = true)
@Composable
private fun HomeScreenNotActivatedPreview() {
    val state = previewDisconnectedState()
    Column(
        modifier = Modifier.padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(state = state, actions = HomeActions({}))
        AuthorizedAppsCard(state = state, modifier = Modifier.fillMaxWidth())
        KeepAliveCard(state = state, modifier = Modifier.fillMaxWidth())
        ActivationGuideCard(state = state, actions = HomeActions({}), modifier = Modifier.fillMaxWidth())
        SystemInfoCard(systemInfo = previewSystemInfo, modifier = Modifier.fillMaxWidth())
    }
}
