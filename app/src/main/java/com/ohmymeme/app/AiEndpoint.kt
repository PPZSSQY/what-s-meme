package com.ohmymeme.app

import java.net.URI

internal object AiEndpoint {
    const val DEFAULT = "https://api.deepseek.com"
    fun resolve(input: String): String {
        val base = input.trim().trimEnd('/')
        val uri = URI(base)
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.port == -1 || uri.port in 1..65535)
        return if (uri.path.endsWith("/chat/completions")) base else "$base/chat/completions"
    }
}
