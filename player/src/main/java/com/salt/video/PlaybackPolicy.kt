package com.salt.video

import kotlinx.coroutines.*

internal fun Options.playbackSettings() = PlaybackSettings(preferMpv, hardware, hdr)

// display describes the screen with HDR allowed. video lists the range of each video
// variant; null while the tracks are unknown and empty for an audio-only item.
internal fun sourceTraits(display: HdrPolicy, range: DynamicRange?, video: List<DynamicRange>?) = SourceTraits(
    video = video == null || video.isNotEmpty(),
    sdr = range == DynamicRange.SDR,
    rejected = display.toneMap(range),
    nativeDolby = range == DynamicRange.DOLBY && DynamicRange.DOLBY in display.supported.orEmpty(),
    mixedRanges = video == null || video.distinct().let { ranges ->
        ranges.size > 1 && ranges.any { it != DynamicRange.SDR && display.permits(it) }
    }
)

internal class PlaybackQueue(
    private val state: () -> Now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val unavailable: (Now, String) -> Unit = { _, _ -> },
    private val load: (Now, Long) -> Unit
) {
    private var opening: Job? = null

    // A paged queue may not hold the row yet. Wait for it so a placeholder never reaches the player;
    // a newer open or next/previous cancels the wait, so only the last choice is prepared.
    fun open(queue: List<Clip>, index: Int, at: Long) {
        if (index !in queue.indices) return
        opening?.cancel()
        opening = null
        val now = Now(queue, index, playing = true)
        if (queue is ClipQueue) opening = scope.launch {
            val clip = try {
                queue.await(index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                unavailable(now, "无法读取播放列表，请重试")
                return@launch
            }
            ensureActive()
            if (clip == null) unavailable(now, "视频已移除") else load(now, at)
        } else load(now, at)
    }
    fun step(delta: Int) {
        val now = state()
        nextQueueIndex(now.index, now.queue.size, delta)?.let { open(now.queue, it, -1L) }
    }
    fun cancel() { opening?.cancel(); opening = null }
}
