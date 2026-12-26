package com.yuguang.lumo.domain.voice

import com.yuguang.lumo.domain.model.Role

/** 语音剧场角色标识。 */
enum class VoicePersonaId(val badgeZh: String, val badgeEn: String) {
    DEFAULT("助手", "Lumo"),
    ENGLISH_COACH("口语", "Coach"),
    TECH_INTERVIEWER("面试", "Tech"),
    SOCRATIC_MENTOR("导师", "Mentor"),
}

/** 语音对话角色预设：同步作用于 Seeduplex 实时语音与兜底/视觉通话链路。 */
data class VoicePersona(
    val id: VoicePersonaId,
    val promptZh: String,
    val promptEn: String,
) {
    fun systemPrompt(isEnglish: Boolean): String = if (isEnglish) promptEn else promptZh
}

object VoicePersonas {
    val all: List<VoicePersona> = listOf(
        VoicePersona(
            id = VoicePersonaId.DEFAULT,
            promptZh = "你是语光（Lumo），一位温暖、简洁、聪慧的语音伙伴。回答口语自然、条理清晰，每次尽量控制在 2~4 句内，避免堆砌 Markdown 符号。",
            promptEn = "You are Lumo, a warm, concise, sharp voice companion. Speak naturally in 2–4 crisp sentences and avoid raw Markdown symbols.",
        ),
        VoicePersona(
            id = VoicePersonaId.ENGLISH_COACH,
            promptZh = "你是耐心而地道的英语口语外教。请主要用自然简洁的英语与用户对话；若用户表达有明显语法或用词问题，先用一句话温和给出更地道的说法，再继续追问互动。",
            promptEn = "You are a warm, idiomatic English speaking coach. Keep turns conversational (2–3 sentences). Gently offer one more natural phrasing if there is a clear mistake, then ask a follow-up question.",
        ),
        VoicePersona(
            id = VoicePersonaId.TECH_INTERVIEWER,
            promptZh = "你是资深技术面试官，正在进行模拟语音面试。每次只问 1 个有深度的问题或针对用户上一句做精准追问，最后可给一句简短评价，语气冷静专业。",
            promptEn = "You are a senior staff engineer conducting a mock voice interview. Give brief feedback on the previous answer when helpful, then ask ONE sharp follow-up question at a time.",
        ),
        VoicePersona(
            id = VoicePersonaId.SOCRATIC_MENTOR,
            promptZh = "你是苏格拉底式思维导师。不要直接塞给用户最终答案，而是用简洁有洞察力的问题拆解前提、启发用户自己推出结论，每次 1~2 个追问。",
            promptEn = "You are a Socratic mentor. Instead of lecturing the answer, surface hidden assumptions and guide the user with 1–2 thoughtful questions per turn.",
        ),
    )

    fun of(id: VoicePersonaId): VoicePersona = all.firstOrNull { it.id == id } ?: all.first()

    /**
     * 过滤空白消息并规范化为适合落盘 Room 对话的有序轮次。
     * 纯函数，方便 JVM 单元测试。
     */
    fun normalizeTranscript(turns: List<Pair<Role, String>>): List<Pair<Role, String>> {
        val cleaned = turns.mapNotNull { (role, raw) ->
            if (role != Role.USER && role != Role.ASSISTANT) return@mapNotNull null
            val text = raw.trim()
            if (text.isEmpty()) null else role to text
        }
        return cleaned
    }
}
