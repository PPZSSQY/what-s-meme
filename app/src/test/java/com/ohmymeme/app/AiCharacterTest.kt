package com.ohmymeme.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.io.File
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.atomic.AtomicReference

class AiCharacterTest {
    private fun sample() = JSONObject("""{"meaning":"质疑","elements":"日历","ocr":"老实工作能有出路吗","emotions":["怀疑","愤怒","无奈"]}""")
    @Test fun roleIsOptional() {
        for (unknown in listOf(null,"","未知","unknown",JSONObject.NULL,123)) {
            assertTrue(AiText.describe(sample().put("character",unknown)).contains("主要角色：；"))
        }
        val desc = AiText.describe(sample().put("character","测试名称"))
        assertTrue(desc.contains("主要角色：测试名称；"))
        AiText.rank(mapOf(1L to desc)) {
            assertTrue(it.contains("测试名称"))
            JSONObject("""{"ids":[1]}""")
        }
    }

    @Test fun localVisionRoundTrip() {
        val directory = System.getenv("MEME_TEST_IMAGES")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val received = AtomicReference<JSONObject>()
        server.createContext("/v1/chat/completions") { exchange ->
            val request = JSONObject(exchange.requestBody.bufferedReader().use { it.readText() })
            received.set(request)
            val content = sample().put("character","测试名称").toString()
            val response = """{"choices":[{"finish_reason":"stop","message":{"refusal":null,"content":${JSONObject.quote(content)}}}]}""".toByteArray()
            exchange.sendResponseHeaders(200,response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val client = DeepSeek("local-test","http://127.0.0.1:${server.address.port}/v1/chat/completions","mock-vision")
            val fixtures = if (directory == null) listOf(ByteArray(64) { it.toByte() })
                else (0..1).map { File(directory,"sample$it.jpg").readBytes() }
            for ((i,bytes) in fixtures.withIndex()) {
                assertTrue(client.analyzeJpeg(bytes).contains("主要角色：测试名称"))
                assertFalse(received.get().has("max_tokens"))
                assertFalse(received.get().has("thinking"))
                val messages = received.get().getJSONArray("messages")
                assertTrue(messages.getJSONObject(0).getString("content").contains("character"))
                val url = messages.getJSONObject(1).getJSONArray("content").getJSONObject(1)
                    .getJSONObject("image_url").getString("url")
                assertTrue(url.startsWith("data:image/jpeg;base64,"))
                val actual = Base64.getDecoder().decode(url.substringAfter(','))
                assertArrayEquals(bytes,actual)
                if (directory != null) {
                    val image = ImageIO.read(ByteArrayInputStream(actual))
                    assertEquals(if (i==0) 1052 else 850,image.width)
                    assertEquals(if (i==0) 978 else 1134,image.height)
                    println("Sample $i roundtrip verified ${actual.size} bytes ${image.width} x ${image.height}")
                }
            }
            client.match("mock-text","测试","1 测试")
            assertEquals("mock-text",received.get().getString("model"))
            assertFalse(received.get().has("max_tokens"))
            assertFalse(received.get().has("thinking"))
        } finally { server.stop(0) }
    }
}
