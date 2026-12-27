package com.salt.video.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET = "io.github.qiu9011.saltvideo.benchmark"
private val ui by lazy { UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()) }

private fun findText(text: String) =
    checkNotNull(ui.wait(Until.findObject(By.pkg(TARGET).text(text)), 5_000)) {
        "测试包未显示「$text」，已停止操作"
    }

private fun MacrobenchmarkScope.launchLibrary() {
    startActivityAndWait()
    findText("全部视频")
}

private fun visitTabs() {
    // Wait for content unique to the destination, not the always-visible tab text.
    for ((tab, content) in listOf(
        "收藏夹" to "收藏视频",
        "网络" to "连接服务器",
        "设置" to "界面风格",
        "视频" to "全部视频"
    )) {
        findText(tab).click()
        findText(content)
        ui.waitForIdle(1_000)
    }
}

@RunWith(AndroidJUnit4::class)
class StartupAndNavigationBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test fun coldWithoutProfile() = cold(CompilationMode.None())

    @Test fun coldWithProfile() = cold(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun cold(mode: CompilationMode) = rule.measureRepeated(
        packageName = TARGET,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 5
    ) { launchLibrary() }

    @Test fun navigation() = rule.measureRepeated(
        packageName = TARGET,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        iterations = 5,
        setupBlock = { launchLibrary(); ui.waitForIdle(1_000) }
    ) { visitTabs() }
}

@RunWith(AndroidJUnit4::class)
class StartupProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    @Test fun collectStartupAndNavigation() = rule.collect(
        packageName = TARGET,
        outputFilePrefix = "SaltVideo"
    ) {
        launchLibrary()
        visitTabs()
    }
}
