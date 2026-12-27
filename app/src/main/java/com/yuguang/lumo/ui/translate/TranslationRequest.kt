package com.yuguang.lumo.ui.translate

/**
 * 一次文字翻译的不可变请求。
 *
 * 之前翻译只读 `state.input` 加一个 `translating` 布尔：请求在飞的时候再输入，
 * 新的自动翻译会被 `translating` 挡掉并且不再重排；等旧请求回来，
 * 它会把旧译文写进已经改过的输入框。把「这次翻什么」固化成一个带 [generation] 的值，
 * 回写时比对代次即可丢弃过期结果。
 *
 * @param generation 单调递增的代次；只有与当前代次一致的结果才允许回写界面。
 */
data class TranslationRequest(
    val text: String,
    val source: String,
    val target: String,
    val model: String,
    val generation: Long,
    /** true 表示要写进翻译记录（手点「翻译」），false 表示自动预览。 */
    val save: Boolean,
)

/**
 * 代次分配与结果归属判定。
 *
 * 抽成纯函数是为了能单测：竞态的本质是「旧请求不许写新结果」，
 * 这一点与协程调度无关，可以脱离 Android 验证。
 */
class TranslationGeneration {
    private var current = 0L

    /** 开始一次新请求，返回它应当携带的代次。 */
    fun next(): Long {
        current += 1
        return current
    }

    /** 当前最新代次；没有请求时为 0。 */
    fun now(): Long = current

    /** 只有最新那次请求的结果可以落到界面上。 */
    fun isCurrent(generation: Long): Boolean = generation == current

    /** 取消/清空输入时作废在飞的结果。 */
    fun invalidate() {
        current += 1
    }
}

/** A translation in this screen can only be reused for the same language pair and route. */
internal data class TranslationKey(
    val text: String,
    val source: String,
    val target: String,
    val model: String,
    val tier: com.yuguang.lumo.domain.model.SpeechTier,
    val revision: Long,
    val sessionRevision: Long = 0L,
)

/** Held only in this page's ViewModel. No saved-state bundle, preference or navigation argument. */
internal class TranslationReplySource(
    val original: String,
    val sourceLanguage: String,
    private val sessionRevision: Long,
    private val gatewayRevision: Long,
    val initialIntent: String = "",
) {
    fun matches(session: Long, gateway: Long): Boolean =
        session == sessionRevision && gateway == gatewayRevision
}

internal class TranslationPreviewCache {
    private data class Preview(val value: String, val created: Long)
    private val previews = LinkedHashMap<TranslationKey, Preview>(16, 0.75f, true)

    fun get(key: TranslationKey, now: Long): String? {
        val result = previews[key] ?: return null
        if (now - result.created in 0..90_000L) return result.value
        previews.remove(key)
        return null
    }

    fun put(key: TranslationKey, value: String, now: Long) {
        if (key.text.length !in 1..256 || value.isBlank() || value.length > 2048) return
        previews[key] = Preview(value, now)
        if (previews.size > 16) previews.remove(previews.keys.first())
    }

    fun clear() = previews.clear()
}

/** One editor, one request. A tap during preview upgrades that request without resending it. */
internal class TranslationQueue {
    class Ticket(val key: TranslationKey, val request: TranslationRequest) {
        var saveRequested = request.save
            internal set
    }

    private val generation = TranslationGeneration()
    var active: Ticket? = null
        private set

    fun acquire(key: TranslationKey, save: Boolean): Ticket {
        val running = active
        if (running?.key == key) {
            if (save) running.saveRequested = true
            return running
        }
        return Ticket(
            key,
            TranslationRequest(key.text, key.source, key.target, key.model, generation.next(), save),
        ).also { active = it }
    }

    /** Only the first terminal event of the current request is allowed to change UI or history. */
    fun finish(ticket: Ticket): Boolean {
        if (active !== ticket || !generation.isCurrent(ticket.request.generation)) return false
        active = null
        return true
    }

    fun invalidate() {
        generation.invalidate()
        active = null
    }
}

/** Selection/cursor moves never submit. IME commit may keep the exact same underlying string. */
internal enum class TranslationInputChange {
    Selection, Composing, Committed, Cleared;

    companion object {
        fun classify(before: String, beforeComposing: Boolean, after: String, composing: Boolean): TranslationInputChange {
            if (beforeComposing == composing && (before == after || before.trim() == after.trim())) return Selection
            if (composing) return Composing
            return if (after.isBlank()) Cleared else Committed
        }
    }
}

/** Applied only to committed input. Frequent edits or a recent paid preview slow the next preview. */
internal class TranslationCadence {
    private var previousEdit: Long? = null
    private var previousPreview: Long? = null
    private var burst = 0

    fun delayMs(text: String, now: Long): Long {
        burst = if (previousEdit?.let { now - it in 0..350L } == true) burst + 1 else 1
        previousEdit = now
        if (burst > 6 || previousPreview?.let { now - it in 0..1_500L } == true) return 600L
        // Avoid scanning a whole document (or splitting a surrogate pair) on each edit.
        val short = text.length <= 80 && text.codePointCount(0, text.length) <= 40 &&
            '\n' !in text && '\r' !in text
        return if (short) 250L else 600L
    }

    fun dispatched(now: Long) {
        previousPreview = now
    }
}

/** One literal match only. A stale dialog must never edit another version of the same text. */
internal data class TranslationWordEdit(
    val original: String,
    val start: Int,
    val word: String,
    val replacement: String,
) {
    fun applyTo(current: String): String? {
        if (current != original || word.isBlank() || replacement.isBlank() || word == replacement) return null
        if (start < 0 || !current.startsWith(word, start)) return null
        return current.replaceRange(start, start + word.length, replacement)
    }
}

internal fun translationMatches(text: String, word: String): List<Int> {
    if (word.isBlank()) return emptyList()
    return buildList {
        var from = 0
        while (from < text.length) {
            val at = text.indexOf(word, from)
            if (at < 0) break
            add(at)
            from = at + word.length
        }
    }
}
