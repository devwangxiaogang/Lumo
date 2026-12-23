package com.yuguang.lumo.domain.council

import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.VoiceChoice
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 诸神圆桌中的一位辩手席位。 */
data class CouncilSeat(
    val id: String,
    val name: String,
    val roleTitle: String,
    val personaPrompt: String,
    val provider: ProviderId,
    val model: String,
    val voice: VoiceChoice = VoiceChoice.FEMALE,
    val pitch: Float = 1.0f,
    val rate: Float = 1.0f,
)

/** 圆桌发言类型：立论 / 交锋 / 用户拍案插话 / 裁判终审。 */
enum class CouncilEntryKind {
    OPENING,
    REBUTTAL,
    INTERJECTION,
    VERDICT,
    ;

    companion object {
        fun fromWire(raw: String): CouncilEntryKind =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: OPENING
    }
}

/** 圆桌里的一条发言。 */
data class CouncilEntry(
    val id: Long,
    val sessionId: Long,
    val round: Int,
    val seatId: String,
    val speakerName: String,
    val roleTitle: String,
    val provider: ProviderId,
    val model: String,
    val kind: CouncilEntryKind,
    val content: String,
    val reasoning: String = "",
    val status: MessageStatus = MessageStatus.DONE,
    val error: String = "",
    val createdAt: Long = 0L,
)

/** 一场完整的圆桌辩论会话。 */
data class CouncilSession(
    val id: Long,
    val topic: String,
    val seats: List<CouncilSeat>,
    val judgeProvider: ProviderId,
    val judgeModel: String,
    val currentRound: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val entries: List<CouncilEntry> = emptyList(),
)

/** 席位持久化 JSON DTO。 */
@Serializable
data class CouncilSeatDto(
    val id: String,
    val name: String,
    val roleTitle: String,
    val personaPrompt: String,
    val provider: String,
    val model: String,
    val voice: String = VoiceChoice.FEMALE.name,
    val pitch: Float = 1.0f,
    val rate: Float = 1.0f,
)

object CouncilSeatCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun encode(seats: List<CouncilSeat>): String = json.encodeToString(
        seats.map {
            CouncilSeatDto(
                id = it.id,
                name = it.name,
                roleTitle = it.roleTitle,
                personaPrompt = it.personaPrompt,
                provider = it.provider.name,
                model = it.model,
                voice = it.voice.name,
                pitch = it.pitch,
                rate = it.rate,
            )
        },
    )

    fun decode(raw: String): List<CouncilSeat> = runCatching {
        json.decodeFromString<List<CouncilSeatDto>>(raw).map { dto ->
            val provider = runCatching { ProviderId.valueOf(dto.provider) }.getOrDefault(ProviderId.FREE)
            val voice = runCatching { VoiceChoice.valueOf(dto.voice) }.getOrDefault(VoiceChoice.FEMALE)
                .let { if (it == VoiceChoice.CLONE) VoiceChoice.FEMALE else it }
            CouncilSeat(
                id = dto.id,
                name = dto.name,
                roleTitle = dto.roleTitle,
                personaPrompt = dto.personaPrompt,
                provider = provider,
                model = dto.model.ifBlank { provider.defaultModel },
                voice = voice,
                pitch = dto.pitch.coerceIn(0.6f, 1.5f),
                rate = dto.rate.coerceIn(0.7f, 1.5f),
            )
        }
    }.getOrDefault(emptyList())
}

/**
 * 内置 4 席圆桌预设：每位辩手拥有鲜明立场、独立声线与语速音调，
 * 让「圆桌播客」与跨模型辩论都有极强辨识度。
 */
fun defaultCouncilSeats(
    provider: ProviderId,
    model: String,
    isEnglish: Boolean,
): List<CouncilSeat> = if (isEnglish) {
    listOf(
        CouncilSeat(
            id = "architect",
            name = "Critical Architect",
            roleTitle = "Systems & Risk",
            personaPrompt = "Focus on architecture trade-offs, failure modes, maintainability, and hidden engineering costs. Be direct and rigorous.",
            provider = provider,
            model = model,
            voice = VoiceChoice.MALE,
            pitch = 0.88f,
            rate = 0.98f,
        ),
        CouncilSeat(
            id = "pm",
            name = "Practical PM",
            roleTitle = "Value & Delivery",
            personaPrompt = "Focus on user value, shipping speed, measurable ROI, and realistic priorities. Push back against over-engineering.",
            provider = provider,
            model = model,
            voice = VoiceChoice.FEMALE,
            pitch = 1.04f,
            rate = 1.05f,
        ),
        CouncilSeat(
            id = "hacker",
            name = "Creative Hacker",
            roleTitle = "Breakthrough & Leverage",
            personaPrompt = "Challenge conventional assumptions with bold, high-leverage alternatives and surprising shortcuts that create outsized impact.",
            provider = provider,
            model = model,
            voice = VoiceChoice.MALE,
            pitch = 1.14f,
            rate = 1.08f,
        ),
        CouncilSeat(
            id = "humanist",
            name = "Balanced Humanist",
            roleTitle = "Ethics & Long-Term",
            personaPrompt = "Weigh human experience, cognitive load, trust, aesthetics, and long-term consequences beyond raw metrics.",
            provider = provider,
            model = model,
            voice = VoiceChoice.FEMALE,
            pitch = 0.94f,
            rate = 0.94f,
        ),
    )
} else {
    listOf(
        CouncilSeat(
            id = "architect",
            name = "批判架构师",
            roleTitle = "系统与风险",
            personaPrompt = "聚焦架构权衡、失败边界、长期可维护性与隐性技术债。直击盲点、严密推演，不和稀泥。",
            provider = provider,
            model = model,
            voice = VoiceChoice.MALE,
            pitch = 0.88f,
            rate = 0.98f,
        ),
        CouncilSeat(
            id = "pm",
            name = "务实产品经理",
            roleTitle = "价值与落地",
            personaPrompt = "聚焦用户真实痛点、投入产出比、MVP 节奏与可执行优先级，敢于砍掉过度设计。",
            provider = provider,
            model = model,
            voice = VoiceChoice.FEMALE,
            pitch = 1.04f,
            rate = 1.05f,
        ),
        CouncilSeat(
            id = "hacker",
            name = "狂想黑客",
            roleTitle = "破局与杠杆",
            personaPrompt = "跳出常规思路，提出高杠杆、反常识、极具冲击力的破局方案与巧妙捷径。",
            provider = provider,
            model = model,
            voice = VoiceChoice.MALE,
            pitch = 1.14f,
            rate = 1.08f,
        ),
        CouncilSeat(
            id = "humanist",
            name = "人文权衡者",
            roleTitle = "体验与远见",
            personaPrompt = "审视人的感受、审美体验、信任成本、伦理边界与更长远的社会/个体影响。",
            provider = provider,
            model = model,
            voice = VoiceChoice.FEMALE,
            pitch = 0.94f,
            rate = 0.94f,
        ),
    )
}
