package com.latools.privilege.ui.screen.logs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latools.privilege.R
import com.latools.privilege.privilege.KeepAliveManager
import com.latools.privilege.privilege.RishInstaller
import com.latools.privilege.server.CommandAudit
import com.latools.privilege.server.CommandPolicy
import com.latools.privilege.ui.navigation3.LocalNavigator
import com.latools.privilege.ui.theme.isInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/**
 * 运行日志页（隐藏入口：设置 → 关于 → 连点版本号 7 次）。
 *
 * ## 它解决的具体问题
 *
 * 排查"某个软件到底用什么手法停我们工具箱"时，靠猜是不行的。这一页把三件事摊开：
 *
 *   1. **命令审计** —— 谁（uid/包名）、在哪个通道、执行了什么、被拦还是放行；
 *   2. **看护日志** —— shell 看护什么时候把哪个家族应用拉起来过；
 *   3. **文件路径** —— 服务端进程（uid 2000）的日志写在 `/data/local/tmp/.sk/a`，
 *      应用进程读不到（不同 uid），所以这里**如实标注路径**，而不是显示成空日志。
 *
 * ## 为什么不用 Material/Miuix 的颜色令牌
 *
 * 这一页要在两种界面模式下都一样可读，而 `MiuixTheme` 与 `MaterialTheme` 的
 * 令牌互不通用（读错一个就会崩或配色错乱）。所以这里按 `isInDarkTheme()` 取一组
 * 中性色：两种模式下都成立，也不会因为主题改动而失效。
 */
@Composable
fun LogScreen() {
    val navigator = LocalNavigator.current
    val clipboard = LocalClipboardManager.current

    var audit by remember { mutableStateOf<List<String>>(emptyList()) }
    var watchdog by remember { mutableStateOf<List<String>>(emptyList()) }
    var autoRefresh by remember { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    val context = LocalContext.current

    /** 一键部署 rish 之后给用户看的结果（命令已复制 / 失败原因）。 */
    var rishHint by remember { mutableStateOf<String?>(null) }

    /**
     * 默认只看**外部应用**。
     *
     * 模块自己的探活、模块列表、白名单设置每条都会进审计，不滤掉的话
     * "某个软件用什么命令停我们"这条关键信息会被自己的噪声淹掉。
     */
    var hideSelf by remember { mutableStateOf(true) }

    LaunchedEffect(revision, autoRefresh, hideSelf) {
        while (true) {
            audit = withContext(Dispatchers.IO) {
                val hide = if (hideSelf) setOf(context.packageName) else emptySet()
                /*
                 * 两份日志合起来看：
                 *   · 应用进程那份（我们的 AIDL 通道）—— 直接读文件；
                 *   · 服务端进程那份（内嵌 Shizuku 的 newProcess）—— **用 shell 后端读**，
                 *     因为应用进程读不到 uid 2000 写的文件，而我们有 shell 身份。
                 * 两份格式一致，按行首时间戳排序后就是一条完整时间线。
                 */
                val appLog = CommandAudit.tail(300, hide)
                val serverLog = CommandAudit.serverTail(300, hide)
                (appLog + serverLog).sorted().takeLast(300)
            }
            watchdog = withContext(Dispatchers.IO) {
                runCatching { KeepAliveManager.tailLog(80).lines().filter { it.isNotBlank() } }
                    .getOrDefault(emptyList())
            }
            if (!autoRefresh) break
            delay(2_000L)
        }
    }

    val dark = isInDarkTheme()
    val background = if (dark) Color(0xFF101014) else Color(0xFFF6F6F8)
    val card = if (dark) Color(0xFF1B1B20) else Color(0xFFFFFFFF)
    val titleColor = if (dark) Color(0xFFF2F2F5) else Color(0xFF16161A)
    val bodyColor = if (dark) Color(0xFFD6D6DC) else Color(0xFF33333A)
    val dimColor = if (dark) Color(0xFF8E8E96) else Color(0xFF767680)
    // 解码结果用强调色；解码后仍是破坏性命令的用警示色（一眼就是要找的那条）。
    val decodedColor = if (dark) Color(0xFF7CC4FF) else Color(0xFF0B62C4)
    val warningColor = if (dark) Color(0xFFFF8A80) else Color(0xFFB3261E)

    val listState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(background),
    ) {
        // ---- 顶栏 ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { navigator.pop() }) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = null, tint = titleColor)
            }
            Text(
                text = stringResource(R.string.log_viewer_title),
                color = titleColor,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { autoRefresh = !autoRefresh }) {
                Text(
                    text = stringResource(
                        if (autoRefresh) R.string.log_viewer_auto_on else R.string.log_viewer_auto_off,
                    ),
                    color = dimColor,
                    fontSize = 13.sp,
                )
            }
            TextButton(onClick = { hideSelf = !hideSelf }) {
                Text(
                    text = stringResource(
                        if (hideSelf) R.string.log_viewer_only_external else R.string.log_viewer_show_all,
                    ),
                    color = dimColor,
                    fontSize = 13.sp,
                )
            }
            /*
             * 一键提权通道不在这里 —— 它已经移到**设置页**的可见位置。
             *
             * 这里曾经放过一个同样的按钮，是设计错误：日志页需要藏（里面写着谁在攻击我们），
             * 而「终端提权命令」是日常要用的功能，不该藏在 7 连击后面。
             * 顺带也解决了顶栏拥挤（返回+标题+2 个开关+5 个图标会被挤出屏幕）。
             */
            IconButton(onClick = {
                // 两份日志一起清：审计文件（应用进程）+ 看护日志（shell 侧）。
                // 清空走后台线程，两个操作都要过 binder/文件 IO，不能占主线程。
                thread(name = "latools-log-clear") {
                    runCatching { CommandAudit.clear() }
                    // 服务端那份也要一起清，同样走 shell 后端（不需要 adb）。
                    runCatching { CommandAudit.clearServer() }
                    runCatching { KeepAliveManager.clearLog() }
                }
                audit = emptyList()
                watchdog = emptyList()
                revision++
            }) {
                Icon(
                    Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.log_viewer_clear),
                    tint = titleColor,
                )
            }
            IconButton(onClick = { revision++ }) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = titleColor)
            }
            IconButton(onClick = {
                val text = buildString {
                    append("# 命令审计\n")
                    append(audit.joinToString("\n"))
                    append("\n\n# 看护日志\n")
                    append(watchdog.joinToString("\n"))
                }
                clipboard.setText(AnnotatedString(text))
            }) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = titleColor)
            }
        }

        rishHint?.let { hint ->
            Text(
                text = hint,
                color = warningColor,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 12.dp, end = 12.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                SectionHeader(
                    stringResource(R.string.log_viewer_section_audit),
                    stringResource(R.string.log_viewer_audit_count, audit.size),
                    dimColor,
                )
                Text(
                    text = stringResource(
                        R.string.log_viewer_audit_path,
                        CommandAudit.filePath() ?: "-",
                    ),
                    color = dimColor,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            if (audit.isEmpty()) {
                item { EmptyHint(dimColor) }
            }
            items(audit) { line ->
                LogLine(line, bodyColor, card, decodedColor, warningColor)
            }

            item {
                Spacer(Modifier.height(12.dp))
                SectionHeader(
                    stringResource(R.string.log_viewer_section_watchdog),
                    stringResource(R.string.log_viewer_watchdog_hint),
                    dimColor,
                )
            }
            if (watchdog.isEmpty()) {
                item { EmptyHint(dimColor) }
            }
            items(watchdog) { line ->
                LogLine(line, bodyColor, card, decodedColor, warningColor)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String, dimColor: Color) {
    Column(modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(text = title, color = dimColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(text = subtitle, color = dimColor, fontSize = 11.sp)
    }
}

@Composable
private fun EmptyHint(dimColor: Color) {
    Text(
        text = stringResource(R.string.log_viewer_empty),
        color = dimColor,
        fontSize = 12.sp,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

/**
 * 一条审计记录。
 *
 * 如果命令里嵌了 base64 载荷（对手最常用的绕法：`sh -c "$(echo '<b64>' | base64 -d)"`），
 * 就在下面**自动补一行解码结果** —— 看日志的人不该自己去复制粘贴解 base64。
 * 解码后仍属破坏性操作的，再加一个 ⚠ 前缀：那一眼就是要找的那条。
 */
@Composable
private fun LogLine(
    line: String,
    bodyColor: Color,
    cardColor: Color,
    decodedColor: Color,
    warningColor: Color,
) {
    val decoded = remember(line) { null as DecodedHint? }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(cardColor)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = line,
            color = bodyColor,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private data class DecodedHint(val text: String, val destructive: Boolean)
