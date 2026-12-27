package com.yuguang.lumo.ui.review

import android.content.Context
import com.yuguang.lumo.data.local.SearchDao
import com.yuguang.lumo.data.local.TranslationEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

internal enum class Answer(val grade: Int) { AGAIN(2), GOOD(4), EASY(5) }

/** SM-2 style intervals. A lapse has a short practice step and never increases the interval. */
internal data class Recall(
    val due: Long = 0L,
    val streak: Int = 0,
    val days: Int = 0,
    val ease: Int = 2500,
) {
    fun rate(answer: Answer, now: Long): Recall {
        val miss = 5 - answer.grade
        val nextEase = (ease + 100 - miss * (80 + miss * 20)).coerceIn(1300, 3500)
        if (answer == Answer.AGAIN) return Recall(now + 600_000L, ease = nextEase)
        val interval = when (streak) {
            0 -> if (answer == Answer.EASY) 3 else 1
            1 -> if (answer == Answer.EASY) 8 else 6
            else -> (days * nextEase / 1000.0).roundToInt().coerceIn(1, 365)
        }
        return Recall(now + interval * 86_400_000L, (streak + 1).coerceAtMost(1000), interval, nextEase)
    }

    fun encode() = listOf(due, streak, days, ease).joinToString("/")
    companion object {
        fun decode(value: String?): Recall = runCatching {
            val parts = requireNotNull(value).split('/')
            require(parts.size == 4)
            Recall(parts[0].toLong(), parts[1].toInt(), parts[2].toInt(), parts[3].toInt()).also {
                require(it.due >= 0 && it.streak in 0..1000 && it.days in 0..365 && it.ease in 1300..3500)
            }
        }.getOrDefault(Recall())
    }
}

internal data class ReviewQueue(val next: Long?, val due: Int, val later: Long?) {
    companion object {
        fun choose(items: List<Long>, reports: Map<Long, Recall>, now: Long): ReviewQueue {
            val dues = items.filter { (reports[it]?.due ?: 0L) <= now }
            // Scheduled cards come before unseen ones. Equal choices keep the database order.
            val overdue = dues.filter { reports.containsKey(it) }.minByOrNull { reports.getValue(it).due }
            return ReviewQueue(overdue ?: dues.firstOrNull(), dues.size,
                items.mapNotNull { reports[it]?.due }.filter { it > now }.minOrNull())
        }
    }
}

internal data class ReviewPage(
    val row: TranslationEntity?,
    val recall: Recall,
    val dueCount: Int,
    val nextTime: Long?,
    val showOnHome: Boolean,
)

@Singleton
class StudyDeck @Inject constructor(
    @ApplicationContext context: Context,
    private val search: SearchDao,
) {
    private val prefs = context.getSharedPreferences("lumo_recall_v1", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    // The deck stores schedules, never copies of the user's translation text.
    internal suspend fun page(): ReviewPage = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ids = search.reviewIds()
            val idSet = ids.toHashSet()
            val raw = prefs.all
            val plans = mutableMapOf<Long, Recall>()
            val expired = prefs.edit()
            raw.forEach { (key, value) ->
                if (!key.startsWith("due/")) return@forEach
                val id = key.removePrefix("due/").toLongOrNull()
                if (id != null && id in idSet) plans[id] = Recall.decode(value as? String)
                else expired.remove(key)
            }
            expired.apply()
            val queue = ReviewQueue.choose(ids, plans, System.currentTimeMillis())
            val card = queue.next?.let { search.observeTranslation(it).first() }
            ReviewPage(card, plans[queue.next] ?: Recall(), queue.due, queue.later, homeEnabled())
        }
    }

    internal fun homeEnabled() = prefs.getBoolean("allow_preview", false)
    internal fun allowPreview(yes: Boolean) = prefs.edit().putBoolean("allow_preview", yes).apply()
    internal suspend fun rate(id: Long, expected: Recall, answer: Answer): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = "due/$id"
            if (Recall.decode(prefs.getString(key, null)) != expected ||
                search.observeTranslation(id).first()?.kind != "TEXT") return@withLock false
            prefs.edit().putString(key, expected.rate(answer, System.currentTimeMillis()).encode()).commit()
        }
    }
}
