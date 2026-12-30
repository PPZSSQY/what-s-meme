package com.ohmymeme.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiDiagnosticsTest {
    private fun completion(content: String, finish: String = "stop") =
        """{"choices":[{"finish_reason":"$finish","message":{"content":${JSONObject.quote(content)}}}]}"""

    @Test fun nullRefusalIsNotARefusal() {
        for (flag in listOf("null","false","0","[]","{}",JSONObject.quote("null"),JSONObject.quote("false"),JSONObject.quote("  "))) {
            val raw = """{"choices":[{"finish_reason":"stop","message":{"refusal":$flag,"content":"{}"}}]}"""
            assertEquals(0,AiDiagnostics.response(raw,"").length())
        }
    }
    @Test fun realRefusalIsReportedWithoutEchoingText() {
        for (flag in listOf("true",JSONObject.quote("private refusal text"))) {
            val raw = """{"choices":[{"finish_reason":"stop","message":{"refusal":$flag,"content":null}}]}"""
            val error = assertThrows(AiDiagnostics.Invalid::class.java) { AiDiagnostics.response(raw,"") }
            assertTrue(error.detail.contains("拒答标记"))
            assertFalse(error.detail.contains("private refusal text"))
        }
    }
    @Test fun nullContentAndNullRefusalIsEmpty() {
        val raw = """{"choices":[{"message":{"refusal":null,"content":null}}]}"""
        val error = assertThrows(AiDiagnostics.Invalid::class.java) { AiDiagnostics.response(raw,"") }
        assertTrue(error.detail.contains("空内容"))
    }
    @Test fun redactsSecretsAndPayload() {
        val error = """{"error":{"code":"invalid_image","message":"bad demo-secret Bearer abc123 data:image/jpeg;base64,abcdAAAA"}}"""
        val result = AiDiagnostics.server(error,"demo-secret")
        assertTrue(result.contains("invalid_image"))
        assertFalse(result.contains("demo-secret"))
        assertFalse(result.contains("abc123"))
        assertFalse(result.contains("abcdAAAA"))
    }
    @Test fun handlesFencedJsonAndDelimitedEmotions() {
        val json = """{"meaning":"赞同","ocr":"","elements":"猫","emotions":"开心、赞赏、欣慰"}"""
        val data = AiDiagnostics.response(completion("```json\n$json\n```"),"")
        assertTrue(AiText.describe(data).contains("开心、赞赏、欣慰"))
    }
    @Test fun distinguishesEmptyFilteredAndTruncated() {
        for ((finish, expected) in listOf("stop" to "空内容", "length" to "截断", "content_filter" to "过滤")) {
            val error = assertThrows(AiDiagnostics.Invalid::class.java) {
                AiDiagnostics.response(completion("",finish),"")
            }
            assertTrue(error.detail.contains(expected))
        }
    }
    @Test fun identifiesMissingFields() {
        val err = assertThrows(AiDiagnostics.Invalid::class.java) {
            AiText.describe(JSONObject("""{"meaning":"赞同"}"""))
        }
        assertTrue(err.detail.contains("elements"))
    }
    @Test fun detectsDuplicateEmotions() {
        val err = assertThrows(AiDiagnostics.Invalid::class.java) {
            AiText.describe(JSONObject("""{"meaning":"好","elements":"猫","ocr":"","emotions":["喜","喜","赞"]}"""))
        }
        assertTrue(err.detail.contains("2 种"))
    }
    @Test fun invalidModelOutputDoesNotLeakContent() {
        val err = assertThrows(AiDiagnostics.Invalid::class.java) {
            AiDiagnostics.response(completion("private response"),"")
        }
        assertFalse(err.detail.contains("private response"))
    }
}
