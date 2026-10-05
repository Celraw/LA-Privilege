package com.latools.privilege.ui.component.grantrequest

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.R
import com.latools.privilege.grant.PendingGrant
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.ui.component.AppIconImage
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet

/**
 * Miuix variant of the authorization sheet.
 *
 * Laid out like an InstallerX-Revived install sheet: the requester's icon and
 * name on top, a card of details, a tip card, then a pair of buttons pinned at
 * the bottom. Both projects build against the same `miuix` release, so the
 * components and tokens line up one to one.
 */
@Composable
internal fun MiuixGrantRequestSheet(
    request: PendingGrant,
    appInfo: ApplicationInfo?,
    submitting: Boolean,
    onDecision: (Boolean) -> Unit,
) {
    val fallbackIdentity = stringResource(R.string.grant_request_row_uid) + " " + request.uid
    // Show what the app actually asked for, not whatever happens to be active.
    val requestedLabel = request.backends.joinToString(" / ") { it.displayName }
    val tip = stringResource(R.string.grant_request_tip, request.label, requestedLabel)

    WindowBottomSheet(
        show = true,
        title = stringResource(R.string.grant_request_title),
        onDismissRequest = { if (!submitting) onDecision(false) },
        backgroundColor = MiuixTheme.colorScheme.surfaceContainer,
        insideMargin = DpSize(0.dp, 0.dp),
        startAction = {
            IconButton(onClick = { if (!submitting) onDecision(false) }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.grant_request_deny),
                    tint = MiuixTheme.colorScheme.onSurface,
                )
            }
        },
    ) {
        LazyColumn(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            item {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (appInfo != null) {
                            AppIconImage(
                                modifier = Modifier.fillMaxSize(),
                                applicationInfo = appInfo,
                                label = request.label,
                            )
                        }
                    }
                    Text(
                        text = request.label,
                        style = MiuixTheme.textStyles.title2,
                        color = MiuixTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Text(
                        text = request.packageName.ifBlank { fallbackIdentity },
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            }

            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MiuixInfoRow(
                            label = stringResource(R.string.grant_request_row_package),
                            value = request.packageName.ifBlank { fallbackIdentity },
                        )
                        MiuixInfoRow(
                            label = stringResource(R.string.grant_request_row_uid),
                            value = request.uid.toString(),
                        )
                        MiuixInfoRow(
                            label = stringResource(R.string.grant_request_row_backend),
                            value = requestedLabel,
                        )
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.primaryContainer,
                        contentColor = MiuixTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Text(
                        text = tip,
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { onDecision(false) },
                        enabled = !submitting,
                        text = stringResource(R.string.grant_request_deny),
                        colors = ButtonDefaults.textButtonColors(
                            color = MiuixTheme.colorScheme.secondaryContainer,
                            textColor = MiuixTheme.colorScheme.onSecondaryContainer,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { onDecision(true) },
                        enabled = !submitting,
                        text = stringResource(R.string.grant_request_allow),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Label on the left, value flushed right — the install sheet's info row shape. */
@Composable
private fun MiuixInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.End,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}
