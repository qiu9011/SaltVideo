# 椒盐视频启动与导航基准

测试目标为独立应用 `io.github.qiu9011.saltvideo.benchmark`。它使用本机调试签名，应用本身不可调试，允许 shell 采样。该变体移除了视频与外部存储读取权限，跳过媒体库扫描。测试只点击目标包内的导航标签，不打开媒体、文件选择器或网络连接。结果只代表空媒体库。

## 构建与执行

在项目根目录的 PowerShell 中构建两个 APK。

```powershell
.\gradlew.bat :player:assembleBenchmark :benchmark:assembleBenchmark --console=plain
```

安装前确认已取得设备和调试签名授权，USB 仅连接 PLK110。检查 `adb -d get-state` 为 `device`，`adb -d shell getprop ro.product.model` 为 `PLK110`。若断开、离线或型号不符，立即停止。按顺序覆盖安装目标包与测试包，保留原应用及数据。

```powershell
adb -d install -r player/build/outputs/apk/benchmark/player-benchmark.apk
adb -d install -r -t benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk
```

设备解锁并待温度稳定后运行。脚本只调用已安装的测试包，不负责安装、卸载或改动系统设置。

```powershell
.\benchmark\Run-Benchmark.ps1 -Scenario All
.\benchmark\Run-Benchmark.ps1 -Scenario Profile
```

- `All` 运行两组冷启动和一组导航，每组 5 次。可选 `Cold` 或 `Navigation` 单独复测。冷启动对比无预编译与强制加载包内 Baseline Profile，比较 `timeToInitialDisplayMs` 中位数。包内也可能包含依赖库提供的规则。
- 导航从视频页依次进入收藏夹、网络、设置，再回到视频页。首页启动在测量区间外。对比 `frameDurationCpuMs` 和 `frameOverrunMs` 的中位数、P95 和 P99。前后两次应保持相同设备、系统、刷新率、温度和供电条件。
- `Profile` 单独执行 `BaselineProfileRule` 采集启动和导航，使用 Android 13 及以上真机。输出中的 `SaltVideo-baseline-prof*.txt` 是候选规则，按测试输出列出的路径取回本地检查。不要把整段导航当作启动阶段规则。

`player/src/main/baseline-prof.txt` 的应用规则来自 PLK110 上冷启动及四个导航页的 ART 记录。若厂商系统上的自动收集停在导出阶段，确认导航流程已完成，再在上述专用测试包上运行 `adb -d shell cmd package dump-profiles --dump-classes-and-methods io.github.qiu9011.saltvideo.benchmark`。取回输出中指定的文本，剔除内联缓存、动态合成类和非应用包规则。采集流程不会自动覆盖该文件。检查候选规则对应当前版本，确认无测试包类后，才更新源文件、重建并重新对比两组冷启动。JSON、Perfetto 跟踪和未经审查的采集文件保留在本地。

参考 [Android Macrobenchmark 指南](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview) 和 [Baseline Profile 采集指南](https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile)。

## PLK110 原生命令测量

当 Macrobenchmark 无法读取 `/data/misc/perfetto-traces/trace_output.pb` 大小时，可独立运行以下脚本。只需安装上述空库目标包，保持 PLK110 解锁、竖屏 1272×2772、默认导航布局，运行时不要操作屏幕。

```powershell
.\benchmark\Measure-PLK110.ps1
```

脚本仅对 `io.github.qiu9011.saltvideo.benchmark` 执行 5 次 `am start -S -W`，检查冷启动状态并报告 TotalTime 与中位数。随后按收藏夹、网络、设置、视频顺序各点击一次，每次点击前后检查设备、前台窗口与竖屏尺寸。连接异常、焦点不符或读不到有效帧时停止。脚本不会安装、卸载、清数据、重置统计、申请权限或更改系统设置。

每次点击前后读取目标包的 `dumpsys gfxinfo ... framestats`，仅取较上次最新 IntendedVsync 更晚且 Flags 为 0 的有效完成帧，以 FrameCompleted 减 IntendedVsync 计算毫秒数。按最近秩报告帧数和 P50、P95、P99。固定坐标依赖当前布局，焦点检查不能确认具体页面。样本可能包含过渡期间的其他界面绘制，也可能受系统环形缓冲区限制。上述时间与 Macrobenchmark 的首次显示时间、CPU 帧耗时或超期时间不可直接混用。
