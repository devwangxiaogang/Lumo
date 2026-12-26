package com.yuguang.lumo.ui.quick

import androidx.room.withTransaction
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role

/** Both messages and their active leaf must commit together or no conversation is created. */
internal suspend fun AppDatabase.persistQuickTurn(turn: QuickTurn): Long = withTransaction {
    val now = System.currentTimeMillis()
    val conversation = conversationDao().insert(
        ConversationEntity(
            title = turn.question.take(24), provider = turn.provider, model = turn.model,
            systemPrompt = "", updatedAt = now,
        ),
    )
    val user = messageDao().insert(
        MessageEntity(
            conversationId = conversation, role = Role.USER.name, content = turn.question,
            status = MessageStatus.DONE.name, createdAt = now,
        ),
    )
    val assistant = messageDao().insert(
        MessageEntity(
            conversationId = conversation, role = Role.ASSISTANT.name, content = turn.answer,
            status = MessageStatus.DONE.name, createdAt = now + 1, parentId = user,
        ),
    )
    conversationDao().setLeaf(conversation, assistant)
    conversation
}
