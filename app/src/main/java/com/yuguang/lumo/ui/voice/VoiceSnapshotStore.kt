package com.yuguang.lumo.ui.voice

import androidx.room.withTransaction
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role

/** Persist a complete, immutable transcript snapshot without leaving a partial conversation. */
internal suspend fun AppDatabase.persistVoiceSnapshot(
    title: String,
    provider: String,
    model: String,
    persona: String,
    turns: List<Pair<Role, String>>,
): Long = withTransaction {
    require(turns.isNotEmpty())
    val now = System.currentTimeMillis()
    val id = conversationDao().insert(
        ConversationEntity(title = title, provider = provider, model = model, systemPrompt = persona, updatedAt = now),
    )
    var parent = 0L
    turns.forEachIndexed { idx, (role, content) ->
        parent = messageDao().insert(
            MessageEntity(
                conversationId = id, role = role.name, content = content,
                status = MessageStatus.DONE.name, createdAt = now + idx, parentId = parent,
            ),
        )
    }
    conversationDao().setLeaf(id, parent)
    id
}
