# 给后续开发者 / Agent 的交接说明

当前版本 `0.4.3`（versionCode 11），minSdk 31，仅打包 `arm64-v8a`。包名 `io.github.qiu9011.saltvideo`。
本文件说明 0.4.0-beta 这一轮做了什么、代码怎么分层、哪些约定不能破坏、怎么验证和继续做。
更早的历史见 `README.md` 与 `player/VERIFICATION.md`。

## 构建与测试

- JDK 21、Android SDK 37.1、Gradle Wrapper（离线可加 `--offline`）。
- 单测：`:player:testDebugUnitTest :network-core:testDebugUnitTest`。SQLite 相关 3 项需要环境变量
  `SALT_SQLITE_JAR` 指向 `sqlite-jdbc-3.41.2.2.jar`，否则会跳过。当前共 208 项（player 171、network-core 37）。
- 完整检查：`:player:assembleDebug :player:assembleRelease :player:lintDebug :benchmark:assembleBenchmark :player:assembleBenchmark`，
  再跑 `python player/verify_packages.py`（校验两个 APK 的 14 个 ARM64 原生库与清单主题）。
- Release 默认未配置发行签名，产物是 `player-release-unsigned.apk`。0.4.3 正式版使用精简的 Release 构建，沿用 0.4.1-beta 和 0.4.2-beta 的调试签名。
- 数据库 schema 导出在 `player/schemas/com.salt.video.LibraryDatabase/{2,3}.json`，改表必须升版本并写迁移（`libraryUpgrade`）。
- 真机验收工具不入库，在本地 `dist/`（已被 `.gitignore` 忽略）：`dist/claude-ui-20261227/lab.gradle` 注入隔离 buildType `lab`
  （applicationIdSuffix `.benchmark`，只含合成样片与检查代码），`ui.py` / `perf.py` / `push.py` 通过 ADB 驱动，
  工作笔记在 `dist/work-20261227/`。真机上不要卸载用户的正常包或旧基准包，除非用户明确同意。

## 模块结构

| 模块 | 内容 | 依赖 |
| --- | --- | --- |
| `:media-core` | 纯 Kotlin 的 `MediaOrder.kt`：自然排序、文件夹/视频排序 | 无 Android |
| `:playback-core` | `BackendSwitch.kt`（选内核与切换计划）、`PlaybackPlan.kt`（尝试与回退）、`DecoderCapabilities.kt`（硬解能力、失败缓存） | 纯 Kotlin |
| `:network-core` | WebDAV/SMB/FTP 远程（`NetworkDav/Smb/Ftp`）、`NetworkBridge`、`RemoteAccess`、`RemoteDescriptor`、`NetworkDataSource`；smbj/commons-net 只在这里 | 纯 Kotlin + 网络库 |
| `:player` | 应用、UI、播放会话、mpv 适配、媒体库 Room、磨砂 | 上面三个 |
| `:benchmark` | Macrobenchmark 入口 | `:player` |

`app/` 是上游旧工程，仅供对照，不参与构建。

## 播放层

- 没有集中式 `Engine` 了。`PlaybackController`（接口）+ `PlaybackSession`（执行者，`PlaybackService` 持有）负责顺序：
  一次只活一个内核，释放顺序固定（release → 网络 → Surface → 创建）。`PlaybackHost`/`GsyPlayerManager` 是平台侧，
  同一 Service 项只建一个 GSY 管理器，不要改全局 `PlayerFactory`。
- `BackendSwitch`（playback-core）决定用 Media3 还是 mpv；`FocusGate` 决定何时恢复声音；`PlaybackPolicy` 把设置和片源
  特性转成 `SourceTraits`。`PlaybackState`/`PlaybackItem` 保存跨内核、跨队列项的轨道选择、外挂字幕、变速等。
- 状态有三个 flow：`ui`（含每次进度 tick）、`status`（无 tick）、`progress`（仅位置）。界面尽量用 `status` + `progress`，
  只有进度条和时钟单独收集 `progress`（`PlayerScreen.TimelineRow`），避免整屏重组。
- `PlaybackQueue` 支持分页队列（`ClipQueue`）：`open` 时等待 `await(index)` 拿到真实行；新请求会取消旧等待，只准备最后一集。
- GSY 仍是外壳，默认 Media3 Exo2。`GsyMpvMediaPlayer` 是 mpv 适配；`MpvDecoder` 的调用全部在单独的 `Salt-mpv` 线程，
  不允许在主线程调用 mpv 或加载 native 库。
- mpv 侧：`MpvPolicy` 决定 DIRECT / TONE_MAP / SOFTWARE；`MpvOptions` 生成选项（线程、缓存、丢帧策略）；
  `MpvHdrSurface` 负责 GLES 下的 10bit BT.2020 PQ 窗口（探测失败自动回退并复位）；`MpvInput` 管 `fd://` 与远程代理；
  `MpvTracks` 映射轨道；`HardwareVideo` 缓存设备/编码的硬解能力和负缓存。远程断流、权限拒绝、音频失败不得算作解码失败。
- 杜比视界：`HdrPolicy` 判断屏幕能力；支持 DV 的屏幕（如 PLK110）走 `preferNativeDolby` 回 Media3 原生解码，
  非杜比屏走 mpv 播基础层。
- `DecoderEvents` 把内核回调归一成 `Outcome`（Ended / Failed / NativeDolby / RangeRejected），下一步由会话决定。

## 磨砂与功耗

- `Glass.kt`：页面内容录进 `GraphicsLayer`，悬浮控件用 GPU 模糊，不复制整屏位图。导航栏 `HomeDock` 保留白/蓝/柠檬黄底色。
- `ControlGlass.kt`：PixelCopy 采样在独立 `SaltGlass` 线程，三缓冲；`GlassSampling.kt` 做区域、锚点（字幕行上方）与平滑；
  动态磨砂必须持续随内容更新，不能退化成只取一帧，滚动高对比字幕不能闪。
- `PowerPolicy.kt` / `RenderBudget.kt`：四档 `PowerTier`（Full / Eased / Limited / Critical），按温控、节电、帧率、丢帧、
  分辨率与 HDR 决定磨砂采样间隔（SDR 约 220ms、HDR 约 620ms）和解码预算。侧栏与磨砂共用同一个 `panelProgress`。

## 媒体库与网络

- Room v3：`library_rows` 用自增 id，存 `nameKey`/`folderKey`/`formatKey` 等排序键和索引；`order_version` 标记排序键版本，
  `ensureOrder` 负责重建。迁移 `2→3` 见 `libraryUpgrade`。
- `CatalogPages.kt`：`ClipPages` 按 id 分页（每页 64 条，保留最近 6 页），`ClipQueue` 是给播放器的惰性队列。
  行被删时该位置不会换成别的文件（返回空 uri 占位）；同一排序的 `Catalog.ordered` 会复用上次结果，需要最新数据时新建 `Catalog`。
- `IndexSync.kt`：扫描增量 `MediaRefresh` 与 `SourceUpdate`；`LibraryDatabase.updateIndex` 在一个事务里应用变更与检查点。
- 网络：`NetworkRemote` 是 sealed，读方法在 internal 的 `MediaRemote`/`NetworkSession`；`RemoteDescriptor.needsBridge/issue`
  提供代理与拒绝原因；`RemoteAccess` 只对持久的 `NetworkIssue`（FILE 作用域）暴露 `refusal`。

## 不要破坏的产品约定

- 首页悬浮导航栏下方透明，底色白 / 蓝 / 柠檬黄；经典椒盐与柠檬晴空双风格、深色模式、自定义壁纸（0～40dp 模糊）。
- 柠檬片拖点、时间线拖动；点击画面唤出控件、双击中央暂停、双击左右 ±10 秒、横向拖动、长按临时加速、左右侧滑亮度/音量。
- 画中画、退出横屏恢复方向、长按文件操作、手势、通知/媒体会话。
- 基准测试依赖的文案不能改：全部视频、收藏夹、收藏视频、网络、连接服务器、设置、界面风格、视频。
- 代码风格与现有一致：紧凑、注释少而只说明原因、不新增第三方依赖（网络库已集中在 `:network-core`）。
- 不夸大验证结论：没有实测的写「未验证」；硬解器名字或日志不等于原生 HDR 或零拷贝。

## 0.4.0-beta 已验证与未验证

PLK110 真机、隔离包、合成样片已实测：
- 导航栏磨砂浅/深/经典/滚动；滚动 567 帧卡顿 2.47%，P95 13ms。
- 媒体库 `libpages`：1 万、5 万条排序/搜索/队列一致，首屏 16ms / 59ms，v2→v3 迁移 PASS。
- mpv：HEVC Main10 PQ/HLG/SDR 均 Surface 直出 10bit；旋转 HLG 走 GLES 输出 10bit PQ；FFV1 与 MPEG-4 软解 GPU 合成；
  DV8 基础层映射 SDR；DV8.4 在杜比屏回 Media3 `c2.qti.dv.decoder`。
- 内核切换：mpv↔Media3 位置、音轨、字幕、倍速保留；独立透明字幕 Surface；5 分钟 4K60 DV 长播 18000 帧 0 丢弃。
- 磨砂日志：SDR `every=220ms`、HDR `every=620ms`。

未验证 / 下一步：
- 真实 NAS 的 SMB / WebDAV / FTP 播放、断流重连、错误密码提示（只有单测与假源）。
- 系统温控档位切换（`cmd thermalservice override-status`，会改设备状态，需先征得用户同意）；真实功耗与长时间发热。
- ASS 样式与暂停改字号、画中画、拔耳机、来电打断、外挂字幕选择/卸载界面、连续下一集、连续切 5 次的手动交互验收。
- 数据层（`:library-core`）和播放 UI 层继续拆模块、减少全局对象、ViewModel + 单向数据流的进一步整理。
- mpv 作为日常主力的打磨：HDR 直出被拒时的回退路径、StallWatch/断流阈值、硬解能力未知时的策略。

## 协作约定

- 删除、付款、对外发布、接触密钥之前先问用户；不接触用户的私人媒体、账户和密钥；不改用户的长期配置。
- 真机只用用户指定的设备（PLK110），先双确认；只测隔离包与合成样片；截图前确认焦点在隔离包。
- 不主动提交、推送、发布；用户明确要求时再做。汇报分开写已实测、未验证、没做到。
