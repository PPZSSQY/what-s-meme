package com.ohmymeme.app

import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.*
import org.junit.Assert.*
import org.junit.Test

class MatchSessionTest {
    @Test fun closeDisconnectsAndNewRequestDoesNotWait() {
        val pool = Executors.newCachedThreadPool()
        val started = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val session = MatchSession()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val api = DeepSeek("test","http://127.0.0.1:${server.localPort}/chat/completions","mock")
        try {
            val responder = pool.submit {
                repeat(2) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 6000
                        val stream = socket.getInputStream()
                        val reader = stream.bufferedReader(Charsets.ISO_8859_1)
                        var size = 0
                        while (true) {
                            val line = reader.readLine() ?: error("missing request")
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:",true)) size = line.substringAfter(":").trim().toInt()
                        }
                        repeat(size) { check(reader.read() >= 0) }
                        if (index == 0) {
                            started.countDown()
                            if (reader.read() == -1) disconnected.countDown()
                        } else {
                            val body = """{"choices":[{"finish_reason":"stop","message":{"content":"{}"}}]}"""
                            socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " +
                                body.length + "\r\nConnection: close\r\n\r\n" + body).toByteArray())
                        }
                    }
                }
            }
            val old = pool.submit<Boolean> {
                try { api.match("mock","test","catalog",session); false }
                catch (_: java.io.IOException) { true }
            }
            assertTrue(started.await(5,TimeUnit.SECONDS))
            session.cancel()
            session.cancel()
            val fresh = pool.submit<Boolean> { api.match("mock","new","catalog",MatchSession()).length() == 0 }
            assertTrue(disconnected.await(2,TimeUnit.SECONDS))
            assertTrue(old.get(2,TimeUnit.SECONDS))
            assertTrue(fresh.get(2,TimeUnit.SECONDS))
            responder.get(2,TimeUnit.SECONDS)
            assertThrows(CancellationException::class.java) { api.match("mock","late","batch",session) }
        } finally {
            session.cancel()
            server.close()
            pool.shutdownNow()
        }
    }
}
