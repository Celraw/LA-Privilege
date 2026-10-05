package com.latools.privilege.ui.component

import androidx.compose.runtime.Composable
import com.latools.privilege.PrivilegeApi

@Composable
fun KsuIsValid(
    content: @Composable () -> Unit
) {
    val isManager = PrivilegeApi.isManager
    val ksuVersion = if (isManager) PrivilegeApi.version else null

    if (ksuVersion != null) {
        content()
    }
}
