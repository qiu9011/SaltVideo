# 椒盐视频 · SaltVideo

基于 [Moriafly/SaltVideo](https://github.com/Moriafly/SaltVideo) 的社区维护分支，沿用 [GPL-3.0](LICENSE)。本仓库独立维护，与原作者发布的应用使用不同包名和签名。

当前开发版面向 Android 12 及以上，包名为 `io.github.qiu9011.saltvideo`。新工程在 [player](player) 中，原来的 [app](app) 目录保留供对照，不参与构建。

## 播放

- 使用 GSYVideoPlayer 15.0.0 的 Exo2 模块。通过 GSY 的 IjkExo2MediaPlayer 管理播放，Media3 处理轨道和数据源，SurfaceView 承载视频。媒体控制和通知通过 MediaSessionService 接入系统。
- 支持本地视频、HTTP、HTTPS 和 HLS。可从系统文件管理器的“打开方式”选择椒盐视频。默认关联由系统和来源应用决定。
- 支持顺序播放、播放列表、记忆进度、变速不变调、画中画和音轨选择。字幕面板支持内嵌字幕及 SRT、ASS、SSA、VTT、TTML 外挂文件。复杂 ASS 特效受 Media3 支持范围限制。
- 点击画面显示控件，双击中央暂停或播放，双击左右区域回退或前进 10 秒。横向拖动或拖动柠檬进度条调整进度，长按临时加速。左侧上下滑动调整窗口亮度，退出播放时恢复。右侧滑动调整系统媒体音量。
- 根据视频显示比例自动切换横竖屏。右上角锁定当前方向，右下角手动旋转。平板分屏、画中画和系统方向限制可能优先于应用的方向请求。
- 播放页显示当前的非默认倍速。右侧「倍速」面板可选择 0.25 到 4 倍速并切换音调校正。「字幕与音轨」支持开关、选轨、调整字号和更换、卸载外挂字幕。轨道按语言、编码和声道数标识，同名轨道追加序号。重载字幕会重建媒体源，并尝试恢复当前进度、倍速和音轨。
- 右上角「视频信息」展示当前解码器、渲染与丢帧计数、分辨率、帧率、码率、色彩和音频参数。按需读取本地文件的媒体信息。部分 MP4 可从样本表计算流大小，从 HEVC 配置读取色度抽样和杜比视界参数。无可靠来源的字段省略，估算数据单独标明。
- 默认优先硬件解码，部分解码失败会换用系统软件解码器重试一次。音频优先使用系统解码器，缺少支持时可使用 [Media3 FFmpeg 扩展](https://github.com/putdotio/media3-ffmpeg-decoder) 解码。HDR、Dolby Vision、杜比音频的可用性取决于片源、设备解码器、显示和音频输出链路。没有捆绑授权杜比解码器。
- 控制栏或侧栏可见时，使用 PixelCopy 采样播放器自己的视频表面。SDR 缩略图最长边 96 像素，HDR 最长边 64 像素并限制采样频率。单次取样结束后按耗时调节刷新间隔，暂停时只取一帧，隐藏控件或应用进入后台时停止采样。单次取样和处理耗时达到 150 毫秒，或一次显示期间检测到新增至少 3 帧丢弃，会停止刷新当前背景，优先保证视频播放。系统省电、热状态达到中等或采样失败时使用渐变遮罩，保留原视频输出路径。

## 媒体库与网络

在视频页授权扫描系统媒体库，也可用 SAF 选择指定目录。Android 的部分授权、应用私有目录、未索引文件和存储提供方会限制可见范围。Room 保存可用媒体索引、本地播放历史、断点及收藏。临时外部 URI 的读取授权可能随来源应用或任务结束而失效。

网络页提供 WebDAV、SMB 和 FTP 浏览。WebDAV 使用 Basic 认证并依赖服务端支持 PROPFIND 和字节范围读取。SMB 地址应包含共享名。FTP 使用被动模式。网络账号仅在当前进程使用，网络条目不写入播放历史。HTTP、FTP 不保护明文凭据，请优先选择 HTTPS WebDAV。私有媒体通过本机回环地址上的随机临时路径提供 Range 读取。

## 构建

使用 JDK 21、Android SDK 37.1、Gradle Wrapper。安装对应 SDK 后在项目根目录运行以下命令。

```powershell
.\gradlew.bat :player:assembleDebug :player:testDebugUnitTest :player:lintDebug
```

调试包生成在 `player/build/outputs/apk/debug/player-debug.apk`。目标架构为 ARM64、x86_64。项目不含发行签名。UI 使用 Jetpack Compose、SaltUI 3.1.0、SaltNavigator 与 Navigation 3，图片使用 Coil 3，设置使用 DataStore。

## 验证范围

- JVM 测试覆盖媒体识别和排序、进度保存、回环 HTTP Range、WebDAV 鉴权与目录解析、FTP 控制与数据连接，以及手势、方向选择、模糊处理、媒体参数格式化和 MP4 边界检查。
- 历史版本在 Android 16 模拟器上验证了手机和平板布局、本地 H.264、HLS、MKV 内嵌中文字幕、音轨切换、暂停和续播。模拟器无法解码本次测试的 1080p HEVC Main10 PQ 样片，已验证回退和失败提示。
- 历史版本在 Android 17 ARM64 真机上验证了 H.264 720p30 与 HEVC Main10 1080p24 硬件解码、切后台暂停和重新打开续播。HEVC 测试片带有静态 HDR 元数据，SurfaceFlinger 显示视频图层为 BT2020_ITU_PQ。这只能确认这段素材的输出路径，不能用于评价屏幕亮度或色准。
- 0.2.3-dev 在一台 Android 17 ARM64 真机上验证了方向锁定、手动旋转、旋转元数据、窗口亮度和轨道名称。自制 4K30 HDR10 / Dolby Vision 8.1 与 4K60 HLG / Dolby Vision 8.4 样片使用设备视频解码器，AC-3、E-AC-3、TrueHD 六声道输入通过 FFmpeg 解码并观察到 AudioTrack 启动。
- 5 分钟 4K60 Dolby Vision 8.4 样片播放至结束，Media3 记录渲染 18,000 帧、丢弃 0 帧。20 个 SurfaceFlinger 播放采样窗口的帧率中位数为 59.976 FPS，最大帧间隔 33.218 ms。采样时系统热状态均为 0。USB 供电下未测得独立整机功耗。
- 上述合成样片仅验证特定播放链路，无法确认杜比认证、色准、Atmos、透传或物理多声道输出。其他设备和片源、长时间热稳定性、真实 NAS 的 SMB、WebDAV、FTP 兼容性仍待验证。
