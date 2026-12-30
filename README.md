# What's Meme? · 聊天时，用一句话找回你的表情包

**[下载 Android APK / Download APK · 0.7.2-ai.7](https://raw.githubusercontent.com/PPZSSQY/what-s-meme/main/apk/OhMyMeme-AI-0.7.2-ai.7.apk)**　·　Android 9+　·　[English](#english)

群友说「这次一定早睡」，你在输入框打出「你最好是」，点一下 **找表情**，就能从自己的图库里挑出最多三张合适的图。你决定发哪张，应用不会自动发送。

这是基于 [OhMyMeme Android](https://github.com/OhMyMeme/OhMyMeme-Android) 的个人改版。手机上显示的应用名为 **OhMyMeme AI**，可与原版并存。界面目前为中文。

## 安装与使用

1. 用安卓手机浏览器点击顶部下载链接，打开 APK 安装。若浏览器拦截下载，可打开 [APK 文件页](apk/OhMyMeme-AI-0.7.2-ai.7.apk) 点击 **Download raw file**。这是调试签名的测试版，可覆盖同签名的旧 AI 版。
2. 从相册或文件导入表情包。打开 **设置 → 悬浮联想 → AI 接口设置与分析进度**，填写 HTTPS 接口地址、API Key、视觉模型和文字匹配模型，启用并保存。接口需兼容 OpenAI Chat Completions，支持 Bearer 认证、图片输入和 JSON 输出。
3. 在主界面查看分析进度。点击失败标签查看原因，点击 **重试** 补分析。图片菜单中的 **编辑 AI 描述** 可修改台词、含义、元素、主要角色和情感。删除图片会清除对应的本地 AI 记录，重新导入会重新分析。
4. 开启 **悬浮联想**，授予悬浮窗和无障碍权限，选择聊天应用。打字后点击 **找表情**。QQ、TIM 可拖拽发送，微信、Telegram 通过分享面板发送。

**数据与费用**　启用后，已导入及新增的本地图片会逐张转为 JPEG 上传到你选择的接口，动图取首帧。只有点击「找表情」时才发送输入框末尾最多 30 个字符和图库描述，匹配阶段只传文字。服务商可能按用量收费。请使用可信接口，不要提交密钥或私人图片。

## English

**[Download for Android 9+ · APK](https://raw.githubusercontent.com/PPZSSQY/what-s-meme/main/apk/OhMyMeme-AI-0.7.2-ai.7.apk)**

Type a reply, tap **找表情** (Find memes), and pick from up to three suggestions from your own collection. You choose what to send. This fork of [OhMyMeme Android](https://github.com/OhMyMeme/OhMyMeme-Android) installs as **OhMyMeme AI** alongside the original app. The interface is currently in Chinese.

1. Open the APK in your Android browser and install it. This is a debug-signed test build. It can update older AI builds signed with the same key.
2. Import your images. Go to **设置 → 悬浮联想 → AI 接口设置与分析进度**. Enter an HTTPS base URL or full Chat Completions endpoint, your API key, a vision model and a text model. Enable AI and save. The endpoint must support OpenAI-compatible Chat Completions, Bearer authentication, image input and JSON output.
3. Track progress on the home screen. Tap a failed image’s status to see the error or **重试** to retry. Use **编辑 AI 描述** to edit captions, meaning, visual elements, character names and emotions. Deleting an image clears its local AI records. Importing it again starts a fresh analysis.
4. Enable **悬浮联想** (floating suggestions), grant overlay and accessibility permissions, and select your chat apps. Drag a suggestion into QQ or TIM, or tap to share via WeChat or Telegram.

**Privacy and cost**　Enabling AI sends existing and newly imported images as JPEGs to your configured provider, using the first frame of animations. Only tapping Find memes sends the last 30 characters of your draft and the collection descriptions for text-only matching. Use a trusted provider. API charges may apply.

## 构建与许可 / Build and license

- Android SDK 37 · JDK 17+ · Gradle Wrapper. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` or use `gradlew.bat` on Windows. Local builds use your own debug key.
- APK SHA-256　`a463e173519db6b49da94bcb7f083068117ed1ec3987296a2ef857b63525ca8f`
- [GPL-3.0](LICENSE) · Based on [OhMyMeme Android at 3ced7fa](https://github.com/OhMyMeme/OhMyMeme-Android/tree/3ced7fa77228ac3d428fd9082469c79b2b821111). Modified by PPZSSQY, 2026-12-30. This fork adds AI image descriptions, editable records, analysis diagnostics and on-demand chat matching.
