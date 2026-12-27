package com.yuguang.lumo.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.data.IncomingShare
import com.yuguang.lumo.data.IncomingShareBus
import com.yuguang.lumo.data.TranslateSeedBus
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 分享内容或桌面快捷方式要跳到哪里。 */
sealed interface ShareTarget {
    data object Translate : ShareTarget

    data object Voice : ShareTarget
    data object QuickNote : ShareTarget
    data object Review : ShareTarget
    data object Live : ShareTarget

    data class Chat(val conversationId: Long) : ShareTarget

    data class Artifact(val artifactId: Long) : ShareTarget
}

/**
 * 把系统分享 / 文字处理 / 桌面造物快捷方式的内容落到界面上。
 *
 * 文本分享新建会话并预填草稿；图片分享新建会话；文字处理直接进翻译页；
 * 桌面造物快捷方式直达造物画卷；灵犀条可直达语音、翻译或指定会话。一律不自动发送。
 */
@HiltViewModel
class ShareViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shareBus: IncomingShareBus,
    private val translateSeedBus: TranslateSeedBus,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    val pending: StateFlow<IncomingShare?> = shareBus.pending

    fun handlePending(onTarget: (ShareTarget) -> Unit) {
        // shareBus.consume() 原子取出并清空，既防旋转重放，也允许热启动 onNewIntent 连续响应。
        val incoming = shareBus.consume() ?: return
        viewModelScope.launch {
            when (incoming) {
                is IncomingShare.Translate -> onTarget(ShareTarget.Translate)
                IncomingShare.OpenTranslate -> onTarget(ShareTarget.Translate)
                IncomingShare.QuickNote -> onTarget(ShareTarget.QuickNote)
                IncomingShare.Review -> onTarget(ShareTarget.Review)
                IncomingShare.OpenLive -> onTarget(ShareTarget.Live)
                IncomingShare.OpenVoice -> onTarget(ShareTarget.Voice)
                is IncomingShare.OpenChat -> onTarget(ShareTarget.Chat(incoming.conversationId))
                is IncomingShare.OpenArtifact -> onTarget(ShareTarget.Artifact(incoming.artifactId))
                is IncomingShare.Text -> {
                    val id = newConversation()
                    chatRepository.setDraft(id, incoming.text)
                    onTarget(ShareTarget.Chat(id))
                }
                is IncomingShare.Images -> {
                    val id = newConversation()
                    chatRepository.setDraftImages(id, incoming.uris)
                    onTarget(ShareTarget.Chat(id))
                }
            }
        }
    }

    /** 斜杠指令 /translate：把文本交给翻译页预填。 */
    fun seedTranslate(text: String) {
        translateSeedBus.offer(text)
    }

    private suspend fun newConversation(): Long {
        val selected = settingsRepository.startingModel()
        return chatRepository.createConversation(selected.provider, selected.model)
    }
}
