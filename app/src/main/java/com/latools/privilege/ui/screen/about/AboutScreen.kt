package com.latools.privilege.ui.screen.about

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.dropUnlessResumed
import com.latools.privilege.BuildConfig
import com.latools.privilege.R
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.navigation3.LocalNavigator
import com.latools.privilege.ui.navigation3.Route
import com.latools.privilege.ui.screen.logs.LogViewerGate

/** 隐藏入口用的伪 URL：解锁后作为一条普通"链接"渲染进列表，两种界面模式都自动适配。 */
private const val LOGS_ENTRY_URL = "latools-privilege://logs"

@Composable
fun AboutScreen() {
    val navigator = LocalNavigator.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    var unlocked by remember { mutableStateOf(LogViewerGate.isUnlocked(context)) }
    var taps by remember { mutableIntStateOf(0) }

    /*
     * 这里原先渲染 R.string.about_source_code，并把 %1$s / %2$s 填成
     * github.com/tiann/KernelSU 与 t.me/KernelSU —— 那是上游 KernelSU 的仓库和频道，
     * 本模块既不是 KernelSU 也没有对应的仓库/频道，链接只会把用户带到无关项目，
     * 所以整行删掉（不编造替换网址）。字符串键仍留在 strings.xml 里不动。
     */
    val links = buildList {
        /*
         * 解锁后的入口。
         *
         * 做成列表里的一条"链接"而不是新增一个 UI 行：About 页有 Material / Miuix 两套
         * 实现，塞进这里两种模式自动都渲染出来，不必改两份布局、也不会漏改一份。
         * 代价是 url 用了伪 scheme —— 下面 onOpenLink 里会拦下它。
         */
        if (unlocked) {
            add(LinkInfo(fullText = stringResource(R.string.log_viewer_title), url = LOGS_ENTRY_URL))
        }
    }

    val state = AboutUiState(
        title = stringResource(R.string.about),
        appName = stringResource(R.string.app_name),
        versionName = BuildConfig.VERSION_NAME,
        links = links,
    )
    val actions = AboutScreenActions(
        onBack = dropUnlessResumed { navigator.pop() },
        onOpenLink = { url ->
            if (url == LOGS_ENTRY_URL) navigator.push(Route.Logs) else uriHandler.openUri(url)
        },
        /*
         * 连点版本号 7 次解锁「运行日志」——沿用 Android 开发者选项的手势，
         * 用户有肌肉记忆，不必在界面上写任何提示（写了就不叫隐藏入口了）。
         *
         * 已解锁后再点一次直接进日志：不要求每次都数 7 下。
         */
        onVersionTap = {
            if (unlocked) {
                navigator.push(Route.Logs)
            } else {
                taps++
                if (taps >= LogViewerGate.REQUIRED_TAPS) {
                    LogViewerGate.unlock(context)
                    unlocked = true
                    navigator.push(Route.Logs)
                }
            }
        },
    )

    when (LocalUiMode.current) {
        UiMode.Miuix -> AboutScreenMiuix(state, actions)
        UiMode.Material -> AboutScreenMaterial(state, actions)
    }
}
