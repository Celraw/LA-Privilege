package com.latools.privilege.ui.screen.install

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.latools.privilege.R
import com.latools.privilege.ui.component.material.ExpressiveScaffold
import com.latools.privilege.ui.component.material.SegmentedColumn
import com.latools.privilege.ui.component.material.SegmentedListItem
import com.latools.privilege.ui.component.material.TopBarBackButton
import com.latools.privilege.ui.component.material.expressiveTopAppBarColors

/**
 * 激活页（Material 风格）。
 *
 * 与 Miuix 版**逐项对齐**：同样是「总览说明 → Shizuku 两步 → 电脑命令 → Dhizuku」，
 * 改动原因见 `InstallMiuix.kt` 顶部的长注释（一句话：把糊成一个按钮的
 * "配对/激活" 两步拆开讲清楚，并去掉未连接时那个点了没反应的「激活」）。
 *
 * 两套皮肤必须保持一致 —— 只在其中一侧修，等于给一半用户保留了旧问题。
 */
@Composable
internal fun ActivationScreenMaterial(
    state: ActivationState,
    onBack: () -> Unit,
    snackbarHost: androidx.compose.material3.SnackbarHostState,
) {
    ExpressiveScaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.activation_title)) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                colors = expressiveTopAppBarColors(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // ---- 总览说明 ----
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedListItem(
                            headlineContent = {
                                Text(
                                    text = stringResource(R.string.activation_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    },
                ),
            )

            // ---- Shizuku 兼容层 ----
            SectionLabel(stringResource(R.string.activation_shizuku))
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = buildList {
                    add({
                        SegmentedListItem(
                            leadingContent = { Icon(Icons.Filled.Security, null) },
                            headlineContent = { Text(shizukuSummary(state)) },
                            trailingContent = {
                                if (state.busy) {
                                    CircularProgressIndicator(Modifier.padding(8.dp))
                                }
                            },
                        )
                    })
                    // 只在 Shizuku 层真的生效时给「取消激活」。
                    // 必须用 shizukuActive 而不是 status.connected：
                    // 后者在只激活 Dhizuku 时也为 true，会多出一个
                    // "取消激活 Shizuku" 的按钮，点了还会把 Dhizuku 断掉。
                    if (state.shizukuActive) {
                        add({
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.activation_deactivate)) },
                                onClick = state.toggleShizuku,
                            )
                        })
                    }
                },
            )

            // ---- 方式零：用设备已有的 root，一键激活 ----
            /*
             * 只有"设备已 root"且"Shizuku 层还没激活"时才出现。
             * 用 shizukuActive 而不是 status.connected：只激活 Dhizuku 时
             * connected 也为 true，但 Shizuku 层仍是空的，这条一键路径依然需要。
             */
            if (state.rootAvailable && !state.shizukuActive) {
                SectionLabel(stringResource(R.string.activation_way_root))
                SegmentedColumn(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                    content = listOf(
                        {
                            SegmentedListItem(
                                headlineContent = {
                                    Text(
                                        state.rootManagerName?.let {
                                            stringResource(R.string.activation_root_title, it)
                                        } ?: stringResource(R.string.activation_root_title_generic),
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        when {
                                            state.busy -> stringResource(R.string.activation_root_requesting)
                                            state.rootError != null ->
                                                stringResource(R.string.activation_root_failed, state.rootError)
                                            else -> stringResource(R.string.activation_root_summary)
                                        },
                                    )
                                },
                                trailingContent = {
                                    if (state.busy) {
                                        CircularProgressIndicator(Modifier.padding(8.dp))
                                    } else {
                                        TextButton(onClick = state.activateRoot) {
                                            Text(stringResource(R.string.activation_root_action))
                                        }
                                    }
                                },
                            )
                        },
                    ),
                )
            }

            /*
             * Shizuku 层已经生效时，把"怎么把它拉起来"的两条路收起来：
             * 已经跑起来的东西再让用户看配对步骤/电脑命令，只会让页面又长又乱。
             * 需要重来时先「取消激活」，这些步骤会重新出现。
             */
            if (!state.shizukuActive) {
                // ---- 方式一：无线调试（两步）----
                SectionLabel(stringResource(R.string.activation_way_wireless))
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedListItem(
                            headlineContent = { Text(stringResource(R.string.activation_step_pair)) },
                            supportingContent = {
                                Text(
                                    when {
                                        state.busy -> stringResource(R.string.activation_busy)
                                        state.wirelessPaired -> stringResource(R.string.activation_pair_done)
                                        else -> stringResource(R.string.activation_pair_hint)
                                    },
                                )
                            },
                            trailingContent = {
                                if (state.wirelessPaired) {
                                    Text(
                                        text = stringResource(R.string.activation_paired),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    TextButton(
                                        onClick = state.activateWireless,
                                        enabled = !state.busy,
                                    ) {
                                        Text(stringResource(R.string.activation_pair_action))
                                    }
                                }
                            },
                        )
                    },
                    {
                        SegmentedListItem(
                            headlineContent = { Text(stringResource(R.string.activation_step_activate)) },
                            /*
                             * 未配对时把「为什么不能点」写清楚。
                             * 这条文案之前就写好了但从未接到界面 ——
                             * 用户只能靠"点了没反应"去猜。
                             */
                            supportingContent = {
                                Text(
                                    if (state.wirelessPaired) {
                                        stringResource(R.string.activation_pair_done)
                                    } else {
                                        stringResource(R.string.activation_wireless_pair_required)
                                    },
                                )
                            },
                            trailingContent = {
                                TextButton(
                                    onClick = state.activateWireless,
                                    enabled = !state.busy && state.wirelessPaired,
                                ) {
                                    Text(stringResource(R.string.activation_wireless_activate))
                                }
                            },
                        )
                    },
                ),
            )

                // ---- 方式二：电脑执行命令 ----
                SectionLabel(stringResource(R.string.activation_way_adb))
                SegmentedColumn(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                    content = listOf(
                        {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.activation_adb_summary)) },
                            )
                        },
                        {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.activation_copy_command)) },
                                supportingContent = {
                                    Text(text = state.command, fontFamily = FontFamily.Monospace)
                                },
                                trailingContent = {
                                    TextButton(onClick = state.copyCommand) {
                                        Text(stringResource(R.string.activation_copy_command))
                                    }
                                },
                            )
                        },
                    ),
                )
            } // if (!state.shizukuActive)

            // ---- Dhizuku 兼容层 ----
            SectionLabel(stringResource(R.string.activation_dhizuku))
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedListItem(
                            leadingContent = { Icon(Icons.Filled.Badge, null) },
                            headlineContent = { Text(dhizukuSummary(state)) },
                            trailingContent = {
                                if (state.busy) {
                                    CircularProgressIndicator(Modifier.padding(8.dp))
                                } else {
                                    TextButton(
                                        onClick = {
                                            if (state.isDeviceOwner) state.deactivateOwner()
                                            else state.activateOwner()
                                        },
                                    ) {
                                        Text(
                                            stringResource(
                                                if (state.isDeviceOwner) R.string.activation_deactivate
                                                else R.string.activation_activate_owner
                                            )
                                        )
                                    }
                                }
                            },
                        )
                    },
                ),
            )

            // ---- device owner 被拒绝时的逐项检查 ----
            state.ownerResult?.let { result ->
                if (!result.success) {
                    SegmentedColumn(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                        title = stringResource(R.string.activation_owner_blocked),
                        content = result.blockers.map { blocker ->
                            {
                                SegmentedListItem(
                                    headlineContent = { Text(blocker.title) },
                                    supportingContent = { Text(blocker.detail) },
                                )
                            }
                        },
                    )
                }
            }

            TextButton(
                onClick = state.refresh,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
            ) {
                Text(stringResource(R.string.activation_refresh))
            }
        }
    }
}

/** 分组小标题（"方式一 / 方式二"），与 Miuix 版的 SectionLabel 对应。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun shizukuSummary(state: ActivationState): String = when {
    // ⚠️ 必须看"是不是 Shizuku 在生效"，不能只看 connected ——
    // 只激活 Dhizuku 时 connected 也是 true，会误报 Shizuku 已激活。
    state.shizukuActive -> stringResource(R.string.activation_state_shizuku_active, state.status.uid)
    state.status.shizukuGranted -> stringResource(R.string.activation_state_shizuku_ready)
    // 用「未激活 · 需要一次 ADB 启动」而不是笼统简介：此刻用户最需要知道"还差什么"
    else -> stringResource(R.string.activation_state_shizuku_idle)
}

@Composable
private fun dhizukuSummary(state: ActivationState): String = when {
    state.dhizukuActive -> stringResource(R.string.activation_state_owner_active)
    state.ownerResult != null && !state.ownerResult.success -> stringResource(R.string.activation_dhizuku_summary)
    else -> stringResource(R.string.activation_state_owner_idle)
}
