package com.latools.privilege.ui.component.grantrequest

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.R
import com.latools.privilege.grant.PendingGrant
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.ui.component.AppIconImage

/**
 * Material variant of the authorization sheet. Material 3's dialog keeps the
 * same information hierarchy as the Miuix sheet: who is asking, what they get,
 * and a single explicit decision.
 */
@Composable
internal fun MaterialGrantRequestSheet(
    request: PendingGrant,
    appInfo: ApplicationInfo?,
    submitting: Boolean,
    onDecision: (Boolean) -> Unit,
) {
    val fallbackIdentity = stringResource(R.string.grant_request_row_uid) + " " + request.uid
    // Show what the app actually asked for, not whatever happens to be active.
    val requestedLabel = request.backends.joinToString(" / ") { it.displayName }
    val tip = stringResource(R.string.grant_request_tip, request.label, requestedLabel)

    AlertDialog(
        onDismissRequest = { if (!submitting) onDecision(false) },
        icon = {
            if (appInfo != null) {
                AppIconImage(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(14.dp)),
                    applicationInfo = appInfo,
                    label = request.label,
                )
            }
        },
        title = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = request.label,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = request.packageName.ifBlank { fallbackIdentity },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MaterialInfoRow(
                    label = stringResource(R.string.grant_request_row_package),
                    value = request.packageName.ifBlank { fallbackIdentity },
                )
                MaterialInfoRow(
                    label = stringResource(R.string.grant_request_row_uid),
                    value = request.uid.toString(),
                )
                MaterialInfoRow(
                    label = stringResource(R.string.grant_request_row_backend),
                    value = requestedLabel,
                )
                Text(
                    text = tip,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onDecision(true) }, enabled = !submitting) {
                Text(stringResource(R.string.grant_request_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(false) }, enabled = !submitting) {
                Text(stringResource(R.string.grant_request_deny))
            }
        },
    )
}

@Composable
private fun MaterialInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}
