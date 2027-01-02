# 椒盐视频 · SaltVideo

基于 [Moriafly/SaltVideo](https://github.com/Moriafly/SaltVideo) 的社区维护分支，沿用 [GPL-3.0](LICENSE)。本仓库独立维护，与原作者发布的应用使用不同包名和签名。

[下载最新正式版](https://github.com/qiu9011/SaltVideo/releases/latest) · 适用于 Android 12 及以上的 ARM64 设备，包名为 `io.github.qiu9011.saltvideo`。

新工程在 [player](player) 中，原来的 [app](app) 目录保留供对照，不参与构建。模块划分、架构约定、验证方式和后续待办见 [AGENTS.md](AGENTS.md)。

## 播放

- 使用 GSYVideoPlayer 15.0.0 的 Exo2 模块。通过 GSY 的 IjkExo2MediaPlayer 管理播放，Media3 处理轨道和数据源，SurfaceView 承载视频。媒体控制和通知通过 MediaSessionService 接入系统。
- 支持本地视频、HTTP、HTTPS 和 HLS。可从系统文件管理器的“打开方式”选择椒盐视频。默认关联由系统和来源应用决定。
- 支持顺序播放、播放列表、记忆进度、变速不变调、画中画和音轨选择。字幕面板支持内嵌字幕及 SRT、ASS、SSA、VTT、TTML 外挂文件。复杂 ASS 特效受 Media3 支持范围限制。
- 点击画面显示控件，双击中央暂停或播放，双击左右区域回退或前进 10 秒。横向拖动或拖动柠檬进度条调整进度，长按临时加速。左侧上下滑动调整窗口亮度，退出播放时恢复。右侧滑动调整系统媒体音量。
- 播放或暂停时，点击画面右侧的相机按钮，或按系统传给应用的实体拍照键，将当前视频画面存为 PNG，位于相册的 `Pictures/SaltVideo`。只截取视频层，不含播放器控件或独立字幕层。精确选帧时可先暂停。受保护的画面可能无法截取，HDR 色彩可能与屏幕显示不同。
- 根据视频显示比例自动切换横竖屏。右上角锁定当前方向，右下角手动旋转。平板分屏、画中画和系统方向限制可能优先于应用的方向请求。
- 播放页显示当前的非默认倍速。右侧「倍速」面板可选择 0.25 到 4 倍速并切换音调校正。「字幕与音轨」支持开关、选轨、调整字号和更换、卸载外挂字幕。轨道按语言、编码和声道数标识，同名轨道追加序号。重载字幕会重建媒体源，并尝试恢复当前进度、倍速和音轨。
- 右上角「视频信息」展示当前解码器、渲染与丢帧计数、分辨率、帧率、码率、色彩和音频参数。按需读取本地文件的媒体信息。部分 MP4 可从样本表计算流大小，从 HEVC 配置读取色度抽样和杜比视界参数。无可靠来源的字段省略，估算数据单独标明。
- 视频默认优先硬件解码，部分解码失败会换用系统软件解码器重试一次。HDR、Dolby Vision、杜比音频的可用性取决于片源、设备解码器、显示和音频输出链路。没有捆绑授权杜比解码器。
- Media3 音频通常优先使用系统解码器，缺少支持时可使用 [FFmpeg 扩展](https://github.com/putdotio/media3-ffmpeg-decoder)。对系统媒体库中的本地 MP4，若音轨是未加密的双声道 AAC-LC（44.1 或 48 kHz），且系统只能软解、无法直通输出，会优先尝试 FFmpeg 以降低 CPU 开销。该音轨解码出错时会尝试切回系统解码器一次。
- 全屏播放时，如果没有其他界面在读取历史、进度和收藏，媒体库会暂停监听这些列表，返回时再刷新。收起控件不会额外写入进度，暂停和退出仍保存断点。
- 控件或侧栏显示期间通过 PixelCopy 实时采样播放器自己的 SurfaceView。SDR 和 HDR 最长边分别为 96 和 64 像素。底部区域逐渐混入相邻画面颜色，再平滑前后帧，减轻滚动文字导致的闪动。采样耗时较长或出现丢帧时降低频率，暂停时取单帧，隐藏或进入后台后停止。面板与模糊层使用同一份动画进度。


网络页提供 WebDAV、SMB 和 FTP 浏览。WebDAV 使用 Basic 认证并依赖服务端支持 PROPFIND 和字节范围读取。SMB 地址应包含共享名。FTP 使用被动模式。网络页在本机保存完整播放链接和成功连接的服务器，点击记录即可播放或连接，左滑可编辑、置顶或删除。服务器密码使用 Android Keystore 密钥加密保存，地址、账号和链接参数以明文保存在应用私有目录。网络条目不写入媒体库播放历史。HTTP、FTP 不保护明文凭据，请优先选择 HTTPS WebDAV。私有媒体通过本机回环地址上的随机临时路径提供 Range 读取。

## 构建

使用 JDK 21、Android SDK 37.1、Gradle Wrapper。安装对应 SDK 后在项目根目录运行以下命令。

```powershell
.\gradlew.bat :player:assembleDebug :player:testDebugUnitTest :player:lintDebug
```

调试包生成在 `player/build/outputs/apk/debug/player-debug.apk`。仅打包 ARM64（`arm64-v8a`）原生库。项目不含发行签名。UI 使用 Jetpack Compose、SaltUI 3.1.0、SaltNavigator 与 Navigation 3，图片使用 Coil 3，设置使用 DataStore。


