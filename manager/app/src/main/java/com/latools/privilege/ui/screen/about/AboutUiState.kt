package com.latools.privilege.ui.screen.about

import androidx.compose.runtime.Immutable

@Immutable
data class AboutUiState(
    val title: String,
    val appName: String,
    val versionName: String,
    val links: List<LinkInfo>,
)

@Immutable
data class AboutScreenActions(
    val onBack: () -> Unit,
    val onOpenLink: (String) -> Unit,
    /** 点版本号。连点 7 次会解锁隐藏的「运行日志」入口。 */
    val onVersionTap: () -> Unit = {},
)
