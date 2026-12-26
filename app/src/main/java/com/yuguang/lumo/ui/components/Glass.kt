package com.yuguang.lumo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.theme.LocalIsDarkTheme
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LumoType
import com.yuguang.lumo.ui.theme.Skin

/**
 * 玻璃的三种语气。
 * - [Paper]：主容器，纯净分组表面 / 宣纸磨砂，最常用。
 * - [Cinnabar]：强调色（Apple 蓝 / 朱砂）。
 * - [Celadon]：淡染次级信息 / 可点区域。
 */
enum class GlassTone { Paper, Cinnabar, Celadon }

/**
 * 玻璃底色透明度（level 0 = 最薄，ContrastTest 按它算山水/弧光最坏情形）。
 */
private fun glassAlpha(tone: GlassTone, level: Float, dark: Boolean, apple: Boolean, liquid: Boolean): Float {
    val l = level.coerceIn(0f, 1f)
    if (apple) {
        return when (tone) {
            GlassTone.Paper -> when {
                liquid -> if (dark) 0.72f + 0.10f * l else 0.78f + 0.08f * l
                else -> 1f
            }
            GlassTone.Celadon -> if (dark) 0.18f + 0.10f * l else 0.10f + 0.08f * l
            GlassTone.Cinnabar -> if (dark) 0.20f + 0.12f * l else 0.12f + 0.10f * l
        }
    }
    return when (tone) {
        GlassTone.Paper -> if (dark) 0.62f + 0.18f * l else 0.76f + 0.06f * l
        GlassTone.Celadon -> 0.16f + 0.14f * l
        GlassTone.Cinnabar -> 0.14f + 0.14f * l
    }
}

/**
 * 高性能玻璃表面 Modifier（基于 Modifier.Node + DrawModifierNode）。
 *
 * 彻底替代已废弃的 `Modifier.composed`：
 * - 零子组合（Subcomposition）开销；
 * - 节点内缓存 Outline 与竖直高光 Brush，尺寸/参数未变时不重复分配；
 * - [Skin.Apple] 下严格遵循 HIG 分层：普通卡片为零模糊纯净分组表面，
 *   悬浮导航药丸、吸顶栏与弹窗使用 [liquidGlass] 渲染液态高光玻璃。
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(22.dp),
    tone: GlassTone = GlassTone.Paper,
    level: Float = 1f,
): Modifier = this
    .clip(shape)
    .then(GlassSurfaceElement(shape = shape, tone = tone, level = level, liquid = false))

/**
 * iOS 26 悬浮控制层专用液态玻璃：通透底色 + 0.75dp 顶部 45° 高光边 + 柔和接触阴影。
 * 只用于底栏悬浮药丸、圆形主按钮、吸顶顶栏和半屏弹窗，保证 120Hz 零掉帧。
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(28.dp),
    tone: GlassTone = GlassTone.Paper,
    level: Float = 1f,
): Modifier = this
    .shadow(
        elevation = if (tone == GlassTone.Paper) 10.dp else 4.dp,
        shape = shape,
        clip = false,
        ambientColor = Color.Black.copy(alpha = 0.07f),
        spotColor = Color.Black.copy(alpha = 0.14f),
    )
    .clip(shape)
    .then(GlassSurfaceElement(shape = shape, tone = tone, level = level, liquid = true))

/**
 * 可组合的玻璃表面（不带 clip），给需要在内部再放图片/Canvas 的容器用。
 */
@Composable
fun Modifier.glassSurface(
    shape: Shape = RoundedCornerShape(22.dp),
    tone: GlassTone = GlassTone.Paper,
    level: Float = 1f,
): Modifier {
    val skin = LocalSkin.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val elevation = when {
        tone != GlassTone.Paper -> 0.dp
        skin == Skin.Apple && !dark -> 1.dp + 3.dp * level.coerceIn(0f, 1f)
        skin == Skin.Apple && dark -> 0.dp
        else -> 2.dp + 6.dp * level.coerceIn(0f, 1f)
    }
    return this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (skin == Skin.Apple) 0.04f else 0.08f),
                    spotColor = Color.Black.copy(alpha = if (skin == Skin.Apple) 0.07f else 0.12f),
                )
            } else {
                Modifier
            },
        )
        .then(GlassSurfaceElement(shape = shape, tone = tone, level = level, liquid = false))
}

private data class GlassSurfaceElement(
    val shape: Shape,
    val tone: GlassTone,
    val level: Float,
    val liquid: Boolean,
) : ModifierNodeElement<GlassSurfaceNode>() {
    override fun create(): GlassSurfaceNode = GlassSurfaceNode(shape, tone, level, liquid)

    override fun update(node: GlassSurfaceNode) {
        if (node.shape != shape || node.tone != tone || node.level != level || node.liquid != liquid) {
            node.shape = shape
            node.tone = tone
            node.level = level
            node.liquid = liquid
            node.invalidateCache()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (liquid) "liquidGlass" else "glass"
        properties["shape"] = shape
        properties["tone"] = tone
        properties["level"] = level
    }
}

private class GlassSurfaceNode(
    var shape: Shape,
    var tone: GlassTone,
    var level: Float,
    var liquid: Boolean,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private var cachedSize: Size = Size.Unspecified
    private var cachedDirection: LayoutDirection? = null
    private var cachedDensity: Float = -1f
    private var cachedSkin: Skin? = null
    private var cachedDark: Boolean? = null
    private var cachedOutline: Outline? = null
    private var cachedFill: Color = Color.Transparent
    private var cachedBorderBrush: Brush? = null
    private var cachedStrokePx: Float = 0f
    private val cachedPath = Path()

    fun invalidateCache() {
        cachedSize = Size.Unspecified
        cachedOutline = null
        cachedBorderBrush = null
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        val skin = currentValueOf(LocalSkin)
        val palette = currentValueOf(LocalLumoPalette)
        val dark = currentValueOf(LocalIsDarkTheme)
        val apple = skin == Skin.Apple

        if (cachedSize != size ||
            cachedDirection != layoutDirection ||
            cachedDensity != density ||
            cachedSkin != skin ||
            cachedDark != dark ||
            cachedOutline == null ||
            cachedBorderBrush == null
        ) {
            cachedSize = size
            cachedDirection = layoutDirection
            cachedDensity = density
            cachedSkin = skin
            cachedDark = dark
            val outline = shape.createOutline(size, layoutDirection, this)
            cachedOutline = outline
            cachedPath.rewind()
            cachedPath.addOutline(outline)

            val alpha = glassAlpha(tone, level, dark, apple, liquid)
            val base = when (tone) {
                GlassTone.Paper -> when {
                    apple -> palette.paperGlass
                    dark -> palette.paperGlass
                    else -> lerp(palette.paperGlass, Color.White, 0.22f)
                }
                GlassTone.Cinnabar -> palette.cinnabar
                GlassTone.Celadon -> if (apple) {
                    if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
                } else {
                    if (dark) Color(0xFF7FA9B0) else Color(0xFF35626E)
                }
            }
            cachedFill = base.copy(alpha = alpha)

            cachedStrokePx = when {
                apple && liquid -> 0.75.dp.toPx()
                apple -> 0.5.dp.toPx()
                else -> 1.dp.toPx()
            }

            cachedBorderBrush = when {
                apple && liquid -> if (dark) {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.28f),
                        0.4f to Color.White.copy(alpha = 0.12f),
                        1f to Color.White.copy(alpha = 0.06f),
                    )
                } else {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.92f),
                        0.45f to Color.White.copy(alpha = 0.55f),
                        1f to Color.Black.copy(alpha = 0.07f),
                    )
                }
                apple -> if (dark) {
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.12f),
                        1f to Color.White.copy(alpha = 0.05f),
                    )
                } else {
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.04f),
                        1f to Color.Black.copy(alpha = 0.07f),
                    )
                }
                tone == GlassTone.Paper && dark -> Brush.verticalGradient(
                    0f to Color(0xFFEFE7D6).copy(alpha = 0.14f),
                    0.55f to Color(0xFFEFE7D6).copy(alpha = 0.10f),
                    1f to Color(0xFFEFE7D6).copy(alpha = 0.05f),
                )
                tone == GlassTone.Paper -> Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.45f),
                    0.45f to Color.White.copy(alpha = 0.22f),
                    1f to palette.glassBorder.copy(alpha = 0.30f),
                )
                tone == GlassTone.Cinnabar -> Brush.verticalGradient(
                    0f to palette.cinnabar.copy(alpha = 0.55f),
                    1f to palette.cinnabar.copy(alpha = 0.30f),
                )
                else -> Brush.verticalGradient(
                    0f to base.copy(alpha = 0.42f),
                    1f to base.copy(alpha = 0.24f),
                )
            }
        }

        val outline = cachedOutline ?: return
        drawOutline(outline = outline, color = cachedFill)
        drawContent()
        cachedBorderBrush?.let { brush ->
            drawOutline(outline = outline, brush = brush, style = Stroke(width = cachedStrokePx))
        }
    }
}

/**
 * 分组卡片 / 玻璃卡片：页面里所有「浮在底布上的块」都该用它。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    tone: GlassTone = GlassTone.Paper,
    level: Float = 1f,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val click = if (onClick == null) {
        Modifier
    } else {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    Column(
        modifier = modifier
            .glass(shape = shape, tone = tone, level = level)
            .then(click)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * 胶囊选择片：场景选择、语言切换、模型筛选都用它。
 */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val palette = LocalLumoPalette.current
    val apple = LocalSkin.current == Skin.Apple
    val shape = RoundedCornerShape(percent = 50)
    val accent = if (apple) MaterialTheme.colorScheme.primary else palette.cinnabar
    val container = if (selected) {
        accent.copy(alpha = if (apple) 0.14f else 0.16f)
    } else {
        palette.paperGlass.copy(alpha = if (apple) 0.9f else 0.60f)
    }
    val border = if (selected) {
        accent.copy(alpha = if (apple) 0.35f else 0.48f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = if (apple) 0.45f else 0.55f)
    }
    val content = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = modifier
            .clip(shape)
            .background(container, shape)
            .border(if (apple) 0.5.dp else 1.dp, border, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 顶栏：56dp 高、避开状态栏。
 * Apple 皮肤使用通透液态玻璃吸顶条；山水/弧光保持原有纸色薄纱。
 */
@Composable
fun GlassTopBar(
    title: String?,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = LocalLumoPalette.current
    val scheme = MaterialTheme.colorScheme
    val apple = LocalSkin.current == Skin.Apple
    val dark = scheme.background.luminance() < 0.5f
    val veil = when {
        apple -> palette.paper.copy(alpha = if (dark) 0.82f else 0.85f)
        dark -> palette.paper.copy(alpha = 0.55f)
        else -> palette.paperGlass.copy(alpha = 0.50f)
    }

    Column(modifier = Modifier.fillMaxWidth().background(veil)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = LumoIcons.Back,
                        contentDescription = stringResource(R.string.back),
                        tint = if (apple) scheme.primary else scheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = title.orEmpty(),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = if (apple) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
        InkDivider()
    }
}

/**
 * 分组小标题：Apple 皮肤走 iOS 大写轻量分组标签；山水/弧光保留左朱砂小方印。
 */
@Composable
fun SealedSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    mark: String = "印",
    sealText: String? = null,
) {
    if (LocalSkin.current == Skin.Apple) {
        Text(
            text = text,
            modifier = modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SealBadge(text = sealText ?: mark)
        Text(
            text = text,
            style = LumoType.seal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
