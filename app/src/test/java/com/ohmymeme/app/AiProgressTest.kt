package com.ohmymeme.app

import org.junit.Assert.*
import org.junit.Test

class AiProgressTest {
    @Test fun deleteAndReimport() {
        val p = AiProgress()
        p.reset(setOf("ok","bad","busy","keep"),setOf("ok","keep"),mapOf("bad" to "失败"))
        p.start("busy")
        listOf("busy","bad","ok").forEach(p::forget)
        p.finish("busy","迟到的错误")
        assertEquals(AiProgress.Summary(1,1,0,null,""),p.summary)
        p.reset(setOf("ok","bad","busy","keep"),setOf("keep"),emptyMap())
        listOf("ok","bad","busy").forEach { assertNull(p.result(it)) }
        assertEquals(1,p.summary.finished)
    }
    @Test fun acceptsBaseAndExactEndpoint() {
        val expected = "https://example.org/gateway/v1/chat/completions"
        assertEquals(expected, AiEndpoint.resolve("https://example.org/gateway/v1/"))
        assertEquals(expected, AiEndpoint.resolve(expected))
        assertEquals(AiEndpoint.DEFAULT + "/chat/completions",AiEndpoint.resolve(AiEndpoint.DEFAULT))
    }
    @Test fun rejectsInvalidUrls() {
        listOf("http://example.org","https://user@example.org","https://example.org?key=x","abc")
            .forEach { assertTrue(runCatching { AiEndpoint.resolve(it) }.isFailure) }
    }
    @Test fun tracksResultsAndRetry() {
        val p = AiProgress()
        p.reset(setOf("a","b","c"), setOf("a","removed"),mapOf("b" to "网络异常"))
        assertEquals(2,p.summary.finished)
        assertEquals("网络异常",p.result("b"))
        p.start("c")
        assertEquals("c",p.summary.active)
        p.finish("c","无法解码")
        assertEquals(2,p.summary.failed)
        p.start("b")
        p.finish("b")
        p.finish("b")
        assertEquals(2,p.summary.success)
        assertEquals(1,p.summary.failed)
        assertEquals(3,p.summary.finished)
        assertNull(p.summary.active)
    }
}
