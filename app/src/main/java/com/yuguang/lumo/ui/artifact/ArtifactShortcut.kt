package com.yuguang.lumo.ui.artifact

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Build
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.yuguang.lumo.MainActivity
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.ArtifactRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.yuguang.lumo.data.IncomingShareBus
import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.ui.theme.Skin

/**
 * 将已收藏的离线造物钉到手机桌面快捷方式，点击直达活体画卷。
 *
 * 图标随当前皮肤生成：
 * - 山水（Lumos）：宣纸底 + 朱砂方印「器」；
 * - 弧光（Arcane）：午夜蓝徽 + 古金细边与四芒星。
 */
object ArtifactShortcut {

    private val gate = Mutex()

    // No legacy INSTALL_SHORTCUT broadcast and no new launcher permission.
    internal fun intent(context: Context, id: Long): Intent {
        require(id > 0L)
        return Intent(context, MainActivity::class.java).apply {
            action = IncomingShareBus.ACTION_OPEN_ARTIFACT
            putExtra(IncomingShareBus.EXTRA_ARTIFACT_ID, id)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
    }

    private fun shortcut(context: Context, item: Artifact, skin: Skin): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, ArtifactRules.shortcutId(item.id))
            .setShortLabel(ArtifactRules.label(item, 18))
            .setLongLabel(ArtifactRules.label(item, 40))
            .setIcon(IconCompat.createWithBitmap(renderIcon(skin)))
            .setIntent(intent(context, item.id))
            .build()

    private fun isPinned(context: Context, id: Long): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.getSystemService(ShortcutManager::class.java)?.pinnedShortcuts
                ?.any { it.id == ArtifactRules.shortcutId(id) } == true

    /** Return a message for the request, never claim that the launcher accepted a pin. */
    internal suspend fun request(
        context: Context,
        repository: ArtifactRepository,
        id: Long,
        skin: Skin,
    ): Int = withContext(Dispatchers.IO) {
        if (!gate.tryLock()) return@withContext R.string.ux_artifact_busy
        try {
            val item = if (id > 0) repository.get(id) else null
            when {
                item == null -> R.string.ux_artifact_missing
                !ArtifactRules.canPin(item) -> R.string.ux_artifact_cannot_pin
                Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> R.string.artifact_shortcut_unsupported
                isPinned(context, id) -> {
                    ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut(context, item, skin)))
                    R.string.ux_artifact_already_pinned
                }
                !ShortcutManagerCompat.isRequestPinShortcutSupported(context) -> R.string.artifact_shortcut_unsupported
                ShortcutManagerCompat.requestPinShortcut(context, shortcut(context, item, skin), null) ->
                    R.string.artifact_shortcut_requested
                else -> R.string.artifact_shortcut_unsupported
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            R.string.ux_artifact_pin_failed
        } finally {
            gate.unlock()
        }
    }

    /** A stale launcher icon may outlive this best-effort update. The stage always checks Room. */
    internal suspend fun refresh(context: Context, repository: ArtifactRepository, id: Long, skin: Skin) =
        withContext(Dispatchers.IO) {
            gate.withLock {
                try {
                    if (isPinned(context, id)) {
                        val item = repository.get(id)
                        if (item != null) {
                            ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut(context, item, skin)))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A locked or rate-limited launcher must not undo the local rename.
                }
            }
        }

    internal suspend fun disable(context: Context, id: Long) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && id > 0L) {
                try {
                    context.getSystemService(ShortcutManager::class.java)?.disableShortcuts(
                        listOf(ArtifactRules.shortcutId(id)), context.getString(R.string.ux_artifact_missing),
                    )
                } catch (_: RuntimeException) {
                    // The host still refuses to load a deleted row.
                }
            }
        }
    }

    private fun renderIcon(skin: Skin): Bitmap {
        val size = 192
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(10f, 10f, size - 10f, size - 10f)

        if (skin == Skin.Arcane) {
            // 午夜蓝底 + 古金描边 + 四芒星
            paint.shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                0xFF1E2647.toInt(), 0xFF0E1428.toInt(), Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(rect, 38f, 38f, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6f
            paint.color = 0xFFD6AE5C.toInt()
            canvas.drawRoundRect(RectF(20f, 20f, size - 20f, size - 20f), 30f, 30f, paint)

            paint.style = Paint.Style.FILL
            paint.color = 0xFFF0D793.toInt()
            val cx = size / 2f
            val cy = size / 2f
            val r = 46f
            val w = 13f
            val star = Path().apply {
                moveTo(cx, cy - r)
                quadTo(cx + w * 0.6f, cy - w * 0.6f, cx + r, cy)
                quadTo(cx + w * 0.6f, cy + w * 0.6f, cx, cy + r)
                quadTo(cx - w * 0.6f, cy + w * 0.6f, cx - r, cy)
                quadTo(cx - w * 0.6f, cy - w * 0.6f, cx, cy - r)
                close()
            }
            canvas.drawPath(star, paint)
        } else {
            // 宣纸底 + 朱砂方印 + 宋体「器」
            paint.color = 0xFFF2EADA.toInt()
            canvas.drawRoundRect(rect, 38f, 38f, paint)

            val seal = RectF(32f, 32f, size - 32f, size - 32f)
            paint.color = 0xFFB23A2E.toInt()
            canvas.drawRoundRect(seal, 20f, 20f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3.5f
            paint.color = 0x66FFF6E9
            canvas.drawRoundRect(RectF(42f, 42f, size - 42f, size - 42f), 14f, 14f, paint)

            paint.style = Paint.Style.FILL
            paint.color = 0xFFFFF6E9.toInt()
            paint.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            paint.textSize = 78f
            paint.textAlign = Paint.Align.CENTER
            val fm = paint.fontMetrics
            val baseline = size / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText("器", size / 2f, baseline, paint)
        }
        return bitmap
    }
}
