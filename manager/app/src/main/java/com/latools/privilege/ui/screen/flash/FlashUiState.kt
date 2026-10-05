package com.latools.privilege.ui.screen.flash

import androidx.compose.runtime.Immutable

@Immutable
data class FlashUiState(
    val text: String,
    val flashingStatus: FlashingStatus,
)

@Immutable
data class FlashScreenActions(
    val onBack: () -> Unit,
    val onSaveLog: () -> Unit,
)
