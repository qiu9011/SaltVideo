package com.salt.video

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.RoomRawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

internal data class IndexedVideo(
    val source: String,
    val uri: String,
    val title: String,
    val folder: String,
    val duration: Long,
    val modified: Long,
    val bytes: Long = 0,
) {
    fun clip() = Clip(uri, title, folder, duration, modified, bytes)
}

// Everything SQLite needs to sort and search like the app does. The folded columns are
// only filled when SQLite's own ASCII lower() would give a different text.
internal class OrderKeys(
    val nameKey: ByteArray,
    val folderKey: ByteArray,
    val formatKey: ByteArray,
    val foldedTitle: String?,
    val foldedFolder: String?,
)

// The id outlives rescans and AUTOINCREMENT never reuses it, so a list of ids can be read
// page by page without a deleted row turning into another file.
@Entity(tableName = "library_rows", indices = [
    Index(value = ["uri", "source"], unique = true), Index(value = ["folder", "source", "modified", "bytes"])])
internal class LibraryRow(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val source: String,
    val uri: String,
    val title: String,
    val folder: String,
    val duration: Long,
    val modified: Long,
    val bytes: Long,
    @Embedded val keys: OrderKeys,
)

internal class RowKeys(val id: Long, @Embedded val keys: OrderKeys)
internal class RowName(val id: Long, val title: String, val folder: String)
internal class RowId(val id: Long, val uri: String)
internal class CatalogRow(val id: Long, val uri: String, val title: String, val folder: String,
    val duration: Long, val modified: Long, val bytes: Long) {
    fun clip() = Clip(uri, title, folder, duration, modified, bytes)
}

@Entity(tableName = "order_version")
internal data class OrderVersion(@PrimaryKey val id: Int, val version: String)

internal class OrderKeyMaker {
    private val names = NaturalNameKeys()
    private val folders = HashMap<String, ByteArray>()

    fun keys(title: String, folder: String) = OrderKeys(names.key(title),
        folders.getOrPut(folder) { names.key(folder) }, formatKey(title), folded(title), folded(folder))
}

internal fun folded(text: String): String? = foldCase(text).takeIf { folded ->
    text.indices.any { folded[it] != if (text[it] in 'A'..'Z') text[it] + 32 else text[it] }
}

// Collation bytes and case tables may change with a system update. Raise the leading
// number when the layout of the keys themselves changes.
internal val orderVersion by lazy {
    val collator = android.icu.text.Collator.getInstance(java.util.Locale.SIMPLIFIED_CHINESE)
    listOf(1, android.icu.util.VersionInfo.ICU_VERSION, collator.version, collator.ucaVersion).joinToString("/")
}

@Entity(tableName = "media_checkpoints")
internal data class MediaCheckpoint(
    @PrimaryKey val source: String,
    val version: String,
    val generation: Long,
)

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
    @Query("SELECT source,uri,title,folder,duration,modified,bytes FROM library_rows WHERE source = :source")
    abstract suspend fun indexed(source: String): List<IndexedVideo>

    @Query("""SELECT source,uri,title,folder,duration,modified,bytes FROM library_rows
        WHERE source = :source AND uri IN (:uris)""")
    abstract suspend fun indexed(source: String, uris: List<String>): List<IndexedVideo>

    // -1 marks an address that does not belong to this volume.
    @Query("""SELECT CASE WHEN uri = :prefix || CAST(substr(uri, length(:prefix) + 1) AS INTEGER)
        THEN CAST(substr(uri, length(:prefix) + 1) AS INTEGER) ELSE -1 END
        FROM library_rows WHERE source = :source""")
    abstract suspend fun mediaIds(source: String, prefix: String): LongArray

    @Query("SELECT id,uri,title,folder,duration,modified,bytes FROM library_rows WHERE id IN (:ids)")
    abstract suspend fun page(ids: LongArray): List<CatalogRow>

    @RawQuery abstract suspend fun ids(query: RoomRawQuery): LongArray
    @RawQuery abstract suspend fun texts(query: RoomRawQuery): List<String>
    @RawQuery abstract suspend fun folderStats(query: RoomRawQuery): List<FolderStat>

    @Query("""SELECT source,uri,title,folder,duration,modified,bytes FROM library_rows
        WHERE uri = :uri LIMIT 1""")
    abstract suspend fun metadata(uri: String): IndexedVideo?

    @Query("SELECT DISTINCT source FROM library_rows UNION SELECT source FROM media_checkpoints")
    abstract suspend fun sources(): List<String>

    @Query("SELECT * FROM media_checkpoints")
    abstract suspend fun checkpoints(): List<MediaCheckpoint>

    @Upsert
    abstract suspend fun putCheckpoint(checkpoint: MediaCheckpoint)

    @Query("DELETE FROM media_checkpoints WHERE source = :source")
    abstract suspend fun clearCheckpoint(source: String)

    @Query("DELETE FROM library_rows WHERE source = :source")
    abstract suspend fun clearSource(source: String)

    @Query("SELECT id,uri FROM library_rows WHERE source = :source AND uri IN (:uris)")
    protected abstract suspend fun rowIds(source: String, uris: List<String>): List<RowId>
    @Insert protected abstract suspend fun insertRows(rows: List<LibraryRow>)
    @Update protected abstract suspend fun updateRows(rows: List<LibraryRow>)

    @Transaction open suspend fun upsertIndex(rows: List<IndexedVideo>) = store(rows)

    // Existing rows keep their id. Keys are made in small groups: a first scan may bring
    // tens of thousands of rows.
    private suspend fun store(rows: List<IndexedVideo>) {
        val maker = OrderKeyMaker()
        for ((source, all) in rows.groupBy(IndexedVideo::source)) for (part in all.chunked(RowBatch)) {
            val group = part.associateBy(IndexedVideo::uri)
            val ids = rowIds(source, group.keys.toList()).associate { it.uri to it.id }
            val (old, new) = group.values.map {
                LibraryRow(ids[it.uri] ?: 0, source, it.uri, it.title, it.folder, it.duration, it.modified, it.bytes,
                    maker.keys(it.title, it.folder))
            }.partition { it.id != 0L }
            if (old.isNotEmpty()) updateRows(old)
            if (new.isNotEmpty()) insertRows(new)
        }
    }

    @Query("DELETE FROM library_rows WHERE source = :source AND uri IN (:uris)")
    protected abstract suspend fun deleteRows(source: String, uris: List<String>)

    @Query("SELECT version FROM order_version WHERE id = 0")
    abstract suspend fun savedOrder(): String?
    @Upsert protected abstract suspend fun putOrder(version: OrderVersion)
    @Query("SELECT id,title,folder FROM library_rows WHERE id > :after ORDER BY id LIMIT :count")
    protected abstract suspend fun namesAfter(after: Long, count: Int): List<RowName>
    @Update(entity = LibraryRow::class) protected abstract suspend fun updateKeys(rows: List<RowKeys>)

    // Call before publishing a catalog. Rows from an older database have empty keys, and
    // keys from another collation version would sort wrongly. All or nothing, so a killed
    // process simply starts again.
    suspend fun ensureOrder(version: String) { if (savedOrder() != version) rebuildOrder(version) }

    @Transaction
    protected open suspend fun rebuildOrder(version: String) {
        val maker = OrderKeyMaker()
        var last = 0L
        while (true) {
            val rows = namesAfter(last, RowBatch)
            if (rows.isEmpty()) break
            updateKeys(rows.map { RowKeys(it.id, maker.keys(it.title, it.folder)) })
            last = rows.last().id
        }
        putOrder(OrderVersion(0, version))
    }

    // A process death must never advance the watermark before its changes are committed.
    @Transaction
    open suspend fun updateIndex(updates: List<SourceUpdate>, inactive: Set<String>) {
        for (source in inactive) {
            clearSource(source)
            clearCheckpoint(source)
        }
        for (update in updates) {
            if (update.changed.isNotEmpty()) store(update.changed)
            for (uris in update.removed.chunked(RowBatch)) deleteRows(update.source, uris)
            if (update.checkpoint == null) clearCheckpoint(update.source)
            else putCheckpoint(update.checkpoint)
        }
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

private const val RowBatch = 400

@Database(
    entities = [LibraryRow::class, OrderVersion::class, VideoFolder::class, VideoActivity::class, MediaCheckpoint::class],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
internal abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}

// Only the scan index changes shape. History, favourites, positions, folders and
// checkpoints are not touched. Keys stay empty until ensureOrder() fills them: collation
// needs the platform library, and nothing is shown before that.
internal val libraryUpgradeSql = listOf(
    "CREATE TABLE IF NOT EXISTS `library_rows` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `source` TEXT NOT NULL, `uri` TEXT NOT NULL, `title` TEXT NOT NULL, `folder` TEXT NOT NULL, `duration` INTEGER NOT NULL, `modified` INTEGER NOT NULL, `bytes` INTEGER NOT NULL, `nameKey` BLOB NOT NULL, `folderKey` BLOB NOT NULL, `formatKey` BLOB NOT NULL, `foldedTitle` TEXT, `foldedFolder` TEXT)",
    "INSERT INTO `library_rows` (`source`,`uri`,`title`,`folder`,`duration`,`modified`,`bytes`,`nameKey`,`folderKey`,`formatKey`) SELECT `source`,`uri`,`title`,`folder`,`duration`,`modified`,`bytes`,x'',x'',x'' FROM `indexed_videos`",
    "DROP TABLE `indexed_videos`",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_library_rows_uri_source` ON `library_rows` (`uri`, `source`)",
    "CREATE INDEX IF NOT EXISTS `index_library_rows_folder_source_modified_bytes` ON `library_rows` (`folder`, `source`, `modified`, `bytes`)",
    "CREATE TABLE IF NOT EXISTS `order_version` (`id` INTEGER NOT NULL, `version` TEXT NOT NULL, PRIMARY KEY(`id`))",
)

internal val libraryUpgrade = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) = libraryUpgradeSql.forEach(db::execSQL)
}

internal fun storedPosition(position: Long, duration: Long, completed: Boolean): Long = when {
    completed || position <= 0 -> 0
    duration > 0 -> position.coerceAtMost(duration)
    else -> position
}
