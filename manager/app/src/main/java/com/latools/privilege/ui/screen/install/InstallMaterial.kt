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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
 * Material flavour of the activation page — the same segmented-list layout the
 * Settings page uses.
 */
@Composable
internal fun ActivationScreenMaterial(
    state: ActivationState,
    onBack: () -> Unit,
    snackbarHost: SnackbarHostState,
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
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedListItem(
                            onClick = state.toggleShizuku,
                            leadingContent = { Icon(Icons.Filled.Security, null) },
                            headlineContent = { Text(stringResource(R.string.activation_shizuku)) },
                            supportingContent = { Text(shizukuSummary(state)) },
                            trailingContent = {
                                if (state.busy) {
                                    CircularProgressIndicator(Modifier.padding(8.dp))
                                } else {
                                    TextButton(onClick = state.toggleShizuku) {
                                        Text(
                                            stringResource(
                                                if (state.status.connected) R.string.activation_deactivate
                                                else R.string.activation_activate
                                            )
                                        )
                                    }
                                }
                            },
                        )
                    },
                    {
                        // Raise the same layer over wireless debugging, no cable.
                        SegmentedListItem(
                            onClick = state.activateWireless,
                            leadingContent = { Icon(Icons.Filled.Badge, null) },
                            headlineContent = {
                                Text(
                                    stringResource(
                                        if (state.wirelessPaired) R.string.activation_wireless_activate
                                        else R.string.activation_wireless_pair
                                    )
                                )
                            },
                        )
                    },
                    {
                        SegmentedListItem(
                            onClick = {
                                if (state.isDeviceOwner) state.deactivateOwner() else state.activateOwner()
                            },
                            leadingContent = { Icon(Icons.Filled.Badge, null) },
                            headlineContent = { Text(stringResource(R.string.activation_dhizuku)) },
                            supportingContent = { Text(dhizukuSummary(state)) },
                            trailingContent = {
                                if (state.busy) {
                                    CircularProgressIndicator(Modifier.padding(8.dp))
                                } else {
                                    TextButton(
                                        onClick = {
                                            if (state.isDeviceOwner) state.deactivateOwner()
                                            else state.activateOwner()
                                        }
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

            if (!state.status.connected) {
                SegmentedColumn(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                    content = listOf(
                        {
                            SegmentedListItem(
                                onClick = state.copyCommand,
                                headlineContent = { Text(stringResource(R.string.activation_adb_hint)) },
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
            }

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
