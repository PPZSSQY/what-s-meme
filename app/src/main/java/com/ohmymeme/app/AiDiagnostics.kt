package com.ohmymeme.app

import org.json.JSONObject

internal object AiDiagnostics {
    fun clean(message: String, key: String): String {
        val safe = if (key.isEmpty()) message else message.replace(key,"[密钥]")
        return safe.replace(Regex("""(?i)data:image/[^,]+,[a-z0-9+/=\\\s]+"""),"[图片]")
            .replace(Regex("""(?i)https?://\S+"""),"[地址]")
            .replace(Regex("""(?i)(bearer\s+|sk-)[\w./+=-]+"""),"[密钥]")
            .replace(Regex("""[A-Za-z0-9+/=]{60,}"""),"[长数据]")
            .replace(Regex("""\s+""")," ").trim().take(280)
    }

    fun server(body: String, key: String): String {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return if (body.isBlank()) "错误响应为空" else "非 JSON 错误响应"
        val error = root.optJSONObject("error") ?: root
        val parts = listOf("type","code","param","message","detail","error")
            .mapNotNull { error.opt(it) as? String }.filter { it.isNotBlank() }.distinct()
        return clean(parts.joinToString(" · ").ifBlank { "服务端未提供错误说明" },key)
    }

    class Invalid(val detail: String) : Exception(detail)

    fun response(body: String, key: String): JSONObject {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: throw Invalid("接口返回的外层数据不是 JSON，请检查接口路径")
        if (!root.isNull("error")) throw Invalid(server(body,key))
        val choice = root.optJSONArray("choices")?.optJSONObject(0)
            ?: throw Invalid("响应缺少 choices[0]")
        val finish = clean(choice.optString("finish_reason","未知"),key)
        if (finish == "length") throw Invalid("输出达到长度上限，回答被截断")
        if (finish == "content_filter") throw Invalid("服务端内容过滤")
        val message = choice.optJSONObject("message") ?: throw Invalid("响应缺少 message")
        // Android 的 optString 可能把 JSONObject.NULL 转成字符串 "null"。
        val refusal = message.opt("refusal")
        val reason = (refusal as? String)?.trim().orEmpty()
        if (refusal == true || (reason.isNotEmpty() && !reason.equals("null",true) && !reason.equals("false",true))) {
            throw Invalid("接口明确返回拒答标记（refusal），结束原因 $finish")
        }
        val content = (message.opt("content") as? String)?.trim().orEmpty()
        if (content.isEmpty()) throw Invalid("模型返回空内容，结束原因 $finish")
        val json = if (content.startsWith("~~~") || content.startsWith(FENCE))
            content.substringAfter('\n').substringBeforeLast(FENCE).substringBeforeLast("~~~").trim()
        else content
        return runCatching { JSONObject(json) }.getOrNull()
            ?: throw Invalid("模型输出不是有效 JSON，共 " + content.length + " 字符，结束原因 " + finish)
    }
    private val FENCE = "```"

    fun cause(e: Exception): String = when (e) {
        is Invalid -> e.detail
        is java.net.SocketTimeoutException -> "连接或读取超时"
        is java.net.UnknownHostException -> "域名解析失败"
        is java.net.ConnectException -> "无法连接服务器"
        is javax.net.ssl.SSLException -> "TLS 连接或证书验证失败"
        is java.io.FileNotFoundException -> "原图不存在或无权读取"
        is SecurityException -> "缺少读取权限"
        else -> e.javaClass.simpleName
    }
}
