package com.latools.privilege.ui.component.uninstalldialog

import androidx.compose.runtime.Composable
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode

@Composable
fun UninstallDialog(
    show: Boolean,
    onDismissRequest: () -> Unit
) {
    when (LocalUiMode.current) {
        UiMode.Miuix -> UninstallDialogMiuix(show, onDismissRequest)
        UiMode.Material -> UninstallDialogMaterial(show, onDismissRequest)
    }
}
