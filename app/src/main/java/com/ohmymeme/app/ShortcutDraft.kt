package com.ohmymeme.app

internal object ShortcutDraft {
    fun select(current: String?, blocked: Boolean, cached: String, sameWindow: Boolean, age: Long): String {
        if (blocked) return ""
        val text = current ?: cached.takeIf { sameWindow && age in 0L until 15000L }.orEmpty()
        return AiText.tail(text).ifBlank { "" }
    }
}
