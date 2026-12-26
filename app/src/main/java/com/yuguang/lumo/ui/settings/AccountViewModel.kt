package com.yuguang.lumo.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.data.local.TranslationDao
import com.yuguang.lumo.data.remote.MemberClient
import com.yuguang.lumo.data.remote.MemberError
import com.yuguang.lumo.data.remote.Membership
import com.yuguang.lumo.data.remote.StudyCard
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel
class AccountViewModel @Inject constructor(
    settings: SettingsRepository,
    private val client: MemberClient,
    val play: PlaySubscriptions,
    private val reader: SpeechReader,
    dao: TranslationDao,
) : ViewModel() {
    val gateway = settings.observeGateway()
    fun origin(config: GatewayConfig) = client.accountOrigin(config)
    var exempt by mutableStateOf(false)
        private set
    val local = dao.observeAll().map { rows ->
        rows.asSequence().filter { it.sourceText.isNotBlank() && it.targetText.isNotBlank() }
            .map { StudyCard(it.sourceText, it.targetText, it.targetLang) }
            .distinct().take(100).toList()
    }.flowOn(Dispatchers.Default)
    val speaking = reader.speaking
    var member by mutableStateOf<Membership?>(null)
        private set
    var cloud by mutableStateOf<List<StudyCard>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var hasLogin by mutableStateOf(false)
        private set
    private var action: Job? = null

    init {
        viewModelScope.launch {
            gateway.collectLatest { config ->
                action?.cancel()
                busy = false
                message = null
                play.disconnect()
                member = null
                cloud = emptyList()
                hasLogin = client.signedIn(config)
                exempt = false
                if (hasLogin) reload() else if (config.enabled && config.ready) {
                    try {
                        exempt = client.exempt(config)
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        // Keep the sign-in form available on a transient access-check failure.
                    }
                }
            }
        }
    }

    private fun runAction(block: suspend (GatewayConfig) -> Unit) {
        if (busy) return
        val config = gateway.value
        if (origin(config) == null || (config.enabled && !config.ready)) return
        busy = true
        message = null
        action = viewModelScope.launch {
            try {
                block(config)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (config != gateway.value) return@launch
                val code = (failure as? MemberError)?.status
                if (code == 401) {
                    play.disconnect()
                    client.forget(config)
                    cloud = emptyList()
                    member = null
                    hasLogin = false
                }
                message = when (code) {
                    400 -> R.string.member_invalid
                    401 -> R.string.member_expired
                    403 -> if (member == null) R.string.member_denied else R.string.member_required
                    429 -> R.string.member_wait
                    503 -> R.string.member_unavailable
                    else -> R.string.member_network
                }
            } finally {
                if (gateway.value == config) busy = false
            }
        }
    }

    fun login(name: String, password: String, create: Boolean) = runAction { config ->
        client.signIn(config, name, password, create)
        if (!config.enabled) return@runAction
        hasLogin = true
        member = client.status(config)
        exempt = member?.exempt == true
        cloud = client.cards(config)
    }

    fun reload() = runAction { config ->
        member = client.status(config)
        exempt = member?.exempt == true
        cloud = client.cards(config)
    }

    fun logout() = runAction { config ->
        try { client.logout(config) } finally {
            play.disconnect()
            if (gateway.value == config) {
                cloud = emptyList()
                member = null
                hasLogin = false
            }
        }
    }

    fun deleteAccount(password: String) = runAction { config ->
        try {
            client.deleteAccount(config, password)
        } catch (exception: MemberError) {
            if (exception.status != 403) throw exception
            message = R.string.member_check_password
            return@runAction
        }
        play.disconnect()
        cloud = emptyList()
        member = null
        hasLogin = false
        message = R.string.member_removed
    }

    fun verify(accountId: String, purchaseToken: String) {
        val config = gateway.value
        if (!hasLogin || member?.playId != accountId || !config.enabled || !config.ready) {
            play.finishVerification(purchaseToken)
            return
        }
        viewModelScope.launch {
            try {
                val result = client.verify(config, purchaseToken)
                if (config != gateway.value || member?.playId != result.playId) return@launch
                member = result
                message = if (result.plus) R.string.member_paid else R.string.member_pending
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (member?.playId == accountId) message = R.string.member_sync_failed
            } finally {
                play.finishVerification(purchaseToken)
            }
        }
    }

    fun save(card: StudyCard) = runAction { config ->
        cloud = client.cards(config, card = card)
        message = R.string.member_saved
    }
    fun remove(card: StudyCard) = runAction { config ->
        cloud = client.cards(config, removeId = card.id)
    }

    fun speak(card: StudyCard) {
        reader.toggle(viewModelScope, "study-card", card.target, lang = card.lang) {
            message = R.string.tts_failed
        }
    }
    fun stop() { if (reader.speaking.value == "study-card") reader.stop() }
    override fun onCleared() { stop(); play.disconnect() }
}
