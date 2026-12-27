package com.yuguang.lumo.ui.review

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.yuguang.lumo.MainActivity
import com.yuguang.lumo.R
import com.yuguang.lumo.data.IncomingShareBus
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface StudyWidgetServices { fun deck(): StudyDeck }

/** One widget adapts from four shortcuts to a private, opt-in study card. */
class StudyWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val update = intent.action in setOf(
            AppWidgetManager.ACTION_APPWIDGET_UPDATE, AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED,
            AppWidgetManager.ACTION_APPWIDGET_RESTORED, ACTION_REFRESH, ACTION_FLIP,
        )
        if (!update) {
            super.onReceive(context, intent)
            return
        }
        val app = context.applicationContext
        val pending = goAsync()
        val flipId = if (intent.action == ACTION_FLIP) intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1) else -1
        val wantedCard = intent.getLongExtra(EXTRA_CARD, -1)
        val turnOver = intent.getBooleanExtra(EXTRA_SIDE, false)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000L) {
                    updates.withLock {
                        val manager = AppWidgetManager.getInstance(app)
                        val ids = manager.getAppWidgetIds(ComponentName(app, StudyWidget::class.java))
                        if (ids.isEmpty()) return@withLock
                        val store = EntryPointAccessors.fromApplication(app, StudyWidgetServices::class.java).deck()
                        val page = store.page()
                        for (id in ids) {
                            if (flipId != -1 && flipId != id) continue
                            val back = turnOver && id == flipId && wantedCard == page.row?.id
                            val allowed = page.showOnHome && store.homeEnabled()
                            val short = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) in 1..104
                            manager.updateAppWidget(id, build(app, id, page, allowed, back, short))
                        }
                    }
                }
            } catch (_: Exception) {
                // A failed database read must not keep a stale personal phrase on the launcher.
                redact(app)
            } finally {
                pending.finish()
            }
        }
    }

    private fun build(context: Context, id: Int, page: ReviewPage?, allow: Boolean, back: Boolean, compact: Boolean): RemoteViews {
        val card = page?.row?.takeIf { allow && !compact }
        val views = RemoteViews(context.packageName, R.layout.lumo_study)
        fun open(target: String, view: Int) {
            val intent = Intent(context, MainActivity::class.java).setAction(target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            views.setOnClickPendingIntent(view, PendingIntent.getActivity(context, view, intent, FLAGS))
        }
        open(IncomingShareBus.ACTION_REVIEW, R.id.review_open)
        open(IncomingShareBus.ACTION_REVIEW, R.id.study_body)
        open(IncomingShareBus.ACTION_OPEN_TRANSLATE, R.id.study_translate)
        open(IncomingShareBus.ACTION_OPEN_VOICE, R.id.study_voice)
        open(IncomingShareBus.ACTION_NOTE, R.id.study_note)
        views.setViewVisibility(R.id.study_body, if (compact) android.view.View.GONE else android.view.View.VISIBLE)
        views.setTextViewText(R.id.review_open, if (page == null) context.getString(R.string.cue_today)
            else context.getString(R.string.cue_due, page.dueCount))
        val body = if (card != null) {
            if (back) card.targetText else card.sourceText
        } else context.getString(if (page != null && page.nextTime != null && page.dueCount == 0)
            R.string.cue_none else R.string.cue_widget_empty)
        views.setTextViewText(R.id.study_body, body)
        if (card != null) {
            val flip = Intent(context, StudyWidget::class.java).setAction(ACTION_FLIP)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(EXTRA_CARD, card.id).putExtra(EXTRA_SIDE, !back)
            views.setOnClickPendingIntent(R.id.study_body, PendingIntent.getBroadcast(context, id, flip, FLAGS))
        }
        return views
    }

    companion object {
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        private const val ACTION_REFRESH = "com.yuguang.lumo.widget.REFRESH"
        private const val ACTION_FLIP = "com.yuguang.lumo.widget.FLIP"
        private const val EXTRA_CARD = "card"
        private const val EXTRA_SIDE = "side"
        private val updates = Mutex()

        private fun redact(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val widget = StudyWidget()
            manager.getAppWidgetIds(ComponentName(context, StudyWidget::class.java)).forEach { id ->
                manager.updateAppWidget(id, widget.build(context, id, null, false, false, false))
            }
        }

        fun refresh(context: Context) {
            val app = context.applicationContext
            if (AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, StudyWidget::class.java)).isEmpty()) return
            redact(app)
            app.sendBroadcast(Intent(app, StudyWidget::class.java).setAction(ACTION_REFRESH))
        }
    }
}
