package com.ohmymeme.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object AiLibrary {
    val models = arrayOf("deepseek-flash", "deepseek-v4-pro")
    private val pool = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean()
    val progress = AiProgress()
    val status get() = progress.summary.label
    private val retryPending = AtomicBoolean()
    private fun client(c: Context, secret: String): DeepSeek {
        val prefs = prefs(c)
        val endpoint = AiEndpoint.resolve(prefs.getString("base",AiEndpoint.DEFAULT)!!)
        val vision = prefs.getString("vision",models.first())!!
        check(key(c) == secret)
        return DeepSeek(secret,endpoint,vision)
    }
    private var database: SQLiteDatabase? = null
    @Synchronized private fun db(c: Context): SQLiteDatabase =
        database ?: c.openOrCreateDatabase("ai_descriptions.db",0,null).also {
            it.execSQL("CREATE TABLE IF NOT EXISTS descriptions(hash TEXT PRIMARY KEY, body TEXT NOT NULL)")
            it.execSQL("CREATE TABLE IF NOT EXISTS failures(hash TEXT PRIMARY KEY, reason TEXT NOT NULL)")
            database = it
        }

    fun prefs(c: Context) = c.getSharedPreferences("deepseek", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("enabled",false)
    fun key(c: Context): String {
        val encrypted = prefs(c).getString("key","").orEmpty()
        return CryptoUtil.decrypt(encrypted).takeUnless { it == encrypted }.orEmpty()
    }
    fun read(c: Context, hash: String) = db(c).rawQuery(
        "SELECT body FROM descriptions WHERE hash=?", arrayOf(hash)
    ).use { if (it.moveToFirst()) it.getString(0) else "" }

    fun forget(c: Context, hashes: List<String>?) {
        if (hashes != null && hashes.isEmpty()) return
        val store = db(c)
        store.beginTransaction()
        try {
            for (table in listOf("descriptions","failures")) {
                if (hashes == null) store.delete(table,null,null)
                else for (hash in hashes) store.delete(table,"hash=?",arrayOf(hash))
            }
            store.setTransactionSuccessful()
        } finally { store.endTransaction() }
        if (hashes == null) progress.reset(emptySet(),emptySet(),emptyMap())
        else hashes.forEach(progress::forget)
    }

    fun edit(c: Context, meme: Meme, value: String) = MemeDb.get(c).ifCurrent(meme) {
        val hash = meme.fileHash
        db(c).execSQL("INSERT OR REPLACE INTO descriptions VALUES(?,?)",arrayOf(hash,value))
        db(c).delete("failures","hash=?",arrayOf(hash))
        if (enabled(c)) progress.finish(hash)
    }
    fun error(e: Exception) = when(e) {
        is DeepSeek.Failure -> e.reason
        is AiDiagnostics.Invalid -> e.detail
        is java.io.IOException -> "网络异常，请检查连接后重试"
        else -> "分析或解析失败，请重试"
    }

    fun preview(context: Context, meme: Meme, done: (Result<String>) -> Unit) {
        val c = context.applicationContext
        val token = prefs(c).getString("key",null)
        pool.execute {
            val result = runCatching {
                val secret = key(c)
                if (!enabled(c) || secret.isBlank() || prefs(c).getString("key",null) != token)
                    throw DeepSeek.Failure("请先检查 AI 设置")
                client(c,secret).analyze(c,meme)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(result) }
        }
    }

    fun failureReport(c: Context): String {
        val current = MemeDb.get(c).getAll(limit = -1).associateBy { it.fileHash }
        val failed = mutableMapOf<String,String>()
        db(c).rawQuery("SELECT hash,reason FROM failures",null).use {
            while (it.moveToNext()) {
                val hash = it.getString(0)
                if (hash in current) failed[hash] = it.getString(1)
            }
        }
        return buildString {
            appendLine("--- AI 图片分析失败记录（当前图库） ---")
            for ((ext, rows) in current.values.groupBy { it.filename.substringAfterLast('.',"?").lowercase() }) {
                appendLine("$ext  失败 ${rows.count { it.fileHash in failed }} / 图库 ${rows.size}")
            }
            failed.forEach { (hash,reason) -> appendLine("${hash.take(12)}  $reason") }
        }
    }

    fun scan(context: Context, retry: Boolean = false) {
        if (retry) retryPending.set(true)
        val c = context.applicationContext
        if (!enabled(c) || !queued.compareAndSet(false,true)) return
        pool.execute {
            queued.set(false)
            val retryNow = retryPending.getAndSet(false)
            try {
                val revision = prefs(c).getString("key",null)
                val secret = key(c)
                if (!enabled(c)) return@execute
                val client = client(c,secret)
                val library = MemeDb.get(c)
                val all = library.getAll(limit = -1).associateBy { it.fileHash }
                val known = hashSetOf<String>()
                db(c).rawQuery("SELECT hash FROM descriptions", null).use {
                    while (it.moveToNext()) known.add(it.getString(0))
                }
                val errors = mutableMapOf<String,String>()
                db(c).rawQuery("SELECT hash,reason FROM failures",null).use {
                    while (it.moveToNext()) errors[it.getString(0)] = it.getString(1)
                }
                synchronized(library) {
                    val live = library.getAll(limit = -1).filter { all[it.fileHash]?.id == it.id }
                    progress.reset(live.map { it.fileHash }.toSet(),known,if (retryNow) emptyMap() else errors)
                }
                if (secret.isBlank()) throw DeepSeek.Failure("请重新填写 API Key")
                var consecutive = 0
                for (m in all.values) {
                    val hash = m.fileHash
                    if (hash in known || (!retryNow && hash in errors)) continue
                    if (!enabled(c) || prefs(c).getString("key",null) != revision) { progress.pause("已暂停"); break }
                    if (read(c,hash).isNotBlank() || !library.ifCurrent(m) { progress.start(hash) }) continue
                    try {
                        val body = client.analyze(c,m)
                        if (!enabled(c) || prefs(c).getString("key",null) != revision) { progress.pause("已暂停"); break }
                        if (!library.ifCurrent(m) {
                            db(c).execSQL("INSERT OR IGNORE INTO descriptions VALUES(?,?)", arrayOf(hash,body))
                            db(c).delete("failures","hash=?",arrayOf(hash))
                            progress.finish(hash)
                        }) continue
                        consecutive = 0
                    } catch (e: Exception) {
                        if (read(c,hash).isNotBlank()) continue
                        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT)
                            .format(java.util.Date())
                        val format = m.filename.substringAfterLast('.',"?").take(8)
                        val reason = error(e) + "\n原图 #${hash.take(12)} .$format ${m.width}×${m.height} ${m.fileSize} B\n$time"
                        if (!library.ifCurrent(m) {
                            if (read(c,hash).isBlank()) {
                                android.util.Log.w("AIAnalysis",reason)
                                db(c).execSQL("INSERT OR REPLACE INTO failures VALUES(?,?)",arrayOf(hash,reason))
                                progress.finish(hash,reason)
                            }
                        }) continue
                        if ((e is DeepSeek.Failure && e.pause) || ++consecutive >= 3) {
                            if (retryNow) {
                                for ((failedHash, detail) in errors) {
                                    if (failedHash in all && progress.result(failedHash) == null)
                                        progress.finish(failedHash,detail)
                                }
                            }
                            progress.pause("已暂停 · " + reason.lineSequence().first().take(45))
                            break
                        }
                    }
                }
            } catch (e: Exception) { progress.pause(error(e)) }
        }
    }

    fun match(c: Context, text: String, session: MatchSession, active: () -> Boolean): List<Meme> {
        val secret = key(c)
        if (secret.isBlank()) throw DeepSeek.Failure("请设置 API Key")
        val model = prefs(c).getString("model",models.first())!!
        val client = client(c,secret)
        val library = MemeDb.get(c).getAll(limit = -1).associateBy { it.id }
        val descriptions = mutableMapOf<String,String>()
        db(c).rawQuery("SELECT hash,body FROM descriptions",null).use {
            while (it.moveToNext()) descriptions[it.getString(0)] = it.getString(1)
        }
        val entries = library.mapNotNull { (id,m) -> descriptions[m.fileHash]?.let { id to it } }.toMap()
        if (entries.isEmpty()) throw DeepSeek.Failure("还没有描述，请检查设置中的分析进度")
        return AiText.rank(entries) {
            check(active() && enabled(c) && key(c) == secret)
            client.match(model, AiText.tail(text), it, session)
        }.mapNotNull { library[it] }.filter { MemeDb.get(c).getById(it.id)?.fileHash == it.fileHash }
    }
}
