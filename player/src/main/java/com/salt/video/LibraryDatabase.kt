package com.salt.video

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "indexed_videos", primaryKeys = ["source", "uri"])
internal data class IndexedVideo(
    val source: String,
    val uri: String,
    val title: String,
    val folder: String,
    val duration: Long,
    val modified: Long,
) {
    // File size is read from the provider on each scan. No persistent schema change.
    @androidx.room.Ignore var bytes: Long = 0
    fun clip() = Clip(uri, title, folder, duration, modified, bytes)
}

@Entity(tableName = "video_folders")
internal data class VideoFolder(@PrimaryKey val uri: String)

@Entity(tableName = "video_activity")
internal data class VideoActivity(
    @PrimaryKey val uri: String,
    val title: String,
    val folder: String,
    val duration: Long,
    val modified: Long,
    val position: Long = 0,
    val playedAt: Long = 0,
    val favoriteAt: Long = 0,
) {
    fun clip() = Clip(uri, title, folder, duration, modified)
}

@Dao
internal abstract class LibraryDao {
    @Query("SELECT * FROM indexed_videos")
    abstract suspend fun indexed(): List<IndexedVideo>

    @Upsert
    abstract suspend fun upsertIndex(rows: List<IndexedVideo>)

    @Delete
    abstract suspend fun deleteIndex(rows: List<IndexedVideo>)

    @Transaction
    open suspend fun updateIndex(snapshots: Map<String, List<IndexedVideo>>, activeSources: Set<String>) {
        val previous = indexed()
            .filter { it.source in snapshots || it.source !in activeSources }
            .associateBy { it.source to it.uri }
        val current = snapshots.values.flatten().associateBy { it.source to it.uri }
        val addedOrChanged = current.filter { (id, row) -> previous[id] != row }.values.toList()
        val removed = previous.filterKeys { it !in current }.values.toList()
        if (addedOrChanged.isNotEmpty()) upsertIndex(addedOrChanged)
        if (removed.isNotEmpty()) deleteIndex(removed)
    }

    @Query("SELECT * FROM video_folders ORDER BY uri")
    abstract suspend fun folders(): List<VideoFolder>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addFolder(folder: VideoFolder)

    @Query("DELETE FROM video_activity WHERE uri = :uri")
    abstract suspend fun forget(uri: String)

    @Transaction
    open suspend fun relocate(oldUri: String, new: Clip) {
        val old = activity(oldUri) ?: return
        val other = if (oldUri != new.uri) activity(new.uri) else null
        val latest = if (other != null && other.playedAt > old.playedAt) other else old
        putActivity(latest.copy(uri = new.uri, title = new.title, folder = new.folder,
            favoriteAt = maxOf(old.favoriteAt, other?.favoriteAt ?: 0)))
        if (oldUri != new.uri) forget(oldUri)
    }

    @Transaction
    open suspend fun clearProgress(uri: String) {
        val old = activity(uri) ?: return
        putActivity(old.copy(playedAt = 0, position = 0))
        pruneActivity(uri)
    }

    @Query("SELECT * FROM video_activity")
    abstract fun observeActivity(): Flow<List<VideoActivity>>

    @Query("SELECT * FROM video_activity WHERE uri = :uri")
    abstract suspend fun activity(uri: String): VideoActivity?

    @Upsert
    abstract suspend fun putActivity(activity: VideoActivity)

    @Query("DELETE FROM video_activity WHERE uri = :uri AND playedAt = 0 AND favoriteAt = 0")
    abstract suspend fun pruneActivity(uri: String)

    @Transaction
    open suspend fun save(clip: Clip, position: Long, completed: Boolean, now: Long) {
        val row = withMetadata(clip)
        putActivity(row.copy(position = storedPosition(position, row.duration, completed), playedAt = now))
    }

    @Transaction
    open suspend fun toggleFavorite(clip: Clip, now: Long) {
        val row = withMetadata(clip)
        putActivity(row.copy(favoriteAt = if (row.favoriteAt == 0L) now else 0))
        pruneActivity(row.uri)
    }

    private suspend fun withMetadata(clip: Clip): VideoActivity {
        val existing = activity(clip.uri)
        return VideoActivity(
            uri = clip.uri,
            title = clip.title.ifBlank { existing?.title.orEmpty() },
            folder = clip.folder.ifBlank { existing?.folder.orEmpty() },
            duration = clip.duration.takeIf { it > 0 } ?: existing?.duration ?: 0,
            modified = clip.modified.takeIf { it > 0 } ?: existing?.modified ?: 0,
            position = existing?.position ?: 0,
            playedAt = existing?.playedAt ?: 0,
            favoriteAt = existing?.favoriteAt ?: 0,
        )
    }
}

@Database(entities = [IndexedVideo::class, VideoFolder::class, VideoActivity::class], version = 1)
internal abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}

internal fun storedPosition(position: Long, duration: Long, completed: Boolean): Long = when {
    completed || position <= 0 -> 0
    duration > 0 -> position.coerceAtMost(duration)
    else -> position
}
