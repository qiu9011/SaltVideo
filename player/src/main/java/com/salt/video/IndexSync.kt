package com.salt.video

internal enum class MediaRefresh { Full, Delta, Reuse }

internal fun mediaRefresh(
    access: VideoAccess,
    previous: MediaCheckpoint?,
    current: MediaCheckpoint?,
): MediaRefresh = when {
    access != VideoAccess.Full || previous == null || current == null -> MediaRefresh.Full
    previous.source != current.source || previous.version != current.version -> MediaRefresh.Full
    current.generation < previous.generation -> MediaRefresh.Full
    current.generation == previous.generation -> MediaRefresh.Reuse
    else -> MediaRefresh.Delta
}

internal class MediaDelta(val changed: List<IndexedVideo>, val removed: List<Long>)

// GENERATION_MODIFIED does not report deleted, trashed or newly hidden videos.
// Require an exact ID match after merging. If a row appeared without a matching
// generation (e.g. provider-specific visibility changes), fall back to a full read.
// Works on bare IDs, so one new video does not load the whole index. Sorts its arguments.
internal fun mediaDelta(stored: LongArray, changed: List<IndexedVideo>, visible: LongArray): MediaDelta? {
    stored.sort()
    visible.sort()
    if (stored.isNotEmpty() && stored[0] < 0) return null
    val reported = LinkedHashMap<Long, IndexedVideo>()
    for (row in changed) reported[row.uri.substringAfterLast('/').toLongOrNull() ?: return null] = row
    if (visible.any { stored.binarySearch(it) < 0 && it !in reported }) return null
    return MediaDelta(reported.filterKeys { visible.binarySearch(it) >= 0 }.values.toList(),
        stored.filter { visible.binarySearch(it) < 0 })
}

internal data class SourceUpdate(
    val source: String,
    val changed: List<IndexedVideo>,
    val removed: List<String>,
    val checkpoint: MediaCheckpoint?,
) {
    val modified get() = changed.isNotEmpty() || removed.isNotEmpty()
}

internal fun sourceUpdate(
    source: String,
    previous: List<IndexedVideo>,
    current: List<IndexedVideo>,
    checkpoint: MediaCheckpoint?,
): SourceUpdate {
    val stale = previous.associateByTo(HashMap(), IndexedVideo::uri)
    val changed = current.filter { stale.remove(it.uri) != it }
    return SourceUpdate(source, changed, stale.keys.toList(), checkpoint)
}
