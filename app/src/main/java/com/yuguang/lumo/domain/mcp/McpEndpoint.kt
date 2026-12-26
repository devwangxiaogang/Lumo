package com.yuguang.lumo.domain.mcp

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Destinations shown during approval never contain query credentials or URL user-info. */
object McpEndpoint {
    fun parse(value: String): HttpUrl? = value.trim().toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }

    fun origin(value: String): String? = parse(value)?.newBuilder()
        ?.encodedPath("/")?.query(null)?.build()?.toString()?.removeSuffix("/")
}
