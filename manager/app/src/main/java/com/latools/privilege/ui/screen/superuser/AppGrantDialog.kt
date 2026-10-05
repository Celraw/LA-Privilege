package com.latools.privilege.ui.screen.superuser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.latools.privilege.R
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * Grants or revokes the two backends for one app (or one shared uid).
 *
 * The KernelSU root-profile page used to own this and was removed with the rest
 * of the dead profile editing; without this dialog the authorization list would
 * be view-only, so it is the one place where a grant can be changed by hand.
 * Only the backends the app actually declares can be switched on.
 */
@Composable
fun AppGrantDialog(
    group: GroupedApps?,
    onDismiss: () -> Unit,
    onApply: (shizuku: Boolean, dhizuku: Boolean) -> Unit,
) {
    val target = group ?: return

    val declared = remember(target) { target.apps.flatMap { it.declaredBackends }.toSet() }
    val canShizuku = PrivilegeBackend.SHIZUKU in declared
    val canDhizuku = PrivilegeBackend.DHIZUKU in declared

    var shizuku by remember(target) { mutableStateOf(PrivilegeBackend.SHIZUKU in target.grantedBackends) }
    var dhizuku by remember(target) { mutableStateOf(PrivilegeBackend.DHIZUKU in target.grantedBackends) }

    val title = stringResource(R.string.superuser_grant_title)
    val label = target.primary.label.ifBlank { target.primary.displayIdentifier }
    val shizukuLabel = stringResource(R.string.superuser_grant_shizuku)
    val dhizukuLabel = stringResource(R.string.superuser_grant_dhizuku)
    val notDeclared = stringResource(R.string.superuser_grant_not_declared)
    val save = stringResource(android.R.string.ok)
    val cancel = stringResource(android.R.string.cancel)

    when (LocalUiMode.current) {
        UiMode.Miuix -> WindowDialog(
            show = true,
            title = title,
            onDismissRequest = onDismiss,
            content = {
                Column {
                    MiuixText(text = label, fontWeight = FontWeight.Medium)
                    MiuixText(
                        modifier = Modifier.padding(top = 12.dp),
                        text = shizukuLabel
                    )
                    MiuixSwitch(
                        enabled = canShizuku,
                        checked = shizuku && canShizuku,
                        onCheckedChange = { shizuku = it }
                    )
                    MiuixText(
                        modifier = Modifier.padding(top = 12.dp),
                        text = dhizukuLabel
                    )
                    MiuixSwitch(
                        enabled = canDhizuku,
                        checked = dhizuku && canDhizuku,
                        onCheckedChange = { dhizuku = it }
                    )
                    if (!canShizuku && !canDhizuku) {
                        MiuixText(
                            modifier = Modifier.padding(top = 12.dp),
                            text = notDeclared,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        MiuixTextButton(
                            text = cancel,
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(12.dp))
                        MiuixTextButton(
                            text = save,
                            onClick = { onApply(shizuku && canShizuku, dhizuku && canDhizuku) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
        )

        UiMode.Material -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column {
                    Text(text = label, style = MaterialTheme.typography.titleSmall)
                    BackendRow(
                        modifier = Modifier.padding(top = 12.dp),
                        label = shizukuLabel,
                        checked = shizuku && canShizuku,
                        enabled = canShizuku,
                        onCheckedChange = { shizuku = it },
                    )
                    BackendRow(
                        modifier = Modifier.padding(top = 8.dp),
                        label = dhizukuLabel,
                        checked = dhizuku && canDhizuku,
                        enabled = canDhizuku,
                        onCheckedChange = { dhizuku = it },
                    )
                    if (!canShizuku && !canDhizuku) {
                        Text(
                            modifier = Modifier.padding(top = 12.dp),
                            text = notDeclared,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onApply(shizuku && canShizuku, dhizuku && canDhizuku) }) {
                    Text(save)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(cancel) }
            },
        )
    }
}

@Composable
private fun BackendRow(
    modifier: Modifier = Modifier,
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
