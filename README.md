# VoiceLens

VoiceLens 是一款 Android 朗读工具，支持 Android 9（API 28）及以上。复制一段文字后，可以双击悬浮球，用阿里云百炼的 Qwen 语音实时朗读。连接 Shizuku 后，还可以为各应用单独设置悬浮球手势，并在 ChatGPT 中朗读新回复。

## 安装和设置

1. 从 [GitHub Releases](https://github.com/limnop/VoiceLens/releases/latest) 下载并安装签名 APK，也可以[从源码构建](#从源码构建)。
2. 打开 VoiceLens，在「设置 API Key」中填写阿里云百炼密钥。API Host 默认为 `dashscope.aliyuncs.com`。使用新加坡地域或专属工作空间时，填写对应的 API Host 域名。
3. 点击「开启悬浮球」，按 Android 提示授权在其他应用上层显示。
4. 复制文本后，在默认的 10 秒有效时间内双击悬浮球开始朗读，单击停止。

在「音色与语音参数」中可调整音色、语速、音高和音量。默认使用 Cherry，语速和音高均为 100%，音量为 50%。语速和音高可在 50%–200% 之间调节。

若已安装调试版，正式签名 APK 需要在卸载调试版后安装。卸载会清除本机配置。

## 应用操作集

打开「应用操作集」，按应用独立设置悬浮球的单击、双击和三击。每种手势可以绑定朗读剪贴板、停止朗读或监听，或设为无操作。三个手势都设为无操作，即关闭该应用的触发。「恢复默认」会恢复双击朗读剪贴板、单击停止。旧版本的手势与朗读动作会沿用。

第一次配置规则时，请先安装并启动 Shizuku，再点击「授权 Shizuku」。VoiceLens 通过 Shizuku 查询当前焦点窗口的包名。配置自定义规则后，如果 Shizuku 断开、授权被撤销或无法确认焦点窗口，悬浮球会暂停触发。把所有应用恢复为默认规则后，即可继续使用基础剪贴板朗读。部分系统界面和应用会隐藏第三方悬浮窗。 [Shizuku 启动指南](https://shizuku.rikka.app/zh-hans/guide/setup/)

### 对话模式

在「应用操作集」里选中 ChatGPT，可以自定义手势，也可以点「套用 ChatGPT 方案」再保存。

| 手势 | 操作 |
| --- | --- |
| 单击 | 朗读当前界面最近一条已完成的回复。 |
| 双击 | 等待下一条回复，生成时分段朗读，读完退出。等待时显示中心亮点和扩散光圈。 |
| 三击 | 持续监听，读完后继续等待。新回复开始生成时中断上一条并清空待播内容。等待时显示两段旋转弧线。 |

再次使用当前操作的手势即可停止，也可以绑定「停止朗读或监听」。

切换应用或打开控制中心时，已排队的语音继续播放。持续监听暂时暂停，悬浮球在语音播完后显示暂停符号，回到 ChatGPT 时自动恢复。如果同一回复在离开期间仍在生成，回到 ChatGPT 后会接着读可识别的剩余内容。

对话模式使用 Shizuku 读取前台 ChatGPT 的回复区域，按顺序将稳定片段送给 Qwen。当前适配 ChatGPT Android 1.2026.321 的界面结构，应用更新后可能需要重新适配。使用下一条或持续监听时，请让回复生成过程和正文保持可见。如果其他应用占用了 Android 的界面自动化连接，例如正在使用 Shizuku 模式的 GKD，请暂停其界面监听后重试。

## 耳机保护

- **耳机断链熔断**。朗读准备、播放或监听期间，正在使用的耳机断开时，VoiceLens 会立即清空待播语音并结束本次任务。悬浮球会震动并显示耳机离线动画，重连后可手动触发新任务。
- **防社死模式**。可在「耳机保护」开启。应用会在播放语音前检查耳机输出。没有识别到耳机时，触发朗读或监听会收到震动和动画提示。Android 12 及以上识别传统蓝牙耳机需要「附近设备」权限，设备须向系统报告耳机或头戴式耳麦类别。

## 后台与 Shizuku

- **隐藏后台卡片**。在设置页打开开关后，VoiceLens 的任务卡片会从最近任务列表中隐藏。可以从桌面图标重新打开和管理悬浮球。
- **增强悬浮球保活**。连接 Shizuku 后打开开关，VoiceLens 会通过固定 shell 命令将自身加入 Android 电池休眠白名单，并允许系统在后台服务被回收后尝试重建已开启的悬浮球。关闭时移除 VoiceLens 自己添加的豁免。手机重启后，请确认 Shizuku 已重新启动。系统强行停止和厂商后台清理仍可能结束应用。

## 悬浮球与剪贴板

- **移动悬浮球**。长按至轻震后拖动，松手保存位置。也可在设置页调整位置、大小、颜色和不透明度。
- **停止朗读**。预读时显示转圈，播放时显示跳动声波。再次使用触发当前操作的手势即可中断，也可使用为当前应用绑定的停止手势。
- **设置有效时间**。只有时间戳处于有效时间内的非空文本才会触发朗读。默认有效时间为 10 秒，可设置为 1–120 秒。读取后的内容保留在剪贴板。
- **识别异常**。触发后如果未读到有效文本，例如剪贴板为空、文本过期、内容为空白或非文本，会短震一次并显示透明度涟漪。中间接口异常显示橙色涟漪，朗读接口异常显示红色涟漪，两者也会短震一次。涟漪约持续一秒。

## 语音合成和隐私

预留的中间接口目前原样传递文本，Markdown 不经过额外模型处理。朗读端使用 `qwen3-tts-flash-realtime` 的 WebSocket commit 模式，接收 24 kHz PCM 音频分片并流式播放。长文本优先沿段落、句子和标点切分，文字较紧凑、数字较多或语速较慢时使用更短的片段。每段单独合成，音频按原文顺序送入同一个播放流。播放器在起播前预缓冲，在结尾等待音频输出排空。请求失败即结束本次朗读。 [百炼实时语音合成文档](https://help.aliyun.com/zh/model-studio/interactive-process-of-qwen-tts-realtime-synthesis)

- 百炼 API Key 通过 Android Keystore 加密后保存在本机，可在「管理 API Key」中移除。
- 通过触发规则和时效检查的剪贴板文本，以及对话会话中识别出的新回复片段，会发往所配置的阿里云百炼服务。VoiceLens 不在本机保存朗读文本。
- 前台应用识别使用当前焦点窗口的应用包名，应用规则保存在本机。对话监听只读取用户已开启会话的前台应用界面，切换到其他应用时暂停读取。

## 查看阿里云余额

设置页的「阿里云现金余额」通过费用与成本 API 查询账号的 `AvailableCashAmount`，显示原币种和查询时间。请创建专用于查询余额的 RAM 用户，授权后把该用户的 AccessKey ID 和 AccessKey Secret 填入「配置余额查询」，并选择账号所属站点。原有百炼模型 Key 继续用于合成。余额查询凭证在本机加密存储，可随时移除。 [余额接口](https://help.aliyun.com/zh/user-center/developer-reference/api-bssopenapi-2017-12-14-queryaccountbalance)

余额接口文档列出的 RAM 授权操作是 `bss:DescribeAcccount`。 [RAM 授权文档](https://help.aliyun.com/zh/user-center/developer-reference/api-calling-authorization)

```json
{
  "Version": "1",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["bss:DescribeAcccount"],
      "Resource": "*"
    }
  ]
}
```

可手动刷新。设置页保持打开时，应用约每 14 分钟重新查询；超过 15 分钟的结果会隐藏。查询时间是应用收到数据的时间，云端扣费入账以阿里云的处理进度为准。

## 从源码构建

需要 Git、JDK 17 或 21，以及 Android SDK Platform 36。安装到连接的设备时还需要 Android SDK Platform-Tools 和已启用调试的设备。通过 `ANDROID_HOME` 或 `local.properties` 中的 `sdk.dir` 指定 SDK 目录。

```sh
git clone https://github.com/limnop/VoiceLens.git
cd VoiceLens
./gradlew assembleDebug lintDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

调试 APK 位于 `app/build/outputs/apk/debug/`。构建时无需百炼密钥。
