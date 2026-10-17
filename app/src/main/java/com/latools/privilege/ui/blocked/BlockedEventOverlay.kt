package com.latools.privilege.ui.blocked

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latools.privilege.R
import com.latools.privilege.server.CommandPolicy
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.component.AppIconImage
import com.latools.privilege.ui.theme.isInDarkTheme
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「已阻止此威胁」浮层的视觉层。
 *
 * ## 它要在一两秒内回答三个问题（顺序不能乱）
 *
 *   1. **发生了什么** —— 标题 + 盾牌徽标（"已阻止"是已完成态，不是待确认）；
 *   2. **谁干的** —— 调用方：应用图标 + 应用名 + 包名；信息不全时如实写
 *      "无法确定（经 shell 服务转发）"，不编一个包名骗用户；
 *   3. **拦下的是什么** —— 受保护目标 + 原始命令（等宽、可选中，用户能自己核对）。
 *
 * 命令是这里唯一"长而不定"的内容，所以给它独立块 + 限高 + 可滚动；
 * 其余部分高度固定，避免卡片随命令长度忽大忽小、看起来像在闪。
 *
 * ## 为什么必须写两个变体
 *
 * 本工程的 `MiuixPrivilegeTheme` 只提供 `MiuixTheme`，不套 `MaterialTheme`
 * （见 `ui/theme/MiuixTheme.kt`）。所以**两种模式下的组件不能混用**：
 * 在 Material 模式里渲染 Miuix 的组件，读的是 Miuix 的 CompositionLocal，
 * 轻则颜色不对，重则直接崩。共用的是结构与数据，颜色与控件各自一份 ——
 * 与授权弹窗（`MaterialGrantRequestSheet` / `MiuixGrantRequestSheet`）的做法一致。
 *
 * 图标因此通过参数注入（`icon` 槽位），而不是在共享结构里 new 一个具体控件。
 */
internal data class BlockedEventUi(
    /** 被针对的受保护包名。 */
    val targetPackage: String,
    /** 受保护目标的应用名（解析不到时为 null）。 */
    val targetLabel: String?,
    val targetInfo: ApplicationInfo?,
    /** 调用方包名；null 表示经 shell/root 转发、无法归因。 */
    val callerPackage: String?,
    /** 已经本地化好的调用方一行（包名 或 "无法确定（…）"）。 */
    val callerAttribution: String,
    val callerInfo: ApplicationInfo?,
    /** 被拦截的原始命令。 */
    val command: String,
)

/** 图标槽位：由各变体注入自己那套 `Icon` 组件。 */
private typealias IconSlot = @Composable (tint: Color, size: Dp) -> Unit

/** 半透明遮罩：既表明"这是打断"，又不完全盖住用户原来的界面。 */
internal val ScrimColor = Color(0x73000000)

/** 卡片最大宽度：平板上不要拉成一整条。 */
private val CardMaxWidth = 440.dp

/** 命令块限高：超过就滚动，卡片本身不跟着变高。 */
private val CommandMaxHeight = 148.dp

@Composable
internal fun BlockedEventOverlay(
    event: BlockedEventUi,
    /** 已经过去的时间比例（0..1），用于倒计时条。 */
    progress: Float,
    uiMode: UiMode,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ScrimColor),
    ) {
        /*
         * 遮罩铺满整个窗口（含状态栏/手势条区域），但**卡片**要留在安全区内：
         * 全屏遮罩才有"整屏被打断"的观感，而卡片压到状态栏或手势条下面
         * 就会显得像没画完（在挖孔屏上尤其明显）。
         */
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            when (uiMode) {
                UiMode.Miuix -> MiuixBlockedEventCard(event, progress, onDismiss)
                UiMode.Material -> MaterialBlockedEventCard(event, progress, onDismiss)
            }
        }
    }
}

// ------------------------------------------------------------------ Material

@Composable
private fun MaterialBlockedEventCard(
    event: BlockedEventUi,
    progress: Float,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shield: IconSlot = { tint, size ->
        Icon(
            imageVector = Icons.Rounded.Security,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size),
        )
    }

    Surface(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = CardMaxWidth)
            .fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = scheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
    ) {
        Column(modifier = Modifier.padding(24.dp)) {
            Header(
                title = stringResource(R.string.blocked_popup_title),
                subtitle = stringResource(R.string.blocked_popup_subtitle),
                titleStyle = MaterialTheme.typography.titleLarge,
                subtitleStyle = MaterialTheme.typography.bodyMedium,
                titleColor = scheme.onSurface,
                subtitleColor = scheme.onSurfaceVariant,
                badgeColor = scheme.primaryContainer,
                badgeTint = scheme.onPrimaryContainer,
                icon = shield,
            )

            Spacer(Modifier.height(18.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = scheme.surfaceContainer,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CallerRow(
                        event = event,
                        label = stringResource(R.string.blocked_popup_label_caller),
                        labelStyle = MaterialTheme.typography.labelLarge,
                        valueStyle = MaterialTheme.typography.bodyMedium,
                        labelColor = scheme.onSurfaceVariant,
                        valueColor = scheme.onSurface,
                        icon = shield,
                    )
                    TargetRow(
                        event = event,
                        label = stringResource(R.string.blocked_popup_label_target),
                        labelStyle = MaterialTheme.typography.labelLarge,
                        valueStyle = MaterialTheme.typography.bodyMedium,
                        labelColor = scheme.onSurfaceVariant,
                        valueColor = scheme.onSurface,
                        icon = shield,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            CommandBlock(
                command = event.command,
                label = stringResource(R.string.blocked_popup_label_command),
                labelStyle = MaterialTheme.typography.labelLarge,
                bodyStyle = MaterialTheme.typography.bodySmall,
                labelColor = scheme.onSurfaceVariant,
                textColor = scheme.onSurface,
                containerColor = scheme.surfaceContainer,
                borderColor = scheme.outlineVariant,
            )

            Spacer(Modifier.height(18.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                CountdownBar(
                    progress = progress,
                    track = scheme.onSurface.copy(alpha = 0.10f),
                    fill = scheme.onSurface.copy(alpha = 0.32f),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(16.dp))
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.blocked_popup_dismiss))
                }
            }
        }
    }
}

// --------------------------------------------------------------------- Miuix

@Composable
private fun MiuixBlockedEventCard(
    event: BlockedEventUi,
    progress: Float,
    onDismiss: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val shield: IconSlot = { tint, size ->
        MiuixIcon(
            imageVector = Icons.Rounded.Security,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size),
        )
    }

    MiuixCard(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = CardMaxWidth)
            .fillMaxWidth(),
        colors = MiuixCardDefaults.defaultColors(color = scheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(24.dp)) {
            Header(
                title = stringResource(R.string.blocked_popup_title),
                subtitle = stringResource(R.string.blocked_popup_subtitle),
                titleStyle = MiuixTheme.textStyles.title4,
                subtitleStyle = MiuixTheme.textStyles.footnote1,
                titleColor = scheme.onSurface,
                subtitleColor = scheme.onSurfaceVariantSummary,
                badgeColor = scheme.primaryContainer,
                badgeTint = scheme.onPrimaryContainer,
                icon = shield,
            )

            Spacer(Modifier.height(18.dp))

            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                colors = MiuixCardDefaults.defaultColors(color = scheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CallerRow(
                        event = event,
                        label = stringResource(R.string.blocked_popup_label_caller),
                        labelStyle = MiuixTheme.textStyles.body2,
                        valueStyle = MiuixTheme.textStyles.body2,
                        labelColor = scheme.onSurfaceVariantSummary,
                        valueColor = scheme.onSurface,
                        icon = shield,
                    )
                    TargetRow(
                        event = event,
                        label = stringResource(R.string.blocked_popup_label_target),
                        labelStyle = MiuixTheme.textStyles.body2,
                        valueStyle = MiuixTheme.textStyles.body2,
                        labelColor = scheme.onSurfaceVariantSummary,
                        valueColor = scheme.onSurface,
                        icon = shield,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            CommandBlock(
                command = event.command,
                label = stringResource(R.string.blocked_popup_label_command),
                labelStyle = MiuixTheme.textStyles.body2,
                bodyStyle = MiuixTheme.textStyles.footnote1,
                labelColor = scheme.onSurfaceVariantSummary,
                textColor = scheme.onSurface,
                containerColor = scheme.surfaceContainer,
                borderColor = scheme.onSurface.copy(alpha = 0.12f),
            )

            Spacer(Modifier.height(18.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                CountdownBar(
                    progress = progress,
                    track = scheme.onSurface.copy(alpha = 0.10f),
                    fill = scheme.onSurface.copy(alpha = 0.32f),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(16.dp))
                MiuixTextButton(
                    onClick = onDismiss,
                    text = stringResource(R.string.blocked_popup_dismiss),
                    colors = MiuixButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

// ------------------------------------------------------------------ 共用结构

/**
 * 标题区：徽标 + 标题 + 副标题。
 *
 * 徽标用 `primaryContainer` 而不是"红色警告"：这件事**已经处理完了**。
 * 红色的语义是"危险仍在"，会把一个已完成的动作显示成待办，白让人紧张；
 * 真正需要用户紧张的是"没拦住"，那应该走通知而不是这个浮层。
 */
@Composable
private fun Header(
    title: String,
    subtitle: String,
    titleStyle: TextStyle,
    subtitleStyle: TextStyle,
    titleColor: Color,
    subtitleColor: Color,
    badgeColor: Color,
    badgeTint: Color,
    icon: IconSlot,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(badgeColor),
            contentAlignment = Alignment.Center,
        ) {
            icon(badgeTint, 26.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                color = titleColor,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = subtitleStyle,
                color = subtitleColor,
            )
        }
    }
}

/** 调用方一行：应用图标（解析不到就用盾牌占位）+ 名称/包名。 */
@Composable
private fun CallerRow(
    event: BlockedEventUi,
    label: String,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
    labelColor: Color,
    valueColor: Color,
    icon: IconSlot,
) {
    InfoRow(
        label = label,
        labelStyle = labelStyle,
        labelColor = labelColor,
        leading = {
            AppBadge(
                applicationInfo = event.callerInfo,
                label = event.callerAttribution,
                fallbackTint = labelColor,
                icon = icon,
            )
        },
        value = event.callerAttribution,
        valueDetail = event.callerPackage?.takeIf { it != event.callerAttribution },
        valueStyle = valueStyle,
        valueColor = valueColor,
    )
}

/** 受保护目标一行：图标 + 应用名 + 包名。 */
@Composable
private fun TargetRow(
    event: BlockedEventUi,
    label: String,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
    labelColor: Color,
    valueColor: Color,
    icon: IconSlot,
) {
    InfoRow(
        label = label,
        labelStyle = labelStyle,
        labelColor = labelColor,
        leading = {
            AppBadge(
                applicationInfo = event.targetInfo,
                label = event.targetPackage,
                fallbackTint = labelColor,
                icon = icon,
            )
        },
        value = event.targetLabel ?: event.targetPackage,
        valueDetail = event.targetPackage.takeIf { it != event.targetLabel },
        valueStyle = valueStyle,
        valueColor = valueColor,
    )
}

/**
 * 一行信息：左标签、右侧"图标 + 主值 +（次值）"。
 *
 * 主值与次值分两行，而不是拼成 `"$name ($package)"`：应用名可能很长，
 * 拼在一起会先换行、把包名挤到看不见 —— 而包名恰恰是用户核对"到底是谁"的依据。
 */
@Composable
private fun InfoRow(
    label: String,
    labelStyle: TextStyle,
    labelColor: Color,
    leading: @Composable () -> Unit,
    value: String,
    valueDetail: String?,
    valueStyle: TextStyle,
    valueColor: Color,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = labelStyle,
            color = labelColor,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading()
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = value,
                    style = valueStyle,
                    color = valueColor,
                    fontWeight = FontWeight.Medium,
                )
                if (valueDetail != null) {
                    Text(
                        text = valueDetail,
                        style = valueStyle,
                        color = labelColor,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

/**
 * 应用图标；拿不到 ApplicationInfo（经 shell 转发、包已卸载）时退化成盾牌。
 *
 * `AppIconImage` 本身按 `LocalUiMode` 选占位色，所以这里只要保证
 * `LocalUiMode` 被正确提供（见 `BlockedEventPopupActivity`），两种模式都安全。
 */
@Composable
private fun AppBadge(
    applicationInfo: ApplicationInfo?,
    label: String,
    fallbackTint: Color,
    icon: IconSlot,
) {
    Box(
        modifier = Modifier.size(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (applicationInfo != null) {
            AppIconImage(
                modifier = Modifier.fillMaxSize(),
                applicationInfo = applicationInfo,
                label = label,
            )
        } else {
            icon(fallbackTint, 20.dp)
        }
    }
}

/**
 * 原始命令块。
 *
 * 等宽 + 可选中：这不是装饰。用户/开发者要靠它自己判断"这条命令到底想干什么"，
 * 而对比两条命令的差异需要能复制。限高 + 滚动则保证超长命令不会把卡片撑到
 * 屏幕之外 —— 那样连"知道了"都点不到，等于把用户困在弹窗里。
 */
@Composable
private fun CommandBlock(
    command: String,
    label: String,
    labelStyle: TextStyle,
    bodyStyle: TextStyle,
    labelColor: Color,
    textColor: Color,
    containerColor: Color,
    borderColor: Color,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = labelStyle,
            color = labelColor,
        )
        Spacer(Modifier.height(6.dp))
        val shape = RoundedCornerShape(12.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(containerColor)
                /*
                 * 一条极淡的边界。深色主题下命令块的底色与卡片底色非常接近，
                 * 光靠明度差分不出来 —— 而"这段是命令原文"这件事必须一眼可辨，
                 * 否则用户会把命令当成标题的一部分读过去。
                 */
                .border(1.dp, borderColor, shape)
                .heightIn(max = CommandMaxHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            SelectionContainer {
                Text(
                    text = command.ifBlank { stringResource(R.string.blocked_popup_command_empty) },
                    style = bodyStyle,
                    color = textColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Start,
                )
            }
        }
    }
}

/**
 * 倒计时条。
 *
 * 有它用户才知道"这东西会自己消失"，不会手忙脚乱去找关闭按钮；
 * 进度在**减少**而不是增加，读起来就是"还剩多久"。
 *
 * 用两个 Box 手画而不是用进度条组件：这里只需要"剩余宽度"，
 * 而两种主题下的进度条 API、尺寸、内外边距都不一样，代码量反而更大。
 */
@Composable
private fun CountdownBar(
    progress: Float,
    track: Color,
    fill: Color,
    modifier: Modifier = Modifier,
) {
    val remaining = (1f - progress).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(4.dp)
            .clip(CircleShape)
            .background(track),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(remaining)
                .height(4.dp)
                .clip(CircleShape)
                .background(fill),
        )
    }
}

/**
 * 解析包名对应的 ApplicationInfo（用于显示图标）。
 *
 * 失败很常见，而且**不是错误**：调用方可能是 uid 2000（没有对应包）、
 * 目标包可能刚被卸载。两种情况都返回 null，由 UI 退化成盾牌占位。
 */
internal fun resolveApplicationInfo(context: Context, packageName: String?): ApplicationInfo? {
    if (packageName.isNullOrBlank()) return null
    return runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
}
