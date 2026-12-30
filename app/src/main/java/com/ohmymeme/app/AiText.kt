package com.ohmymeme.app

import org.json.JSONObject

internal object AiText {
    fun tail(text: String): String {
        val count = text.codePointCount(0, text.length)
        return text.substring(text.offsetByCodePoints(0, (count - 30).coerceAtLeast(0)))
    }

    private fun short(text: String, n: Int = 50): String {
        val s = text.replace(Regex("[\\r\\n]+"), " ")
        return s.substring(0, s.offsetByCodePoints(0, minOf(n, s.codePointCount(0, s.length))))
    }

    fun describe(json: JSONObject): String {
        fun field(name: String): String {
            val value = json.opt(name) as? String
            if (name == "ocr" && json.has(name) && json.isNull(name)) return ""
            if (value == null) throw AiDiagnostics.Invalid("字段 $name 缺失或类型错误")
            if (name != "ocr" && value.isBlank()) throw AiDiagnostics.Invalid("字段 $name 为空")
            return short(value)
        }
        val character = (json.opt("character") as? String)?.trim()
            ?.takeUnless { it.lowercase() in setOf("未知","无","不详","不确定","无法确定","无法识别","无名","无名之辈","unknown","null","none","n/a") }
            ?.let { short(it) }.orEmpty()
        val meaning = field("meaning")
        val elements = field("elements")
        val emotions = json.opt("emotions")
        val values = when (emotions) {
            is org.json.JSONArray -> (0 until emotions.length()).mapNotNull { emotions.opt(it) as? String }
            is String -> emotions.split('、',',','，','/','；',';')
            else -> throw AiDiagnostics.Invalid("情感字段 emotions 缺失或类型错误")
        }
        val tags = values.map { short(it.trim(),12) }.filter { it.isNotBlank() }.distinct().take(3)
        if (tags.size != 3) throw AiDiagnostics.Invalid("情感字段 emotions 仅有 ${tags.size} 种不同情感，需要 3 种")
        return "含义：$meaning；文字：${field("ocr")}；元素：$elements；主要角色：$character；情感：${tags.joinToString("、")}"
    }

    fun rank(entries: Map<Long, String>, ask: (String) -> JSONObject): List<Long> {
        if (entries.isEmpty()) return emptyList()
        val catalog = entries.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        if (catalog.length > 180000 && entries.size > 3) {
            val winners = entries.keys.chunked(180).flatMap { ids ->
                rank(ids.associateWith { entries.getValue(it) }, ask)
            }
            return rank(winners.associateWith { entries.getValue(it) }, ask)
        }
        val ids = ask(catalog).getJSONArray("ids")
        return (0 until ids.length()).map { ids.optLong(it, -1) }
            .filter { it in entries }.distinct().take(3)
    }
}
