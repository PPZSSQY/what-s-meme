package com.ohmymeme.app

import android.app.Activity
import android.text.InputType
import android.widget.*
import androidx.appcompat.app.AlertDialog

internal object AiDialogs {
    fun settings(a: Activity) {
        val prefs = AiLibrary.prefs(a)
        val panel = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad/2, pad, 0)
        }
        val enabled = CheckBox(a).apply {
            text = "启用 AI 分析和匹配"
            isChecked = AiLibrary.enabled(a)
        }
        val original = prefs.getString("base", AiEndpoint.DEFAULT)!!
        val address = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(original)
            hint = "https://api.deepseek.com"
        }
        val secret = EditText(a).apply {
            hint = "API Key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            setText(AiLibrary.key(a))
        }
        address.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s.toString() != original) secret.text.clear()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        fun modelField(name: String) = AutoCompleteTextView(a).apply {
            setText(prefs.getString(name,AiLibrary.models.first()))
            setAdapter(ArrayAdapter(a,android.R.layout.simple_dropdown_item_1line,
                if (name == "vision") arrayOf("deepseek-flash") else AiLibrary.models))
            setOnClickListener { showDropDown() }
            setSingleLine()
        }
        val vision = modelField("vision")
        val model = modelField("model")
        val status = TextView(a)
        panel.addView(enabled)
        panel.addView(TextView(a).apply { text = "接口地址（兼容 OpenAI Chat Completions）" })
        panel.addView(address)
        panel.addView(TextView(a).apply { text = "可填含 /v1 的基础地址或完整接口。更换地址后请重新输入密钥。" })
        panel.addView(secret)
        panel.addView(TextView(a).apply { text = "图片分析模型（需支持视觉）" })
        panel.addView(vision)
        panel.addView(TextView(a).apply { text = "文字匹配模型" })
        panel.addView(model)
        panel.addView(TextView(a).apply {
            text = "启用并保存后，所有已导入和新导入的本地图片会逐张发给上方接口分析（动图取首帧）。点击无障碍快捷按钮或聊天浮窗才会发送输入末尾最多 30 字和图库描述。API 按用量计费。再次保存可补分析未完成的图片。"
        })
        panel.addView(status)
        val dialog = AlertDialog.Builder(a).setTitle("AI 表情推荐")
            .setView(ScrollView(a).apply { addView(panel) })
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        val tick = object : Runnable {
            override fun run() {
                status.text = AiLibrary.status
                status.postDelayed(this,1000)
            }
        }
        tick.run()
        dialog.setOnDismissListener { status.removeCallbacks(tick) }
        dialog.getButton(-1).setOnClickListener {
            val base = address.text.toString().trim().trimEnd('/')
            if (runCatching { AiEndpoint.resolve(base) }.isFailure) {
                address.error = "请输入 HTTPS 地址，不能包含账号、查询参数或片段"
                return@setOnClickListener
            }
            if (vision.text.isBlank() || model.text.isBlank()) {
                (if (vision.text.isBlank()) vision else model).error = "请输入模型 ID"
                return@setOnClickListener
            }
            val raw = secret.text.toString().trim()
            if (enabled.isChecked && raw.isBlank()) {
                secret.error = "请输入 API Key"
                return@setOnClickListener
            }
            val encrypted = CryptoUtil.encrypt(raw)
            if (raw.isNotEmpty() && raw == encrypted) {
                secret.error = "设备密钥不可用，无法安全保存"
                return@setOnClickListener
            }
            prefs.edit().putBoolean("enabled",enabled.isChecked).putString("key",encrypted)
                .putString("base",base).putString("vision",vision.text.toString().trim())
                .putString("model",model.text.toString().trim()).apply()
            AiLibrary.scan(a, retry = true)
            dialog.dismiss()
        }
    }

    fun edit(a: Activity, meme: Meme) {
        val field = EditText(a).apply {
            hint = AiLibrary.progress.result(meme.fileHash)?.takeIf { it.isNotBlank() } ?: "含义、文字、元素、主要角色、情感"
            minLines = 4
            filters = arrayOf(android.text.InputFilter.LengthFilter(800))
            setText(AiLibrary.read(a,meme.fileHash))
        }
        val dialog = AlertDialog.Builder(a).setTitle("编辑 AI 描述").setView(field)
            .setNeutralButton("重新分析",null)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(-3).apply {
            isEnabled = AiLibrary.enabled(a)
            setOnClickListener {
                AlertDialog.Builder(a).setTitle("重新分析这张图片？")
                    .setMessage("将图片发到已配置的接口，可能产生费用。结果先填入编辑框，点保存才覆盖原描述。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("分析") { _,_ ->
                        isEnabled = false
                        text = "分析中"
                        field.isEnabled = false
                        dialog.getButton(-1).isEnabled = false
                        AiLibrary.preview(a,meme) { result ->
                            if (dialog.isShowing && !a.isDestroyed && !a.isFinishing) {
                                field.isEnabled = true
                                dialog.getButton(-1).isEnabled = true
                                isEnabled = true
                                text = "重新分析"
                                result.onSuccess { field.setText(it) }.onFailure {
                                    AlertDialog.Builder(a).setTitle("分析失败")
                                        .setMessage((it as? Exception)?.let(AiLibrary::error) ?: "处理失败")
                                        .setPositiveButton("关闭", null).show()
                                }
                            }
                        }
                    }.show()
            }
        }
        dialog.getButton(-1).setOnClickListener {
            val body = field.text.toString().trim()
            if (body.isBlank()) field.error = "描述不能为空"
            else {
                AiLibrary.edit(a,meme,body)
                dialog.dismiss()
            }
        }
    }
}
