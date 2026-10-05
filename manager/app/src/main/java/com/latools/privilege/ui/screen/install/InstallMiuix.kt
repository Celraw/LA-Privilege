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
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ConvertFile
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * Activation page, built from the KernelSU Install page: same Scaffold, same
 * TopBar, same Card + BasicComponent entries — only the content changed from
 * "install the kernel" to "activate the privilege compatibility layers".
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
                    // ---- Shizuku layer ----
                    Card(modifier = Modifier.fillMaxWidth()) {
                        BasicComponent(
                            title = stringResource(R.string.activation_shizuku),
                            summary = shizukuSummary(state),
                            onClick = state.toggleShizuku,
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
                                if (state.status.connected) R.string.activation_deactivate
                                else R.string.activation_activate
                            ),
                            enabled = !state.busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = state.toggleShizuku,
                        )
                        // Raise the same layer over wireless debugging, no cable.
                        TextButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            text = stringResource(
                                if (state.wirelessPaired) R.string.activation_wireless_activate
                                else R.string.activation_wireless_pair
                            ),
                            enabled = !state.busy,
                            onClick = state.activateWireless,
                        )
                    }

                    // ---- Dhizuku layer ----
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    ) {
                        BasicComponent(
                            title = stringResource(R.string.activation_dhizuku),
                            summary = dhizukuSummary(state),
                            onClick = {
                                if (state.isDeviceOwner) state.deactivateOwner() else state.activateOwner()
                            },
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

                    // ---- one-time ADB start for the shell layer ----
                    if (!state.status.connected) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                        ) {
                            BasicComponent(
                                title = stringResource(R.string.activation_adb_hint),
                                summary = state.command,
                                onClick = state.copyCommand,
                                startAction = {
                                    Icon(
                                        MiuixIcons.ConvertFile,
                                        tint = colorScheme.onSurface,
                                        modifier = Modifier.padding(end = 12.dp),
                                        contentDescription = null,
                                    )
                                },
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
                        }
                    }

                    // ---- device owner refusal checklist ----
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

@Composable
private fun shizukuSummary(state: ActivationState): String = when {
    state.status.connected -> stringResource(R.string.activation_state_shizuku_active, state.status.uid)
    state.status.shizukuGranted -> stringResource(R.string.activation_state_shizuku_ready)
    else -> stringResource(R.string.activation_shizuku_summary)
}

@Composable
private fun dhizukuSummary(state: ActivationState): String =
    stringResource(
        if (state.isDeviceOwner) R.string.activation_state_owner_active
        else R.string.activation_dhizuku_summary
    )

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
