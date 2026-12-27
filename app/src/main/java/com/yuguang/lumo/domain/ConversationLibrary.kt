package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.model.Conversation

/** A shelf is the first selection boundary. No action moves an item from an unseen shelf. */
enum class ConversationShelf { INBOX, ARCHIVE, TRASH }

val Conversation.shelf: ConversationShelf
    get() = when {
        trashedAt > 0L -> ConversationShelf.TRASH
        archived -> ConversationShelf.ARCHIVE
        else -> ConversationShelf.INBOX
    }

enum class LibraryFilter { ALL, EMPTY, OLD_30, OLD_90, PINNED, ATTACHMENTS }

enum class LibraryAction {
    ARCHIVE, UNARCHIVE, PIN, UNPIN, TRASH, RESTORE, PURGE;

    fun allowed(row: Conversation): Boolean = when (this) {
        ARCHIVE -> row.shelf == ConversationShelf.INBOX
        UNARCHIVE -> row.shelf == ConversationShelf.ARCHIVE
        PIN -> !row.pinned && row.shelf != ConversationShelf.TRASH
        UNPIN -> row.pinned && row.shelf != ConversationShelf.TRASH
        TRASH -> row.shelf != ConversationShelf.TRASH
        RESTORE, PURGE -> row.shelf == ConversationShelf.TRASH
    }

    fun inverse(): LibraryAction? = when (this) {
        ARCHIVE -> UNARCHIVE
        UNARCHIVE -> ARCHIVE
        PIN -> UNPIN
        UNPIN -> PIN
        TRASH -> RESTORE
        RESTORE, PURGE -> null
    }

    fun after(row: Conversation, now: Long): Conversation = when (this) {
        ARCHIVE -> row.copy(archived = true)
        UNARCHIVE -> row.copy(archived = false)
        PIN -> row.copy(pinned = true)
        UNPIN -> row.copy(pinned = false)
        TRASH -> row.copy(trashedAt = now)
        RESTORE -> row.copy(trashedAt = 0L)
        PURGE -> error("Purged conversations have no successor")
    }
}

data class LibraryChange(
    val action: LibraryAction,
    val affected: Int,
    val skipped: Int,
    val undoRows: List<Conversation> = emptyList(),
    val cleanupFailures: Int = 0,
)

data class LibrarySearch(
    val shelf: ConversationShelf,
    val filter: LibraryFilter = LibraryFilter.ALL,
    val query: String = "",
    val oldestFirst: Boolean = false,
) {
    fun results(
        conversations: List<Conversation>,
        bodyMatches: Set<Long>,
        now: Long,
        label: (Conversation) -> String = { "" },
    ): List<Conversation> {
        val needle = query.trim()
        val filtered = conversations.filter { row ->
            row.shelf == shelf && when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.EMPTY -> row.preview == null && !row.hasAttachments
                LibraryFilter.OLD_30 -> row.updatedAt <= now - 30 * DAY
                LibraryFilter.OLD_90 -> row.updatedAt <= now - 90 * DAY
                LibraryFilter.PINNED -> row.pinned
                LibraryFilter.ATTACHMENTS -> row.hasAttachments
            } && (needle.isEmpty() || row.id in bodyMatches ||
                row.title.contains(needle, ignoreCase = true) ||
                row.preview.orEmpty().contains(needle, ignoreCase = true) ||
                row.model.contains(needle, ignoreCase = true) ||
                label(row).contains(needle, ignoreCase = true))
        }
        val comparator = compareBy<Conversation> { if (shelf == ConversationShelf.TRASH) it.trashedAt else it.updatedAt }
            .thenBy { it.id }
        return filtered.sortedWith(if (oldestFirst) comparator else comparator.reversed())
    }

    companion object {
        private const val DAY = 86_400_000L

        /** User-selected pins are explicit. A bulk shortcut never adds other pinned conversations. */
        fun toggleAll(rows: List<Conversation>, selected: Set<Long>): Set<Long> {
            val eligible = rows.filterNot { it.pinned }.mapTo(hashSetOf()) { it.id }
            val explicitPins = rows.filter { it.pinned && it.id in selected }.mapTo(hashSetOf()) { it.id }
            return if (selected.containsAll(eligible)) emptySet() else explicitPins + eligible
        }

        fun likePattern(text: String): String =
            "%" + text.trim().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
    }
}
