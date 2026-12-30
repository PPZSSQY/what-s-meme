package com.ohmymeme.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 输入联想无障碍服务：监听白名单聊天应用的输入框文本变化，
 * 在输入框上方弹出表情推荐浮窗；QQ/TIM 可拖拽直发，其余应用点击走分享面板。
 * 点击系统无障碍按钮或备用入口后才提交末尾 30 字。
 */
class TypedTextService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private val queryPool = Executors.newFixedThreadPool(2)
    private val sendPool = Executors.newSingleThreadExecutor()
    private val dragPool = Executors.newSingleThreadExecutor()

    private var overlay: SuggestionOverlay? = null
    private var pendingQuery: Runnable? = null
    private var showingPkg = ""
    private var showingTarget: TypedPrompt.Target? = null
    private var lastKeyword = ""
    @Volatile private var generation = 0

    private class DragPayload(val uri: Uri, val file: File)

    private val dragPayloads = ConcurrentHashMap<String, DragPayload>()
    private val revokeTasks = HashMap<String, Runnable>()
    private var pendingRecord: Meme? = null
    private var inputTop = -1
    private var imePackages: Set<String> = emptySet()
    private var imeCheckedAt = 0L
    private var emptyHideTask: Runnable? = null
    private var imeWatchTask: Runnable? = null

    @Volatile
    private var destroyed = false
    private var chatWindowId = -1

    private var shortcutAvailable = false
    private var shortcutRequest = false
    private var session: MatchSession? = null
    private val matching get() = session != null

    private fun cancelMatch() {
        val old = session
        session = null
        generation++
        old?.cancel()
    }
    private var draftPkg = ""
    private var draftWindow = -1
    private var draftTime = 0L
    private val shortcut = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            if (!destroyed) useShortcut()
        }
        override fun onAvailabilityChanged(controller: AccessibilityButtonController, available: Boolean) {
            shortcutAvailable = available
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            serviceInfo = info
        }
        accessibilityButtonController.apply {
            registerAccessibilityButtonCallback(shortcut, main)
            shortcutAvailable = isAccessibilityButtonAvailable
        }
        main.post { clearOverlayCache() }
    }

    override fun onInterrupt() {
        clearDraft()
        hideOverlay("interrupt")
    }

    override fun onDestroy() {
        destroyed = true
        accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut)
        pendingQuery?.let { main.removeCallbacks(it) }
        pendingQuery = null
        cancelEmptyHide()
        hideOverlayNow()
        queryPool.shutdownNow()
        sendPool.shutdownNow()
        dragPool.shutdownNow()
        super.onDestroy()
    }

    /** 服务销毁后再提交任务会抛 RejectedExecutionException，统一在这里兜住 */
    private fun submit(pool: java.util.concurrent.ExecutorService, block: () -> Unit) {
        if (destroyed) return
        try {
            pool.execute(block)
        } catch (ex: java.util.concurrent.RejectedExecutionException) {
            android.util.Log.w(TAG, "task rejected: $ex")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString() ?: return
        val type = e.eventType

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pkg != SYSTEM_UI && !isInputMethod(pkg) && (pkg != packageName || isOwnActivity(e))) {
            if (draftWindow != e.windowId || draftPkg != pkg || pkg == TypedPrompt.WECHAT) clearDraft()
            if (shortcutRequest && (pkg != showingPkg || e.windowId != chatWindowId)) hideOverlay("switch")
        }
        // 浮窗自身也是本应用的窗口，其出现/更新会回流成窗口事件，不能因此收起
        if (pkg == packageName) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && isOwnActivity(e)) {
                hideOverlay("own-activity")
            }
            return
        }
        // 输入法收起后不再需要推荐；窗口状态变化时确认输入法窗口还在不在
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            showingPkg.isNotEmpty() && !shortcutRequest && !isImeVisible()
        ) {
            hideOverlay("ime-hidden")
            return
        }
        // 输入法与系统栏的其它窗口事件与推荐无关，误判会立刻收掉刚弹出的浮窗
        if (isInputMethod(pkg) || pkg == SYSTEM_UI) return

        val target = TypedPrompt.targetOf(pkg)
        if (target == null || !enabledFor(this, pkg)) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != showingPkg &&
                chatWindowGone(e)
            ) {
                hideOverlay("foreground:$pkg")
            }
            return
        }
        when (type) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onTextChanged(e, target)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // 同一应用内跳到其它页面（如搜索）也要收起：看聊天窗口是否还在屏上
                if (chatWindowGone(e)) hideOverlay("window:$pkg")
            }
        }
    }

    /**
     * 聊天窗口是否已经离开屏幕。用它判断「切走了」而不是看事件来源包名，
     * 这样浮窗自身、输入法、系统栏的窗口事件都不会误收起推荐。
     */
    private fun chatWindowGone(e: AccessibilityEvent): Boolean {
        if (chatWindowId == -1) return true
        if (e.windowId == chatWindowId) return false
        return try {
            val list = windows ?: return true
            list.none { it.id == chatWindowId }
        } catch (ex: Exception) {
            true
        }
    }

    private fun isOwnActivity(e: AccessibilityEvent): Boolean {
        val cls = e.className?.toString() ?: return false
        return cls.startsWith("com.ohmymeme.app.")
    }

    /** 输入法包名（含当前默认输入法）缓存 5s，避免每条事件都查询 IMM */
    private fun isInputMethod(pkg: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - imeCheckedAt > IME_CACHE_MS) {
            val set = HashSet<String>()
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.enabledInputMethodList?.forEach { set.add(it.packageName) }
            } catch (ex: Exception) {
                android.util.Log.w(TAG, "read ime list failed: $ex")
            }
            val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            current?.substringBefore('/')?.takeIf { it.isNotEmpty() }?.let { set.add(it) }
            imePackages = set
            imeCheckedAt = now
        }
        return imePackages.contains(pkg)
    }

    private fun onTextChanged(e: AccessibilityEvent, target: TypedPrompt.Target) {
        if (e.isPassword || e.source?.isPassword == true || !AiLibrary.enabled(this)) { clearDraft(); hideOverlay("disabled"); return }
        if (!isChatField(e, target)) {
            clearDraft()
            hideOverlay("non-chat-field")
            return
        }
        val text = eventText(e) ?: run { clearDraft(); hideOverlay("no-text"); return }
        inputTop = sourceTop(e)
        chatWindowId = e.windowId
        val keyword = AiText.tail(text).ifBlank { "" }
        android.util.Log.d(
            TAG,
            "text pkg=${target.pkg} len=${text.length} keywordLen=${keyword.length}"
        )
        draftPkg = target.pkg
        draftWindow = e.windowId
        draftTime = SystemClock.elapsedRealtime()
        if (keyword.isEmpty()) {
            lastKeyword = ""
            inputTop = -1
            // 输入法组合过程中的瞬时清空不应闪掉浮窗，稍等一下再收
            scheduleEmptyHide()
            return
        }
        cancelEmptyHide()
        if (keyword == lastKeyword && overlay?.isShowing == true && showingPkg == target.pkg) return
        lastKeyword = keyword
        if (shortcutAvailable || shortcutRequest) {
            hideOverlay("new-draft")
            inputTop = sourceTop(e)
            return
        }
        scheduleQuery(target, keyword)
    }

    /**
     * 浮窗显示期间轮询：输入法窗口收起、或输入框已被删空时主动收起。
     * 部分输入框删到空不会发文本变更事件（QQ 就是如此），只能主动查。
     */
    private fun startImeWatch() {
        stopImeWatch()
        val task = object : Runnable {
            override fun run() {
                imeWatchTask = null
                if (overlay?.isShowing != true) return
                if (isFocusedInputEmpty()) {
                    hideOverlay("empty-input")
                    return
                }
                if (!isImeVisible()) {
                    hideOverlay("ime-hidden")
                    return
                }
                imeWatchTask = this
                main.postDelayed(this, IME_WATCH_MS)
            }
        }
        imeWatchTask = task
        main.postDelayed(task, IME_WATCH_MS)
    }

    private fun stopImeWatch() {
        imeWatchTask?.let { main.removeCallbacks(it) }
        imeWatchTask = null
    }

    /** 当前聚焦的输入框是否已为空；读不到节点时按非空处理 */
    private fun isFocusedInputEmpty(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            val text = node.text?.toString()
            if (text != null) return text.isEmpty()
            // QQ 把空输入框的 Editable 暴露成 null，只有原生 EditText 才这样处理
            node.className == "android.widget.EditText" && node.isEditable
        } catch (ex: Exception) {
            false
        }
    }

    /** 输入法面板是否还在屏上（拿不到窗口信息时按可见处理，避免误收起） */
    private fun isImeVisible(): Boolean {
        return try {
            val list = windows ?: return true
            list.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (ex: Exception) {
            true
        }
    }

    /**
     * 输入框是否位于屏幕下半部分；搜索框等上方输入框直接忽略。
     * 微信无障碍树被阻断、事件没有来源节点，只能按应用放行，否则微信完全不可用。
     */
    private fun isChatField(e: AccessibilityEvent, target: TypedPrompt.Target): Boolean {
        val node = e.source ?: return target.pkg == TypedPrompt.WECHAT
        return try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val height = screenHeightPx()
            rect.height() > 0 && rect.top > height / 3 && rect.bottom <= height + dp(2)
        } catch (ex: Exception) {
            true
        }
    }

    /** 输入框在屏幕上的上沿；微信拿不到节点时返回 -1，改按输入法窗口推算 */
    private fun sourceTop(e: AccessibilityEvent): Int {
        val node = e.source ?: return -1
        return try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val height = screenHeightPx()
            if (rect.height() > 0 && rect.top > height / 3 && rect.bottom <= height + dp(2)) rect.top else -1
        } catch (ex: Exception) {
            -1
        }
    }

    private fun eventText(e: AccessibilityEvent): String? {
        val sb = StringBuilder()
        for (part in e.text) if (part != null) sb.append(part)
        if (sb.isNotEmpty()) return sb.toString()
        val node = e.source ?: return null
        return try {
            node.text?.toString()
        } catch (ex: Exception) {
            null
        }
    }

    private fun scheduleEmptyHide() {
        cancelMatch()
        emptyHideTask?.let { main.removeCallbacks(it) }
        val task = Runnable { hideOverlay("empty-text") }
        emptyHideTask = task
        main.postDelayed(task, EMPTY_HIDE_MS)
    }

    private fun cancelEmptyHide() {
        emptyHideTask?.let { main.removeCallbacks(it) }
        emptyHideTask = null
    }

    private fun scheduleQuery(target: TypedPrompt.Target, keyword: String) {
        pendingQuery?.let { main.removeCallbacks(it) }
        cancelMatch()
        val gen = generation
        val task = Runnable {
            if (!destroyed && gen == generation) showOverlay(target, "AI", emptyList()) {
                if (gen != generation || !AiLibrary.enabled(this) || !enabledFor(this,target.pkg)) return@showOverlay
                startMatch(target, keyword, false)
            }
        }
        pendingQuery = task
        main.postDelayed(task, QUERY_DELAY_MS)
    }

    private fun clearDraft() {
        lastKeyword = ""
        draftPkg = ""
        draftWindow = -1
        draftTime = 0L
    }

    private fun useShortcut() {
        if (getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        if (matching) { toast("正在匹配表情"); return }
        if (!AiLibrary.enabled(this) || !isOverlayAllowed(this)) {
            toast("请启用 AI 并允许悬浮窗")
            return
        }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val window = runCatching {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
        }.getOrNull()
        val focusedRoot = runCatching { window?.root }.getOrNull() ?: root
        val id = window?.id ?: focusedRoot?.windowId ?: -1
        val pkg = focusedRoot?.takeIf { it.windowId == id }?.packageName?.toString()
            ?: draftPkg.takeIf { id != -1 && id == draftWindow }.orEmpty()
        val target = TypedPrompt.targetOf(pkg)
        if (target == null || !enabledFor(this,pkg)) {
            toast("请先打开已启用的聊天应用并点入输入框")
            return
        }
        val node = runCatching { focusedRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val bounds = Rect()
        node?.getBoundsInScreen(bounds)
        val readable = node != null && node.windowId == id && node.packageName?.toString() == pkg &&
            !node.isPassword && !node.isShowingHintText && node.isEditable && node.isVisibleToUser &&
            bounds.top > screenHeightPx() / 3
        val text = ShortcutDraft.select(
            if (readable) node?.text?.toString().orEmpty() else null,
            node != null && !readable, lastKeyword,
            pkg == draftPkg && id == draftWindow && id != -1, SystemClock.elapsedRealtime() - draftTime
        )
        if (text.isEmpty()) {
            toast("未读取到聊天文字，请在输入框内输入后再点快捷按钮")
            return
        }
        inputTop = if (readable) bounds.top else -1
        chatWindowId = id
        lastKeyword = text
        draftPkg = pkg
        draftWindow = id
        startMatch(target,text,true)
    }

    private fun startMatch(target: TypedPrompt.Target, keyword: String, viaShortcut: Boolean) {
        if (matching || destroyed) return
        pendingQuery?.let { main.removeCallbacks(it) }
        pendingQuery = null
        cancelEmptyHide()
        stopImeWatch()
        shortcutRequest = viaShortcut
        val current = MatchSession()
        session = current
        val request = ++generation
        showOverlay(target, "AI", emptyList(), busy = true)
        submit(queryPool) {
            var message = "没有合适的表情"
            val items = try {
                AiLibrary.match(this, keyword, current) { generation == request }
                    .map { SuggestionOverlay.Item(it, thumbOf(it)) }
            } catch (e: Exception) {
                message = AiLibrary.error(e)
                emptyList()
            }
            main.post {
                if (request != generation || destroyed) return@post
                session = null
                if (items.isEmpty()) {
                    toast(message)
                    hideOverlay("no-results")
                    if (!viaShortcut) scheduleQuery(target,keyword)
                } else showOverlay(target, "AI", items)
            }
        }
    }

    private fun thumbOf(meme: Meme): Bitmap? = try {
        // 共用 {hash}.webp 缓存，必须按默认尺寸生成，否则主网格会读到 54px 的模糊图
        Thumbnailer.getThumbBitmap(this, meme)
    } catch (ex: Exception) {
        null
    }

    private fun showOverlay(
        target: TypedPrompt.Target,
        keyword: String,
        items: List<SuggestionOverlay.Item>,
        busy: Boolean = false,
        action: (() -> Unit)? = null
    ) {
        if (!isOverlayAllowed(this) || !enabledFor(this, target.pkg)) return
        // 最多 3 列可见，匹配数不足时按实际条数收缩，超出部分横向滑动
        val slots = items.size.coerceIn(1, MAX_SLOTS)
        val title = if (slots == 1) keyword
        else getString(R.string.overlay_suggest_title, keyword)
        val hint = if (target.canDrag) getString(R.string.overlay_hint_drag)
        else getString(R.string.overlay_hint_tap)
        val view = overlay ?: SuggestionOverlay(this).also { created ->
            created.onItemTap = { meme -> showingTarget?.let { sendByShare(it, meme) } }
            created.onItemDrag = { cell, meme -> startDrag(cell, meme) }
            created.onDragEnded = { sent ->
                // QQ 接受拖放即已作为消息发出，此时才计入最近使用
                val dragged = pendingRecord
                android.util.Log.d(TAG, "drag ended result=$sent")
                hideOverlay("drag-ended")
                if (dragged != null) {
                    val key = dragKey(dragged)
                    val payload = dragPayloads[key]
                    if (payload != null) {
                        if (sent) {
                            // 落地应用在 DRAG_ENDED 之后才异步读取 URI，延迟撤销避免读到一半被收回
                            scheduleDragRevoke(key, payload.uri, DRAG_REVOKE_DELAY_MS)
                        } else {
                            cancelDragRevoke(key)
                            revokeDragUri(payload.uri)
                        }
                    }
                }
                if (sent && dragged != null) recordUse(dragged)
            }
            created.onHidden = {
                showingPkg = ""
                showingTarget = null
                pendingRecord = null
            }
            created.onClose = { hideOverlay("user-close") }
            created.onAutoHide = { hideOverlay("auto-hide") }
            overlay = created
        }
        showingPkg = target.pkg
        showingTarget = target
        val inset = imeBottomInset()
        android.util.Log.d(
            TAG,
            "show overlay pkg=${target.pkg} items=${items.size} slots=$slots " +
                "keywordLen=${keyword.length} inset=$inset"
        )
        view.show(title, hint, items, inset, target.canDrag, slots, busy, action)
        if (!shortcutRequest) startImeWatch()
        if (target.canDrag) prepareDragFiles(items) else pruneDragPayloads(emptyList())
    }

    private fun dragKey(meme: Meme): String = "${meme.id}:${meme.fileHash}"

    private fun cancelDragRevoke(key: String) {
        revokeTasks.remove(key)?.let { main.removeCallbacks(it) }
    }

    private fun revokeDragUri(uri: Uri) {
        try {
            revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            android.util.Log.d(TAG, "revoke drag read")
        } catch (ex: Exception) {
            android.util.Log.w(TAG, "revoke uri permission failed: $ex")
        }
    }

    /** 延迟撤销给落地应用的读权限；同一载荷再次拖动会取消旧任务并重新授权 */
    private fun scheduleDragRevoke(key: String, uri: Uri, delayMs: Long) {
        cancelDragRevoke(key)
        val task = Runnable {
            revokeTasks.remove(key)
            revokeDragUri(uri)
        }
        revokeTasks[key] = task
        main.postDelayed(task, delayMs)
    }

    private fun startDrag(cell: View, meme: Meme) {
        val key = dragKey(meme)
        val payload = dragPayloads[key]
        if (payload == null) {
            toast(getString(R.string.overlay_drag_preparing))
            // 复制是 IO，放后台做，别在手势线程上同步拷贝
            submit(dragPool) { prepareDragFile(meme) }
            return
        }
        cancelDragRevoke(key)
        // ColorOS 等 ROM 不会把 DRAG_FLAG_GLOBAL_URI_READ 转成落地应用的临时授权，显式补一次
        val targetPkg = showingPkg.ifEmpty { showingTarget?.pkg.orEmpty() }
        if (targetPkg.isNotEmpty()) {
            try {
                grantUriPermission(targetPkg, payload.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                android.util.Log.d(TAG, "grant drag read pkg=$targetPkg")
            } catch (ex: Exception) {
                android.util.Log.w(TAG, "grant uri permission failed: $ex")
            }
        }
        val label = meme.originalName.ifEmpty { meme.filename.substringBeforeLast('.') }
        val clip = ClipData.newUri(contentResolver, label, payload.uri)
        val started = try {
            cell.startDragAndDrop(
                clip,
                View.DragShadowBuilder(cell),
                meme,
                View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
            )
        } catch (ex: Exception) {
            android.util.Log.w(TAG, "startDragAndDrop failed: $ex")
            false
        }
        android.util.Log.d(TAG, "start drag meme=${meme.id} started=$started")
        if (!started) {
            revokeDragUri(payload.uri)
            toast(getString(R.string.overlay_drag_unsupported))
            return
        }
        pendingRecord = meme
    }

    private fun prepareDragFiles(items: List<SuggestionOverlay.Item>) {
        pruneDragPayloads(items)
        submit(dragPool) {
            for (item in items) {
                if (dragPayloads.containsKey(dragKey(item.meme))) continue
                prepareDragFile(item.meme)
            }
        }
    }

    /** 只保留当前推荐里还需要的物化文件，避免服务长时间运行时缓存越堆越多 */
    private fun pruneDragPayloads(items: List<SuggestionOverlay.Item>) {
        val keep = items.map { dragKey(it.meme) }.toSet()
        for (key in dragPayloads.keys) {
            if (key in keep) continue
            val payload = dragPayloads.remove(key) ?: continue
            cancelDragRevoke(key)
            revokeDragUri(payload.uri)
            try {
                payload.file.delete()
            } catch (ex: Exception) {
                android.util.Log.w(TAG, "prune drag payload failed: $ex")
            }
        }
    }

    private fun prepareDragFile(meme: Meme) {
        val key = dragKey(meme)
        if (dragPayloads.containsKey(key)) return
        val payload = try {
            val stor = Thumbnailer.findMemeFile(this, meme.filename) ?: return
            val ext = meme.filename.substringAfterLast('.', "img")
            val dir = File(cacheDir, OVERLAY_DIR).apply { mkdirs() }
            val out = File(dir, "${meme.id}_${System.nanoTime()}.$ext")
            stor.copyTo(out)
            DragPayload(FileProvider.getUriForFile(this, "$packageName.fileprovider", out), out)
        } catch (ex: Exception) {
            android.util.Log.w(TAG, "materialize failed: $ex")
            null
        } ?: return
        dragPayloads[key] = payload
        android.util.Log.d(TAG, "drag payload ready meme=${meme.id}")
    }

    private fun sendByShare(target: TypedPrompt.Target, meme: Meme) {
        hideOverlay("share")
        submit(sendPool) {
            if (destroyed) return@submit
            val shareFile: File
            val mime: String
            try {
                val stor = Thumbnailer.findMemeFile(this, meme.filename) ?: run {
                    main.post { toast(getString(R.string.share_file_missing)) }
                    return@submit
                }
                val processed = MemeCopyProcessor.process(this, stor)
                shareFile = processed?.file
                    ?: File(cacheDir, "overlay_share_${meme.id}_${stor.name}").also { stor.copyTo(it) }
                mime = processed?.mimeType ?: meme.mimeType.ifEmpty { "image/*" }
            } catch (ex: Exception) {
                android.util.Log.w(TAG, "prepare share failed: $ex")
                main.post { toast(getString(R.string.share_failed)) }
                return@submit
            }
            val uri = try {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", shareFile)
            } catch (ex: Exception) {
                main.post { toast(getString(R.string.share_failed)) }
                return@submit
            }
            main.post {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    setPackage(target.pkg)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    startActivity(send)
                } catch (ex: Exception) {
                    android.util.Log.w(TAG, "direct send failed: $ex")
                    val chooser = Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        getString(R.string.share_title)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        startActivity(chooser)
                    } catch (ex2: Exception) {
                        toast(getString(R.string.overlay_no_app))
                        return@post
                    }
                }
                recordUse(meme)
            }
        }
    }

    private fun recordUse(meme: Meme) {
        if (!ConfigStore.get(this).optBoolean("record_recent_use", true)) return
        submit(sendPool) {
            try {
                MemeDb.get(this).recordUse(meme.id)
            } catch (ex: Exception) {
                android.util.Log.w(TAG, "recordUse failed: $ex")
            }
        }
    }

    private fun hideOverlay(reason: String) {
        cancelMatch()
        shortcutRequest = false
        cancelEmptyHide()
        stopImeWatch()
        chatWindowId = -1
        val showing = overlay?.isShowing == true
        if (showing) android.util.Log.d(TAG, "hide overlay: $reason")
        overlay?.hide()
    }

    private fun hideOverlayNow() {
        cancelMatch()
        stopImeWatch()
        overlay?.dismissImmediately()
        clearOverlayCache()
        showingPkg = ""
        showingTarget = null
        pendingRecord = null
        inputTop = -1
        chatWindowId = -1
    }

    private fun clearOverlayCache() {
        for (task in revokeTasks.values) main.removeCallbacks(task)
        revokeTasks.clear()
        val payloads = dragPayloads.values.toList()
        dragPayloads.clear()
        for (payload in payloads) revokeDragUri(payload.uri)
        try {
            File(cacheDir, OVERLAY_DIR).listFiles()?.forEach { it.delete() }
        } catch (ex: Exception) {
            android.util.Log.w(TAG, "clear overlay cache failed: $ex")
        }
    }

    /** 屏幕全高（含系统栏），与无障碍给出的屏幕坐标保持同一坐标系 */
    private fun screenHeightPx(): Int {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                wm.currentWindowMetrics.bounds.height()
            } catch (ex: Exception) {
                resources.displayMetrics.heightPixels
            }
        }
        @Suppress("DEPRECATION")
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.heightPixels
    }

    /** 浮窗底边距：优先贴着输入框上沿，其次贴输入法上沿，都拿不到时按屏高估算 */
    private fun imeBottomInset(): Int {
        val height = screenHeightPx()
        val imeTop = imeTopPx()
        val inset = when {
            inputTop in 1 until height -> height - inputTop + dp(8)
            imeTop in 1 until height -> height - imeTop + dp(INPUT_BAR_DP)
            else -> (height * 0.44f).toInt()
        }
        return inset.coerceAtMost(height - dp(180))
    }

    private fun imeTopPx(): Int {
        return try {
            val list = windows ?: return -1
            for (w in list) {
                if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    val rect = Rect()
                    w.getBoundsInScreen(rect)
                    if (rect.height() > 0) return rect.top
                }
            }
            -1
        } catch (ex: Exception) {
            android.util.Log.w(TAG, "read ime window failed: $ex")
            -1
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(text: String) {
        main.post { android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val TAG = "OhMyMeme/TypedText"
        private const val QUERY_DELAY_MS = 180L

        private const val MAX_SLOTS = 3
        private const val IME_WATCH_MS = 350L
        private const val OVERLAY_DIR = "overlay"
        private const val INPUT_BAR_DP = 56
        private const val IME_CACHE_MS = 5000L
        private const val EMPTY_HIDE_MS = 300L
        private const val DRAG_REVOKE_DELAY_MS = 5000L
        private const val SYSTEM_UI = "com.android.systemui"

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, TypedTextService::class.java)
            val flat = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(flat)
            while (splitter.hasNext()) {
                if (ComponentName.unflattenFromString(splitter.next()) == expected) return true
            }
            return false
        }

        fun isOverlayAllowed(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun enabledFor(context: Context, pkg: String): Boolean {
            val cfg = ConfigStore.get(context)
            if (!cfg.optBoolean("overlay_enabled", false)) return false
            return when (pkg) {
                TypedPrompt.QQ -> cfg.optBoolean("overlay_app_qq", true)
                TypedPrompt.TIM -> cfg.optBoolean("overlay_app_tim", true)
                TypedPrompt.WECHAT -> cfg.optBoolean("overlay_app_wechat", true)
                TypedPrompt.TELEGRAM -> cfg.optBoolean("overlay_app_telegram", true)
                else -> false
            }
        }
    }
}
