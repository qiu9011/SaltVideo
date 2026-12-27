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
    // Both lists are sorted. Consume equal runs together so duplicate IDs are harmless.
    val removed = ArrayList<Long>()
    var i = 0
    var j = 0
    while (j < visible.size) {
        val id = visible[j++]
        while (i < stored.size && stored[i] < id) removed.add(stored[i++])
        if ((i == stored.size || stored[i] != id) && id !in reported) return null
        while (i < stored.size && stored[i] == id) i++
        while (j < visible.size && visible[j] == id) j++
    }
    while (i < stored.size) removed.add(stored[i++])
    return MediaDelta(reported.filterKeys { visible.binarySearch(it) >= 0 }.values.toList(), removed)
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
