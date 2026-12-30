package com.ohmymeme.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiTextTest {
    @Test fun preservesSentenceAndCodePoints() {
        val input = "你真是，" + "𠮷".repeat(27) + "！？ "
        assertEquals("𠮷".repeat(27) + "！？ ", AiText.tail(input))
        assertEquals("真是，服了。", AiText.tail("真是，服了。"))
    }

    @Test fun fieldsAreBounded() {
        val raw = JSONObject("""{"meaning":"好","ocr":"好","elements":"好","emotions":["惊","喜","疑","怒"]}""")
        listOf("meaning","ocr","elements").forEach { raw.put(it,"测".repeat(51)) }
        val result = AiText.describe(raw)
        assertEquals(150,result.count { it == '测' })
        assertTrue(result.endsWith("惊、喜、疑"))
    }

    @Test fun rejectsUnknownAndDuplicateIds() {
        val result = AiText.rank((1L..4L).associateWith { "abc" }) {
            JSONObject("""{"ids":[6,3,3,1,4,2]}""")
        }
        assertEquals(listOf(3L,1L,4L), result)
    }

    @Test fun includesLastBatchAndReranks() {
        var calls = 0
        val result = AiText.rank((1L..1000L).associateWith { "字".repeat(800) }) {
            calls++
            val last = it.lines().last().substringBefore("\t")
            JSONObject("""{"ids":[$last]}""")
        }
        assertEquals(listOf(1000L),result)
        assertTrue(calls > 2)
    }
}

