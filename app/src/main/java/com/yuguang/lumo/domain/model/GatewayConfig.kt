package com.yuguang.lumo.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** An opt-in, single-device capability. Never include the token in debug output. */
data class GatewayConfig(
    val enabled: Boolean = false,
    val origin: String = "",
    val token: String = "",
    val speechEnabled: Boolean = false,
    /** Process-local generation: identical credentials re-saved cannot revive old work. */
    val revision: Long = 0,
) {
    val ready: Boolean get() = normalizedOrigin(origin) != null && validToken(token)
    val speechReady: Boolean get() = enabled && ready && speechEnabled

    fun effective(direct: ProviderConfig): ProviderConfig {
        if (!enabled) return direct
        // Even an invalid persisted gateway configuration must not fall back to provider defaults.
        val root = normalizedOrigin(origin) ?: "https://gateway-disabled.invalid"
        val provider = direct.provider
        val allowed = ready
        return direct.copy(
            apiKey = if (allowed) token else "",
            baseUrl = "$root/providers/${provider.name.lowercase(java.util.Locale.ROOT)}/v1",
            speechApiKey = if (speechReady && provider == ProviderId.DOUBAO) token else "",
            speechAppId = "",
            speechAccessToken = "",
        )
    }

    override fun toString(): String = "GatewayConfig(enabled=$enabled, origin=<redacted>, token=<redacted>)"

    companion object {
        /** Accept an HTTPS origin only: provider paths are selected by Lumo, not user input. */
        fun normalizedOrigin(input: String): String? {
            val raw = input.trim()
            val url = raw.toHttpUrlOrNull() ?: return null
            if (!raw.startsWith("https://", ignoreCase = true) || !url.isHttps ||
                url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.encodedPath != "/" || url.query != null || url.fragment != null ||
                raw.contains('\\') || raw.substringAfter("://").contains('@')
            ) return null
            // Reject encoded/dot-path tricks that HttpUrl may have already normalized.
            if (raw.substringAfter("://").substringAfter('/', "").isNotEmpty()) return null
            return url.toString().removeSuffix("/")
        }

        fun validToken(input: String): Boolean =
            DEVICE_TOKEN.matches(input)

        private val DEVICE_TOKEN = Regex("lumo_[A-Za-z0-9_-]{43}")
    }
}
