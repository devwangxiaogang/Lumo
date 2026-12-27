package com.yuguang.lumo.ui.voice

import androidx.room.withTransaction
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role

/** A link exists only for the duration of this call. It can never claim another call by title. */
internal data class VoiceSnapshotLink(val conversationId: Long, val count: Int)

/** A deleted or edited snapshot must not be resurrected or silently overwritten by hanging up. */
internal class VoiceSnapshotChanged : Exception()

internal fun canExtendVoiceSnapshot(
    previous: VoiceSnapshotLink,
    conversation: ConversationEntity?,
    persisted: List<MessageEntity>,
    turns: List<Pair<Role, String>>,
    persona: String,
): Boolean {
    if (conversation == null || conversation.id != previous.conversationId || conversation.trashedAt != 0L ||
        conversation.systemPrompt != persona || previous.count <= 0 ||
        previous.count != persisted.size || turns.size < previous.count
    ) return false
    var parent = 0L
    persisted.forEachIndexed { index, row ->
        val (role, text) = turns[index]
        if (row.conversationId != previous.conversationId || row.parentId != parent ||
            row.role != role.name || row.content != text || row.status != MessageStatus.DONE.name
        ) return false
        parent = row.id
    }
    return conversation.leafMessageId == parent
}

/** Save atomically. Repeated saves of one call append only the newly completed turns. */
internal suspend fun AppDatabase.persistVoiceSnapshot(
    title: String,
    provider: String,
    model: String,
    persona: String,
    turns: List<Pair<Role, String>>,
    previous: VoiceSnapshotLink? = null,
): Long = withTransaction {
    require(turns.isNotEmpty())
    val now = System.currentTimeMillis()
    val existing = previous?.let { link ->
        val chat = conversationDao().get(link.conversationId) ?: throw VoiceSnapshotChanged()
        val saved = messageDao().list(chat.id)
        if (!canExtendVoiceSnapshot(link, chat, saved, turns, persona)) throw VoiceSnapshotChanged()
        if (turns.size == saved.size) return@withTransaction chat.id
        chat to saved.last().createdAt
    }
    val id = existing?.first?.id ?: conversationDao().insert(
        ConversationEntity(title = title, provider = provider, model = model, systemPrompt = persona, updatedAt = now),
    )
    var parent = existing?.first?.leafMessageId ?: 0L
    val start = previous?.count ?: 0
    val created = existing?.let { maxOf(now, it.second + 1) } ?: now
    for (idx in start until turns.size) {
        val (role, content) = turns[idx]
        parent = messageDao().insert(
            MessageEntity(
                conversationId = id, role = role.name, content = content,
                status = MessageStatus.DONE.name, createdAt = created + (idx - start), parentId = parent,
            ),
        )
    }
    if (existing == null) {
        conversationDao().setLeaf(id, parent)
    } else {
        // Preserve the user's current name, pin, model choice and archive state.
        conversationDao().update(existing.first.copy(updatedAt = now, leafMessageId = parent))
    }
    id
}
