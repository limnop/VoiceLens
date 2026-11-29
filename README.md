# VoiceLens

VoiceLens 是 Android 9（API 28）及以上的剪贴板朗读工具。打开应用，点击「开启悬浮球」，并在系统设置中授权显示在其他应用上层。切换到其他应用复制文本后，双击悬浮球即可触发朗读。

设置页会保存悬浮球的固定位置、大小、不透明度、颜色和剪贴板有效时间。有效时间默认为 10 秒，可调范围是 1–120 秒。横向和纵向坐标按可用屏幕区域的百分比计算。

## 读取和朗读

- 悬浮球借助前台服务显示。双击时短暂取得窗口焦点，读取完成后归还焦点。某些系统界面或应用会隐藏第三方悬浮窗。
- 使用 Android 剪贴板记录的时间戳，与第二次触碰的时间比较。只有在有效时间内、包含非空文本的记录才会继续处理。
- `ReadingHandoff` 接收文本后，服务确认当前剪贴板仍是同一条记录，再清空它并调用 `SystemSpeech`。语音引擎未就绪时，文本留在剪贴板。清空针对 Android 当前剪贴板，输入法单独维护的历史由输入法管理。
- 朗读使用设备默认的 Android 文字转语音引擎和语音，长文本分段朗读。VoiceLens 不保存剪贴板文本。语音的语言支持和网络需求取决于所选引擎。

## 构建

需要 JDK 17 或 21、Android SDK Platform 36，以及配置好的 `ANDROID_HOME` 或 Android Studio SDK 路径。

```sh
./gradlew assembleDebug lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
