package com.latools.privilege.ui.screen.install

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.latools.privilege.R
import com.latools.privilege.ui.theme.LocalEnableBlur
import com.latools.privilege.ui.util.BlurredBar
import com.latools.privilege.ui.util.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ConvertFile
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 激活页（Miuix 风格）。
 *
 * ## 这一版改了什么，为什么改
 *
 * 上一版只有两个「会变字的按钮」：
 *
 * ```
 * [无线调试配对]        ← 未配对时
 * [通过无线调试激活]    ← 已配对后，同一个按钮换了个字
 * ```
 *
 * 用户看不出这是**两步**，也看不出点下去会发生什么（会弹一条通知要配对码），
 * 更看不出「没配对时点第 2 步会失败」。原版 Shizuku 把这两步分开讲清楚，
 * 而这里糊成了一个按钮 —— 这就是"不如原版清楚"的地方。
 *
 * 现在把两条路拆开、各写成明确的步骤：
 *
 * ```
 * 方式一 · 无线调试（无需电脑）
 *   第 1 步 · 配对    [未配对 / 已配对]  [去配对]
 *   第 2 步 · 激活    [通过无线调试激活]   ← 未配对时禁用并说明原因
 * 方式二 · 用电脑执行一次命令
 *   命令 + [复制]
 * ```
 *
 * ## 另外去掉了一个误导性的主按钮
 *
 * 上一版 Shizuku 卡片上有个「激活」按钮，但它在**未连接**时只做
 * `refresh()` + `requestPermission()` —— 既不会拉起内置服务端，也不会让任何东西
 * 变成可用。真正能把服务端拉起来的只有下面两条路（无线调试 / 电脑执行命令）。
 *
 * 所以现在：**已连接时**才显示「取消激活」，未连接时只显示两条路，
 * 不再放一个点了没反应的按钮。
 */
@Composable
internal fun ActivationScreenMiuix(
    state: ActivationState,
    onBack: () -> Unit,
    snackbarHost: SnackbarHostState,
) {
    val enableBlur = LocalEnableBlur.current
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive) Color.Transparent else colorScheme.surface

    Scaffold(
        topBar = {
            TopBar(
                onBack = onBack,
                scrollBehavior = scrollBehavior,
                backdrop = backdrop,
                barColor = barColor,
            )
        },
        popupHost = { },
        snackbarHost = {
            SnackbarHost(
                state = snackbarHost,
                modifier = Modifier.padding(bottom = 20.dp),
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(top = 12.dp)
                    .padding(horizontal = 16.dp),
                contentPadding = innerPadding,
                overscrollEffect = null,
            ) {
                item {
                    // ---- 总览说明 ----
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.activation_hint),
                                style = MiuixTheme.textStyles.body2,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }

                    // ---- Shizuku 层 ----
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    ) {
                        BasicComponent(
                            title = stringResource(R.string.activation_shizuku),
                            summary = shizukuSummary(state),
                            startAction = {
                                Icon(
                                    MiuixIcons.ConvertFile,
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.padding(end = 12.dp),
                                    contentDescription = null,
                                )
                            },
                        )

                        /*
                         * 只在 **Shizuku 层真的生效** 时给「取消激活」。
                         * 判断必须用 shizukuActive 而不是 status.connected：
                         * 后者在只激活 Dhizuku 时也为 true，会在这里多出一个
                         * "取消激活 Shizuku" 的按钮，点了还会把 Dhizuku 断掉。
                         */
                        if (state.shizukuActive) {
                            TextButton(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                text = stringResource(R.string.activation_deactivate),
                                enabled = !state.busy,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = state.toggleShizuku,
                            )
                        }

                        // ---- 方式零：用设备已有的 root，一键激活 ----
                        /*
                         * 只有"设备已 root"且"Shizuku 层还没激活"时才出现。
                         *
                         * 为什么是 shizukuActive 而不是 status.connected：
                         * 只激活了 Dhizuku 时 connected 为 true，但 Shizuku 层仍是空的，
                         * 用户依然需要这条一键路径。用 connected 会把它错误地藏起来。
                         */
                        if (state.rootAvailable && !state.shizukuActive) {
                            SectionLabel(stringResource(R.string.activation_way_root))

                            BasicComponent(
                                title = state.rootManagerName?.let {
                                    stringResource(R.string.activation_root_title, it)
                                } ?: stringResource(R.string.activation_root_title_generic),
                                summary = when {
                                    state.busy -> stringResource(R.string.activation_root_requesting)
                                    state.rootError != null ->
                                        stringResource(R.string.activation_root_failed, state.rootError)
                                    else -> stringResource(R.string.activation_root_summary)
                                },
                                onClick = if (state.busy) null else state.activateRoot,
                            )
                            TextButton(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                text = stringResource(R.string.activation_root_action),
                                enabled = !state.busy,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = state.activateRoot,
                            )
                        }

                        /*
                         * Shizuku 层已经生效时，把"怎么把它拉起来"的两条路收起来。
                         *
                         * 理由：那时它们全是多余信息 —— 已经跑起来的东西，
                         * 再让用户看"配对步骤""电脑命令"只会让页面显得又长又乱。
                         * 需要重来时先「取消激活」，这些步骤就会重新出现。
                         */
                        if (!state.shizukuActive) {
                            // ---- 方式一：无线调试，两步 ----
                            SectionLabel(stringResource(R.string.activation_way_wireless))

                        BasicComponent(
                            title = stringResource(R.string.activation_step_pair),
                            summary = when {
                                state.busy -> stringResource(R.string.activation_busy)
                                state.wirelessPaired -> stringResource(R.string.activation_pair_done)
                                else -> stringResource(R.string.activation_pair_hint)
                            },
                            onClick = if (state.wirelessPaired) null else state.activateWireless,
                            endActions = {
                                if (state.wirelessPaired) {
                                    // 已配对时不再给动作，只显示状态，避免用户重复配对
                                    Text(
                                        text = stringResource(R.string.activation_paired),
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                } else {
                                    TextButton(
                                        text = stringResource(R.string.activation_pair_action),
                                        enabled = !state.busy,
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                        onClick = state.activateWireless,
                                    )
                                }
                            },
                        )

                        BasicComponent(
                            title = stringResource(R.string.activation_step_activate),
                            /*
                             * 未配对时把「为什么不能点」写清楚。
                             * 这条文案（activation_wireless_pair_required）之前就写好了，
                             * 但从来没接到界面上 —— 于是用户只能靠点了没反应来猜。
                             */
                            summary = if (state.wirelessPaired) {
                                stringResource(R.string.activation_pair_done)
                            } else {
                                stringResource(R.string.activation_wireless_pair_required)
                            },
                            endActions = {
                                TextButton(
                                    text = stringResource(R.string.activation_wireless_activate),
                                    enabled = !state.busy && state.wirelessPaired,
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = state.activateWireless,
                                )
                            },
                        )

                        // ---- 方式二：电脑执行命令 ----
                        SectionLabel(stringResource(R.string.activation_way_adb))

                        BasicComponent(
                            title = stringResource(R.string.activation_adb_summary),
                            summary = null,
                        )
                        BasicComponent(
                            title = stringResource(R.string.activation_copy_command),
                            summary = state.command,
                            onClick = state.copyCommand,
                            endActions = {
                                IconButton(onClick = state.copyCommand) {
                                    Icon(
                                        MiuixIcons.Basic.ArrowRight,
                                        modifier = Modifier.size(16.dp),
                                        contentDescription = stringResource(R.string.activation_copy_command),
                                        tint = colorScheme.onSurfaceVariantActions,
                                    )
                                }
                            },
                        )
                        } // if (!state.shizukuActive)
                    }

                    // ---- Dhizuku 层 ----
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    ) {
                        BasicComponent(
                            title = stringResource(R.string.activation_dhizuku),
                            summary = dhizukuSummary(state),
                            startAction = {
                                Icon(
                                    MiuixIcons.ConvertFile,
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.padding(end = 12.dp),
                                    contentDescription = null,
                                )
                            },
                        )
                        TextButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            text = stringResource(
                                if (state.isDeviceOwner) R.string.activation_deactivate
                                else R.string.activation_activate_owner
                            ),
                            enabled = !state.busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                if (state.isDeviceOwner) state.deactivateOwner() else state.activateOwner()
                            },
                        )
                    }

                    // ---- device owner 被拒绝时的逐项检查 ----
                    val result = state.ownerResult
                    if (result != null && !result.success) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                        ) {
                            Column {
                                BasicComponent(
                                    title = stringResource(R.string.activation_owner_blocked),
                                    summary = null,
                                    onClick = null,
                                )
                                result.blockers.forEach { blocker ->
                                    BasicComponent(
                                        title = blocker.title,
                                        summary = blocker.detail,
                                        onClick = null,
                                    )
                                }
                            }
                        }
                    }

                    TextButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        text = stringResource(R.string.activation_refresh),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = state.refresh,
                    )
                    Spacer(
                        Modifier.height(
                            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                                WindowInsets.captionBar.asPaddingValues().calculateBottomPadding()
                        )
                    )
                }
            }
        }
    }
}

/** 卡内的分组小标题（"方式一 / 方式二"）。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        color = colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun shizukuSummary(state: ActivationState): String = when {
    // ⚠️ 必须看"是不是 Shizuku 在生效"，不能只看 connected ——
    // 只激活 Dhizuku 时 connected 也是 true，会误报 Shizuku 已激活。
    state.shizukuActive -> stringResource(R.string.activation_state_shizuku_active, state.status.uid)
    state.status.shizukuGranted -> stringResource(R.string.activation_state_shizuku_ready)
    // 用「未激活 · 需要一次 ADB 启动」而不是笼统的简介：
    // 用户此刻最需要知道的是"还差什么"，不是"这是什么"。
    else -> stringResource(R.string.activation_state_shizuku_idle)
}

@Composable
private fun dhizukuSummary(state: ActivationState): String = when {
    state.dhizukuActive -> stringResource(R.string.activation_state_owner_active)
    state.ownerResult != null && !state.ownerResult.success -> stringResource(R.string.activation_dhizuku_summary)
    else -> stringResource(R.string.activation_state_owner_idle)
}

@Composable
private fun TopBar(
    onBack: () -> Unit = {},
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
    barColor: Color,
) {
    BlurredBar(backdrop) {
        TopAppBar(
            color = barColor,
            title = stringResource(R.string.activation_title),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    val layoutDirection = LocalLayoutDirection.current
                    Icon(
                        modifier = Modifier.graphicsLayer {
                            if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                        },
                        imageVector = MiuixIcons.Back,
                        tint = colorScheme.onSurface,
                        contentDescription = null,
                    )
                }
            },
            scrollBehavior = scrollBehavior
        )
    }
}
