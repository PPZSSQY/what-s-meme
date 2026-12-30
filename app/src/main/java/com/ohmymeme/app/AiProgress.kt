package com.ohmymeme.app

internal class AiProgress {
    data class Summary(val total: Int, val success: Int, val failed: Int, val active: String?, val note: String) {
        val finished get() = success + failed
        val label get() = "AI  $finished/$total   成功 $success   失败 $failed   " +
            note.ifEmpty { if (active != null) "分析中" else if (finished == total) (if (failed > 0) "有失败" else "已完成") else "等待中" }
    }
    private val members = hashSetOf<String>()
    @Synchronized fun forget(hash: String) {
        if (!members.remove(hash)) return
        val old = states.remove(hash)
        val s = summary
        summary = s.copy(total = members.size, success = s.success - (if (old == "") 1 else 0),
            failed = s.failed - (if (!old.isNullOrEmpty()) 1 else 0),
            active = s.active?.takeUnless { it == hash }, note = if (members.isEmpty()) "" else s.note)
    }
    private val states = mutableMapOf<String,String>()
    @Volatile var summary = Summary(0,0,0,null,"")
        private set

    @Synchronized fun reset(hashes: Set<String>, known: Set<String>, errors: Map<String,String>) {
        members.clear()
        members.addAll(hashes)
        states.clear()
        for (hash in hashes) states[hash] = if (hash in known) "" else errors[hash] ?: continue
        summary = Summary(hashes.size, states.values.count { it.isEmpty() }, states.values.count { it.isNotEmpty() }, null, "")
    }
    @Synchronized fun result(hash: String) = states[hash]
    @Synchronized fun start(hash: String) { summary = summary.copy(active = hash, note = "") }
    @Synchronized fun finish(hash: String, reason: String = "") {
        if (hash !in members) return
        val old = states.put(hash,reason)
        val s = summary
        summary = s.copy(success = s.success + (if (reason.isEmpty()) 1 else 0) - (if (old == "") 1 else 0),
            failed = s.failed + (if (reason.isEmpty()) 0 else 1) - (if (!old.isNullOrEmpty()) 1 else 0),
            active = s.active?.takeUnless { it == hash })
    }
    @Synchronized fun pause(note: String) { summary = summary.copy(active = null,note = note) }
}
