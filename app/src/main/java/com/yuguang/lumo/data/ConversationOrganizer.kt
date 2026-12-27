package com.yuguang.lumo.data

import androidx.room.withTransaction
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.ChatMediaStore
import com.yuguang.lumo.domain.ConversationShelf
import com.yuguang.lumo.domain.LibraryAction
import com.yuguang.lumo.domain.LibraryChange
import com.yuguang.lumo.domain.LibrarySearch
import com.yuguang.lumo.domain.model.Conversation
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

@Singleton
class ConversationOrganizer @Inject constructor(
    private val db: AppDatabase,
    private val media: ChatMediaStore,
) {
    suspend fun bodyMatches(query: String, shelf: ConversationShelf): Set<Long> {
        if (query.isBlank()) return emptySet()
        return db.conversationDao().containingMessages(
            LibrarySearch.likePattern(query),
            archived = shelf == ConversationShelf.ARCHIVE,
            trash = shelf == ConversationShelf.TRASH,
        ).toHashSet()
    }

    /**
     * Only the IDs from the confirmation snapshot are eligible. Re-read current flags inside
     * the same transaction so a newly pinned, restored or edited item cannot be swept up.
     * Batches stay below SQLite's older argument cap even with several thousand conversations.
     */
    suspend fun apply(
        action: LibraryAction,
        rows: List<Conversation>,
        protectedIds: () -> Set<Long>,
    ): LibraryChange = withContext(Dispatchers.IO) {
        val snapshot = rows.associateBy { it.id }
        val changed = mutableListOf<Conversation>()
        val candidates = linkedSetOf<String>()
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        val dao = db.conversationDao()
        val files = db.attachmentDao()
        db.withTransaction {
            snapshot.keys.chunked(BATCH).forEach { chunk ->
                val busy = protectedIds()
                val eligible = dao.selectionState(chunk).mapNotNull { current ->
                    val row = snapshot.getValue(current.id)
                    row.takeIf {
                        action.allowed(row) && row.id !in busy && !current.streaming &&
                            row.trashedAt == current.trashedAt && row.archived == current.archived &&
                            row.pinned == current.pinned && row.updatedAt == current.updatedAt &&
                            (row.title == current.title || row.title.isBlank() &&
                                (current.title.isBlank() || current.title == "新对话" || current.title == "New chat")) &&
                            (row.preview != null) == current.hasMessages
                    }
                }
                if (eligible.isEmpty()) return@forEach
                val ids = eligible.map { it.id }
                val affected = when (action) {
                    LibraryAction.ARCHIVE -> dao.archiveAll(ids, true)
                    LibraryAction.UNARCHIVE -> dao.archiveAll(ids, false)
                    LibraryAction.PIN -> dao.pinAll(ids, true)
                    LibraryAction.UNPIN -> dao.pinAll(ids, false)
                    LibraryAction.TRASH -> dao.trash(ids, now)
                    LibraryAction.RESTORE -> dao.restore(ids)
                    LibraryAction.PURGE -> {
                        candidates.addAll(files.pathsForConversations(ids))
                        dao.purgeTrash(ids)
                    }
                }
                check(affected == eligible.size)
                changed += eligible
            }
            // A forked branch or another imported conversation may still use the same file.
            candidates.toList().chunked(BATCH).forEach { paths ->
                candidates.removeAll(files.referencedPaths(paths).toSet())
            }
        }
        val failed = withContext(NonCancellable) { media.deleteUnreferenced(candidates) }
        LibraryChange(
            action = action,
            affected = changed.size,
            skipped = snapshot.size - changed.size,
            undoRows = if (action.inverse() != null) changed.map { action.after(it, now) } else emptyList(),
            cleanupFailures = failed,
        )
    }

    private companion object { const val BATCH = 400 }
}
