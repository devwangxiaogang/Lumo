package com.yuguang.lumo.ui.shell

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.liquidGlass
import com.yuguang.lumo.ui.theme.LocalIsDarkTheme
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalMotionEnabled
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.Skin

/**
 * iOS 26 悬浮 3+1 液态玻璃导航：
 * - 左侧：三段式悬浮液态玻璃药丸（对话 / 翻译 / 语音），选中胶囊以阻尼弹簧横向滑动；
 * - 右侧：独立圆形「＋」新建对话悬浮按钮，一点直达，零多余跳转；
 * - 性能：滑动、按压缩放与透明度全部在 `graphicsLayer` 阶段读取，切换 Tab 零整栏布局跳动。
 */
@Composable
fun AppBottomBar(
    selected: AppSection,
    dark: Boolean = false,
    onSelect: (AppSection) -> Unit,
    onNewChat: (() -> Unit)? = null,
    onNewNote: (() -> Unit)? = null,
) {
    val palette = LocalLumoPalette.current
    val scheme = MaterialTheme.colorScheme
    val apple = LocalSkin.current == Skin.Apple
    val isDark = dark || LocalIsDarkTheme.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val motion = LocalMotionEnabled.current
    val haptic = LocalHapticFeedback.current

    val items = remember {
        listOf(
            Triple(AppSection.Chat, LumoIcons.Chat, R.string.nav_chat),
            Triple(AppSection.Translate, LumoIcons.Translate, R.string.nav_translate),
            Triple(AppSection.VoiceChat, LumoIcons.Voice, R.string.nav_voice),
        )
    }
    val selectedIndex = when (selected) {
        AppSection.Chat -> 0
        AppSection.Translate -> 1
        AppSection.VoiceChat -> 2
        AppSection.Settings -> 0
    }
    val indicatorOffset by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (motion) {
            spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow)
        } else {
            snap()
        },
        label = "navPillSlide",
    )

    val pillShape = RoundedCornerShape(32.dp)
    val capsuleColor = if (apple) {
        if (isDark) Color.White.copy(alpha = 0.14f) else scheme.primary.copy(alpha = 0.12f)
    } else {
        scheme.primary.copy(alpha = 0.12f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧：液态玻璃三键药丸
        Box(
            modifier = Modifier
                .weight(1f)
                .height(60.dp)
                .liquidGlass(shape = pillShape, tone = GlassTone.Paper, level = 1f)
                .padding(horizontal = 5.dp, vertical = 5.dp),
        ) {
            // 滑动选中底片：在 Draw/Layer 阶段位移，零重组
            Box(
                modifier = Modifier
                    .fillMaxWidth(1f / items.size)
                    .height(50.dp)
                    .graphicsLayer {
                        val slotWidth = size.width
                        translationX = slotWidth * indicatorOffset * if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
                    }
                    .clip(RoundedCornerShape(26.dp))
                    .background(capsuleColor),
            )
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { (section, icon, labelRes) ->
                    NavPill(
                        icon = icon,
                        label = stringResource(labelRes),
                        active = section == selected,
                        apple = apple,
                        activeTint = scheme.primary,
                        inactiveTint = scheme.onSurfaceVariant,
                        cinnabar = palette.cinnabar,
                        motion = motion,
                        onClick = {
                            if (section != selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(section)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 右侧：独立圆形「＋」新建悬浮液态玻璃按钮
        if (onNewChat != null) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(
                targetValue = if (pressed) 0.90f else 1f,
                animationSpec = if (motion) spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium) else snap(),
                label = "fabScale",
            )
            val newChatLabel = stringResource(R.string.nav_new_chat)
            val plusColor = if (apple) scheme.primary else palette.cinnabar

            Box(
                modifier = Modifier
                    .size(60.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .liquidGlass(shape = CircleShape, tone = GlassTone.Paper, level = 1f)
                    .semantics { contentDescription = newChatLabel }
                    .combinedClickable(
                        onLongClickLabel = if (onNewNote != null) stringResource(R.string.sp_note) else null,
                        onLongClick = onNewNote,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onNewChat()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .drawWithCache {
                            val stroke = 2.4.dp.toPx()
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val pad = stroke / 2f
                            onDrawBehind {
                                drawLine(
                                    color = plusColor,
                                    start = Offset(pad, cy),
                                    end = Offset(size.width - pad, cy),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round,
                                )
                                drawLine(
                                    color = plusColor,
                                    start = Offset(cx, pad),
                                    end = Offset(cx, size.height - pad),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round,
                                )
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun NavPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    apple: Boolean,
    activeTint: Color,
    inactiveTint: Color,
    cinnabar: Color,
    motion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.92f
            active -> 1.06f
            else -> 1f
        },
        animationSpec = if (motion) {
            spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium)
        } else {
            snap()
        },
        label = "navScale",
    )
    val tint = if (active) activeTint else inactiveTint

    Column(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(26.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier
                .size(21.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = tint,
            maxLines = 1,
        )
        if (!apple && active) {
            Box(
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(3.dp)
                    .background(cinnabar, CircleShape),
            )
        }
    }
}
