# VoiceLens

VoiceLens 是一款面向 ChatGPT 的 Android 朗读工具，支持 Android 9（API 28）及以上。连接 Shizuku 后，可通过悬浮球朗读 ChatGPT 已完成的回复，或在生成时使用阿里云百炼的 Qwen 语音分段朗读。

## 安装和设置

1. 从本分支[构建并安装 APK](#从源码构建)。
2. 打开 VoiceLens，在「设置 API Key」中填写阿里云百炼密钥。API Host 默认为 `dashscope.aliyuncs.com`。使用新加坡地域或专属工作空间时，填写对应的 API Host 域名。
3. 点击「开启悬浮球」，按 Android 提示授权在其他应用上层显示。
4. 安装并启动 Shizuku，在 VoiceLens 的「后台与 Shizuku」中完成授权。 [Shizuku 启动指南](https://shizuku.rikka.app/zh-hans/guide/setup/)
5. 打开 ChatGPT，单击悬浮球朗读最近一条已完成的回复。

在「音色与语音参数」中可调整音色、语速、音高和音量。默认使用 Cherry，语速和音高均为 100%，音量为 50%。语速和音高可在 50%–200% 之间调节。

若已安装调试版，正式签名 APK 需要在卸载调试版后安装。卸载会清除本机配置。

## ChatGPT 操作集

在设置页打开「ChatGPT 操作集」，可分别设置单击、双击和三击。每个手势也可以绑定「停止朗读或监听」或「无操作」。「恢复默认」会保存下表中的手势。升级时会沿用已保存的 ChatGPT 朗读与监听绑定，旧版剪贴板绑定会设为「无操作」。

| 手势 | 操作 |
| --- | --- |
| 单击 | 朗读当前界面最近一条已完成的回复。 |
| 双击 | 等待下一条回复，生成时分段朗读，读完退出。等待时显示中心亮点和扩散光圈。 |
| 三击 | 持续监听，读完后继续等待。新回复开始生成时中断上一条并清空待播内容。等待时显示两段旋转弧线。 |

再次使用当前操作的手势即可停止，也可以绑定「停止朗读或监听」。

切换应用或打开控制中心时，已排队的语音继续播放。持续监听暂时暂停，悬浮球在语音播完后显示暂停符号，回到 ChatGPT 时自动恢复。如果同一回复在离开期间仍在生成，回到 ChatGPT 后会接着读可识别的剩余内容。

VoiceLens 使用 Shizuku 读取前台 ChatGPT 的回复区域，按顺序将稳定片段送给 Qwen。当前适配 ChatGPT Android 1.2026.321 和 1.2026.328 的聊天界面，以及 1.2026.328 的工作模式。应用更新后可能需要重新适配。使用下一条或持续监听时，请让回复生成过程和正文保持可见。如果其他应用占用了 Android 的界面自动化连接，例如正在使用 Shizuku 模式的 GKD，请暂停其界面监听后重试。

## 耳机保护

- **耳机断链熔断**。朗读准备、播放或监听期间，正在使用的耳机断开时，VoiceLens 会立即清空待播语音并结束本次任务。悬浮球会震动并显示耳机离线动画，重连后可手动触发新任务。
- **防社死模式**。可在「耳机保护」开启。应用会在播放语音前检查耳机输出。没有识别到耳机时，触发朗读或监听会收到震动和动画提示。Android 12 及以上识别传统蓝牙耳机需要「附近设备」权限，设备须向系统报告耳机或头戴式耳麦类别。

## 后台与 Shizuku

- **隐藏后台卡片**。在设置页打开开关后，VoiceLens 的任务卡片会从最近任务列表中隐藏。可以从桌面图标重新打开和管理悬浮球。
- **增强悬浮球保活**。连接 Shizuku 后打开开关，VoiceLens 会通过固定 shell 命令将自身加入 Android 电池休眠白名单，并允许系统在后台服务被回收后尝试重建已开启的悬浮球。关闭时移除 VoiceLens 自己添加的豁免。手机重启后，请确认 Shizuku 已重新启动。系统强行停止和厂商后台清理仍可能结束应用。

## 悬浮球

- **移动悬浮球**。长按至轻震后拖动，松手保存位置。也可在设置页调整位置、大小、颜色和不透明度。
- **停止朗读**。预读时显示转圈，播放时显示跳动声波。再次使用触发当前操作的手势即可中断，也可使用在「ChatGPT 操作集」中绑定的停止手势。
- **快速清空**。在 ChatGPT 以外的界面双击悬浮球，会停止朗读和监听、清空待播内容，并短震一次、显示透明度涟漪。
- **识别异常**。界面上找不到已完成的回复时，悬浮球会短震并显示透明度涟漪。读取界面异常显示橙色涟漪，朗读接口异常显示红色涟漪。

## 语音合成和隐私

语音合成使用 `qwen3-tts-flash-realtime` 的 WebSocket commit 模式，接收 24 kHz PCM 音频分片并流式播放。长文本优先沿段落、句子和标点切分，文字较紧凑、数字较多或语速较慢时使用更短的片段。每段单独合成，音频按原文顺序送入同一个播放流。播放器在起播前预缓冲，在结尾等待音频输出排空。请求失败即结束本次朗读。 [百炼实时语音合成文档](https://help.aliyun.com/zh/model-studio/interactive-process-of-qwen-tts-realtime-synthesis)

- 百炼 API Key 通过 Android Keystore 加密后保存在本机，可在「管理 API Key」中移除。
- 需要朗读的 ChatGPT 回复会发往所配置的阿里云百炼服务。VoiceLens 不在本机保存朗读文本。
- 手势配置保存在本机。VoiceLens 只在 ChatGPT 位于前台时读取回复。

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
