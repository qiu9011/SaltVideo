# 椒盐视频 · SaltVideo

基于 [Moriafly/SaltVideo](https://github.com/Moriafly/SaltVideo) 的社区维护分支，沿用 [GPL-3.0](LICENSE)。本仓库独立维护，与原作者发布的应用使用不同包名和签名。

当前开发版面向 Android 12 及以上，包名为 `io.github.qiu9011.saltvideo`。新工程在 [player](player) 中，原来的 [app](app) 目录保留供对照，不参与构建。

## 播放

- 使用 GSYVideoPlayer 15.0.0 的 Exo2 模块。通过 GSY 的 IjkExo2MediaPlayer 管理播放，Media3 处理轨道和数据源，SurfaceView 承载视频。媒体控制和通知通过 MediaSessionService 接入系统。
- 支持本地视频、HTTP、HTTPS 和 HLS。可从系统文件管理器的“打开方式”选择椒盐视频。默认关联由系统和来源应用决定。
- 支持顺序播放、播放列表、记忆进度、变速不变调、画中画和音轨选择。字幕面板支持内嵌字幕及 SRT、ASS、SSA、VTT、TTML 外挂文件。复杂 ASS 特效受 Media3 支持范围限制。
- 点击画面显示控件，双击中央暂停或播放，双击左右区域回退或前进 10 秒。横向拖动调整进度，长按临时以两倍速播放。
- 默认优先硬件解码，部分解码失败会换用系统软件解码器重试一次。打开播放设置可查看视频编码、色彩传递函数和实际解码器。HDR、Dolby Vision、杜比音频的可用性取决于片源、设备解码器、显示和音频输出链路。没有捆绑授权杜比解码器。
- 控件出现时对 SDR 画面按需取一张最长边 192 像素的缩略图，叠加模糊和渐变。HDR 与取图失败时使用渐变。无需定时截屏。

## 媒体库与网络

在视频页授权扫描系统媒体库，也可用 SAF 选择指定目录。Android 的部分授权、应用私有目录、未索引文件和存储提供方会限制可见范围。Room 保存可用媒体索引、本地播放历史、断点及收藏。临时外部 URI 的读取授权可能随来源应用或任务结束而失效。

网络页提供 WebDAV、SMB 和 FTP 浏览。WebDAV 使用 Basic 认证并依赖服务端支持 PROPFIND 和字节范围读取。SMB 地址应包含共享名。FTP 使用被动模式。网络账号仅在当前进程使用，网络条目不写入播放历史。HTTP、FTP 不保护明文凭据，请优先选择 HTTPS WebDAV。私有媒体通过本机回环地址上的随机临时路径提供 Range 读取。

## 构建

使用 JDK 21、Android SDK 37.1、Gradle Wrapper。安装对应 SDK 后在项目根目录运行以下命令。

```powershell
.\gradlew.bat :player:assembleDebug :player:testDebugUnitTest
```

调试包生成在 `player/build/outputs/apk/debug/player-debug.apk`。目标架构为 ARM64、x86_64。项目不含发行签名。UI 使用 Jetpack Compose、SaltUI 3.1.0、SaltNavigator 与 Navigation 3，图片使用 Coil 3，设置使用 DataStore。

## 验证范围

- JVM 测试覆盖媒体识别和排序、进度保存、回环 HTTP Range、WebDAV 鉴权与目录解析、FTP 控制与数据连接。
- Android 16 模拟器验证了手机和平板布局、本地 H.264、HLS、MKV 内嵌中文字幕、音轨切换、暂停和续播。模拟器无法解码本次测试的 1080p HEVC Main10 PQ 样片，已验证回退和失败提示。
- Android 17 ARM64 真机验证了 H.264 720p30 与 HEVC Main10 1080p24 硬件解码、切后台暂停和重新打开续播。HEVC 测试片带有静态 HDR 元数据，SurfaceFlinger 显示视频图层为 BT2020_ITU_PQ。这只能确认这段素材的输出路径，不能用于评价屏幕亮度或色准。
- 仍需验证不同 Dolby Vision Profile、杜比音频、长时间播放能耗和温升。真实 NAS 的 SMB、WebDAV、FTP 兼容性有待验证。
