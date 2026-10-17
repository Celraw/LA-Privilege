package com.latools.privilege.ui.blocked

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.latools.privilege.R
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.theme.PrivilegeTheme
import com.latools.privilege.ui.theme.ThemeController
import kotlinx.coroutines.delay

/**
 * 「已阻止此威胁」浮层。
 *
 * ## 它是什么形式
 *
 * 一个 **半透明遮罩 + 屏幕中央卡片** 的 Activity，不是 Toast 也不是通知：
 *   · Toast 有长度限制、会被系统排队挤压，包名 + 完整命令经常显示不全；
 *   · 通知躺在通知栏里，用户正在玩游戏/看视频时根本看不到。
 * 中央浮层是唯一能确保"用户立刻看见"的形式。
 *
 * ## 为什么做成 Activity（而不是依赖悬浮窗权限）
 *
 * 模块自己就是发起方，不需要 `SYSTEM_ALERT_WINDOW`（那个权限要用户手动授予，
 * 很多 ROM 还要二次确认）。translucent Activity 直接画在系统窗口层级上，
 * 不需要任何额外权限。
 *
 * ## 为什么自动消失
 *
 * 它是**告警**不是**确认框** —— 拦截已经发生，用户不需要做任何决定。
 * 留一个必须点掉的弹窗会变成骚扰（尤其病毒反复尝试时），
 * 所以给一段足够读完的时间后自动关闭，同时允许点任意处立即关闭。
 * 倒计时以进度条的形式显示出来，用户才知道"它会自己消失"，而不是急着找关闭按钮。
 *
 * ## 生命周期上的一点讲究
 *
 * 关闭是**两段式**的：先把内容动画收起（`visible = false`），动画结束再 `finish()`。
 * 直接 `finish()` 会跳过退场动画，视觉上像是"闪了一下就没了"。
 */
class BlockedEventPopupActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 遮罩要铺满整屏（含状态栏/手势条），卡片再由 safeDrawingPadding 收进安全区。
        enableEdgeToEdge()

        val target = intent?.getStringExtra(EXTRA_TARGET).orEmpty()
        val command = intent?.getStringExtra(EXTRA_COMMAND).orEmpty()
        val caller = intent?.getStringExtra(EXTRA_CALLER)
        val uid = intent?.getIntExtra(EXTRA_UID, -1) ?: -1

        val event = BlockedEventUi(
            targetPackage = target,
            targetLabel = appLabelOf(target),
            targetInfo = resolveApplicationInfo(this, target),
            callerPackage = caller,
            callerAttribution = attributionOf(caller, uid),
            callerInfo = resolveApplicationInfo(this, caller),
            command = command,
        )

        setContent {
            val uiMode = remember { UiMode.fromValue(SettingsRepositoryImpl().uiMode) }
            val appSettings = remember { ThemeController.getAppSettings() }

            var visible by remember { mutableStateOf(false) }
            var closing by remember { mutableStateOf(false) }
            var progress by remember { mutableStateOf(0f) }

            val close: () -> Unit = {
                if (!closing) {
                    closing = true
                    visible = false
                }
            }

            // 进场：先让 content 以不可见状态组合，再翻成可见，动画才会播放。
            LaunchedEffect(Unit) { visible = true }

            // 倒计时：驱动进度条，到点自动收起。
            LaunchedEffect(Unit) {
                val start = SystemClock.elapsedRealtime()
                while (true) {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    progress = (elapsed.toFloat() / AUTO_DISMISS_MILLIS).coerceIn(0f, 1f)
                    if (progress >= 1f) {
                        close()
                        break
                    }
                    delay(PROGRESS_TICK_MILLIS)
                }
            }

            // 退场动画播完再结束 Activity，避免"闪一下就没"。
            LaunchedEffect(visible) {
                if (!visible && closing) {
                    // 常量是 Int（tween 要 Int），delay 要 Long，这里显式转换。
                    delay(EXIT_ANIMATION_MILLIS.toLong())
                    finish()
                }
            }

            // 返回手势 = 关掉这个提示，而不是退出到一个空任务。
            BackHandler { close() }

            CompositionLocalProvider(LocalUiMode provides uiMode) {
                PrivilegeTheme(appSettings = appSettings, uiMode = uiMode) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = fadeIn(tween(ENTER_ANIMATION_MILLIS)) +
                            scaleIn(tween(ENTER_ANIMATION_MILLIS), initialScale = 0.92f),
                        exit = fadeOut(tween(EXIT_ANIMATION_MILLIS)) +
                            scaleOut(tween(EXIT_ANIMATION_MILLIS), targetScale = 0.96f),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                // 点任意处关闭：它是告警，不需要用户做决定；
                                // 但也不能"只能等它自己消失"，否则急性子的用户会去杀进程。
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = close,
                                ),
                        ) {
                            BlockedEventOverlay(
                                event = event,
                                progress = progress,
                                uiMode = uiMode,
                                onDismiss = close,
                            )
                        }
                    }
                }
            }
        }
    }

    /** 受保护目标的应用名（解析不到就返回 null，由 UI 退化成只显示包名）。 */
    private fun appLabelOf(packageName: String): String? {
        if (packageName.isBlank()) return null
        return runCatching {
            val pm = packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull()
    }

    /**
     * 调用方一行。
     *
     * 只有包名才写成包名；查不到就**如实说查不到**，并说明为什么
     * （经 shell/root 转发时，命令的来源应用在模块这一侧不可知）。
     * 编一个包名出来会让用户去怪一个无辜的应用，比不显示更糟。
     */
    private fun attributionOf(caller: String?, uid: Int): String = when {
        !caller.isNullOrBlank() -> caller
        uid == 2000 -> getString(R.string.blocked_popup_caller_shell)
        uid == 0 -> getString(R.string.blocked_popup_caller_root)
        uid > 0 -> getString(R.string.blocked_popup_caller_uid, uid)
        else -> getString(R.string.blocked_popup_caller_unknown)
    }

    companion object {
        const val EXTRA_TARGET = "target"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_CALLER = "caller"
        const val EXTRA_UID = "uid"

        /** 自动关闭前的停留时间：够读完一大段命令，又不至于让人等。 */
        const val AUTO_DISMISS_MILLIS = 8_000L

        /** 进度条刷新间隔。50ms 足够顺滑，又不会为了画一根 4dp 的条去占满一帧。 */
        private const val PROGRESS_TICK_MILLIS = 50L

        private const val ENTER_ANIMATION_MILLIS = 200
        private const val EXIT_ANIMATION_MILLIS = 160

        fun createIntent(
            context: Context,
            target: String,
            command: String,
            caller: String?,
            uid: Int,
        ): Intent = Intent(context, BlockedEventPopupActivity::class.java).apply {
            putExtra(EXTRA_TARGET, target)
            putExtra(EXTRA_COMMAND, command)
            putExtra(EXTRA_CALLER, caller)
            putExtra(EXTRA_UID, uid)
            /*
             * NEW_TASK：从 Receiver 启动必须带。
             * NO_USER_ACTION：这是系统侧的自动行为，不该算作用户操作
             *   （否则会影响"用户最近交互"的判定，进而干扰其它后台限制逻辑）。
             * EXCLUDE_FROM_RECENTS + NO_HISTORY：它不是一个"页面"，
             *   不该出现在最近任务里，也不该留在返回栈中。
             */
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_NO_HISTORY,
            )
        }
    }
}
