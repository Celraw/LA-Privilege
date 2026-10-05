package com.latools.privilege.ui.screen.home

import androidx.compose.runtime.Immutable
import com.latools.privilege.privilege.PrivilegeBackend

@Immutable
data class HomeUiState(
    /** Which provider is actually usable, and the identity it runs as. */
    val activeBackend: PrivilegeBackend = PrivilegeBackend.NONE,
    val backendUid: Int = -1,
    val ksuVersion: Int?,
    val systemInfo: SystemInfo,
)

@Immutable
data class HomeActions(
    val onInstallClick: () -> Unit,
    val onOpenUrl: (String) -> Unit,
)
