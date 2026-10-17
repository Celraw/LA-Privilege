package com.latools.privilege.ui.screen.about

import androidx.compose.runtime.Immutable

/** About 页列表里的一行可点链接。 */
@Immutable
data class LinkInfo(
    val fullText: String,
    val url: String
)

/*
 * 原先这里还有一个 extractLinks(html)，用来从 about_source_code 的 HTML 里解析链接。
 * 那行 HTML 填的是上游 KernelSU 的 GitHub / Telegram 地址，已随链接一起删除，
 * 解析逻辑因此失去唯一调用方，一并去掉（LinkInfo 仍被 AboutScreen 直接构造使用）。
 */

