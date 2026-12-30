package com.salt.video

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.room.Room
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// Room invalidates the entire activity query on each playback checkpoint.
internal suspend fun whileActivityVisible(vararg lists: MutableStateFlow<*>, observe: suspend () -> Unit) {
    combine(lists.map { it.subscriptionCount }) { counts -> counts.any { it > 0 } }
        .distinctUntilChanged().collectLatest { visible -> if (visible) observe() }
}

object Library {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanRequests = Channel<Unit>(Channel.CONFLATED)
    private val refreshTrees = AtomicBoolean(true)
    private val writes = Channel<suspend (LibraryDao) -> Unit>(Channel.UNLIMITED)
    private val mutableVideos = MutableStateFlow(Catalog.empty)
    private val mutableHistory = MutableStateFlow<List<Clip>>(emptyList())
    private val mutableFavorites = MutableStateFlow<List<Clip>>(emptyList())
    private val mutableStatus = MutableStateFlow("")
    private val mutableScanning = MutableStateFlow(false)
    private val mutablePositions = MutableStateFlow<Map<String, Long>>(emptyMap())

    internal val videos = mutableVideos.asStateFlow()
    val history = mutableHistory.asStateFlow()
    val favorites = mutableFavorites.asStateFlow()
    val status = mutableStatus.asStateFlow()
    val scanning = mutableScanning.asStateFlow()
    val positions = mutablePositions.asStateFlow()

    @Volatile private var appContext: Context? = null

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        val dao = Room.databaseBuilder(app, LibraryDatabase::class.java, "video-library.db")
            .addMigrations(libraryUpgrade).build().libraryDao()
        val scanner = LibraryIndex(app, dao, ::scan) { scanRequests.trySend(Unit) }
        appContext = app
        scope.launch {
            for (write in writes) {
                try {
                    write(dao)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    mutableStatus.value = "无法保存视频记录"
                }
            }
        }
        scope.launch {
            // Benchmarks may play only the explicitly supplied test URI.
            if (app.packageName.endsWith(".benchmark")) return@launch
            var watching = false
            var nextScan = 0L
            for (request in scanRequests) {
                if (!watching) { scanner.observeStorage(); watching = true }
                // Batch bursts from file copies without starving a continuously changing library.
                if (nextScan != 0L) delay(maxOf(200L, nextScan - SystemClock.elapsedRealtime()))
                nextScan = SystemClock.elapsedRealtime() + 1_000L
                // Coalesce the notifications already received during the delay.
                scanRequests.tryReceive()
                mutableScanning.value = true
                try {
                    val result = scanner.refresh(refreshTrees.getAndSet(false))
                    mutableVideos.value = result.clips
                    mutableStatus.value = result.status
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    mutableVideos.value = Catalog.empty
                    mutableStatus.value = "无法读取视频，请重试"
                } finally {
                    mutableScanning.value = false
                }
            }
        }
        scope.launch {
            try {
                whileActivityVisible(mutableHistory, mutablePositions, mutableFavorites) {
                    dao.observeActivity().collect { rows ->
                        val played = rows.filter { it.playedAt > 0 }
                            .sortedWith(compareByDescending<VideoActivity> { it.playedAt }.thenBy { it.uri })
                        mutableHistory.value = played.map(VideoActivity::clip)
                        mutablePositions.value = played.associate { it.uri to it.position }
                        mutableFavorites.value = rows.filter { it.favoriteAt > 0 }
                            .sortedWith(compareByDescending<VideoActivity> { it.favoriteAt }.thenBy { it.uri })
                            .map(VideoActivity::clip)
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                mutableStatus.value = "无法读取播放记录"
            }
        }
    }

    internal fun readFailed() { mutableStatus.value = "无法读取视频，请重试" }

    fun scan() {
        refreshTrees.set(true)
        scanRequests.trySend(Unit)
    }

    fun addTree(uri: Uri) {
        val app = appContext ?: return
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(uri)) {
            mutableStatus.value = "请选择有效的文件夹"
            return
        }
        writes.trySend { dao ->
            try {
                val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
                val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                try {
                    app.contentResolver.takePersistableUriPermission(uri, read or write)
                } catch (_: SecurityException) {
                    app.contentResolver.takePersistableUriPermission(uri, read)
                }
                dao.addFolder(VideoFolder(uri.toString()))
                scan()
            } catch (_: SecurityException) {
                mutableStatus.value = "无法保存文件夹授权，请重新选择"
            } catch (_: IllegalArgumentException) {
                mutableStatus.value = "无法打开所选文件夹"
            }
        }
    }

    internal fun relocated(old: Clip, new: Clip) {
        writes.trySend { dao ->
            try { dao.relocate(old.uri, new) } finally { scan() }
        }
    }

    internal fun forgetHistory(uri: String) {
        writes.trySend { it.clearProgress(uri) }
    }

    internal fun onFileDeleted(uri: String) {
        writes.trySend { dao ->
            dao.forget(uri)
            scan()
        }
    }

    fun favorite(clip: Clip) {
        if (appContext == null || !isContentUri(clip.uri)) return
        val now = System.currentTimeMillis()
        writes.trySend { it.toggleFavorite(it.catalogMetadata(clip), now) }
    }

    suspend fun resume(uri: String): Long {
        if (appContext == null || !isContentUri(uri)) return 0
        val result = CompletableDeferred<Long>()
        writes.send { dao ->
            try {
                result.complete(dao.activity(uri)?.position ?: 0)
            } catch (failure: CancellationException) {
                result.cancel(failure)
                throw failure
            } catch (_: Exception) {
                result.complete(0)
            }
        }
        return result.await()
    }

    fun save(clip: Clip, position: Long, completed: Boolean = false) {
        if (appContext == null || !isContentUri(clip.uri)) return
        val now = System.currentTimeMillis()
        writes.trySend { it.save(it.catalogMetadata(clip), position, completed, now) }
    }

    private suspend fun LibraryDao.catalogMetadata(clip: Clip): Clip {
        if (clip.folder.isNotEmpty() && clip.modified > 0) return clip
        val indexed = metadata(clip.uri)?.clip() ?: return clip
        return indexed.copy(duration = clip.duration.takeIf { it > 0 } ?: indexed.duration)
    }

    private fun isContentUri(value: String): Boolean {
        val uri = Uri.parse(value)
        return uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()
    }
}

private data class LibraryScanResult(val clips: Catalog, val status: String)

private class LibraryIndex(
    private val context: Context,
    private val dao: LibraryDao,
    private val onChange: () -> Unit,
    private val onMediaChange: () -> Unit,
) {
    private val resolver = context.contentResolver
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) = this@LibraryIndex.onChange()
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (uri?.authority == MediaStore.AUTHORITY && !treesWatchMedia) onMediaChange()
            else this@LibraryIndex.onChange()
        }
    }
    private val volumeObserver = object : StorageManager.StorageVolumeCallback() {
        override fun onStateChanged(volume: StorageVolume) = onChange()
    }
    private var watched = emptySet<Uri>()

    fun observeStorage() {
        observe(setOf(mediaCollection(MediaStore.VOLUME_EXTERNAL), mediaCollection(MediaStore.VOLUME_INTERNAL)))
        runCatching {
            context.getSystemService(StorageManager::class.java)
                ?.registerStorageVolumeCallback(context.mainExecutor, volumeObserver)
        }
    }

    @Volatile private var treesWatchMedia = false
    private var knownSources: Set<String>? = null
    private var lastVisible = emptyList<String>()
    // Set before the index is written and cleared once a catalog shows it, so a failure
    // in between cannot leave the previous catalog published forever.
    private var outdated = false
    private var catalog = Catalog.empty
    private var lastAccess: VideoAccess? = null
    private var treeWatches = emptySet<Uri>()

    private fun checkpoint(volume: String): MediaCheckpoint? = try {
        val version = MediaStore.getVersion(context, volume)
        val generation = MediaStore.getGeneration(context, volume)
        if (version.isNullOrBlank() || generation < 0) null
        else MediaCheckpoint("media:$volume", version, generation)
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        null // Unsupported provider. Do not trust a previous sync point.
    }

    // Null means the provider's report does not add up and everything has to be read.
    private suspend fun readDelta(volume: String, source: String, since: Long, mark: MediaCheckpoint?): SourceUpdate? {
        return try {
            val prefix = "${mediaCollection(volume)}/"
            val delta = mediaDelta(dao.mediaIds(source, prefix), resolver.readMedia(volume, since),
                resolver.mediaIds(volume)) ?: return null
            val stored = delta.changed.chunked(400).flatMapTo(HashSet()) { rows -> dao.indexed(source, rows.map { it.uri }) }
            SourceUpdate(source, delta.changed.filter { it !in stored }, delta.removed.map { prefix + it }, mark)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: SecurityException) {
            throw failure
        } catch (_: Exception) {
            null
        }
    }

    suspend fun refresh(refreshTrees: Boolean): LibraryScanResult {
        dao.ensureOrder(orderVersion)
        val access = context.videoAccess()
        val visible = linkedSetOf<String>()
        val selected = mutableListOf<String>()
        val persisted = knownSources ?: dao.sources().toSet()
        val checkpoints = dao.checkpoints().associateBy(MediaCheckpoint::source)
        val retain = mutableSetOf<String>()
        val updates = mutableListOf<SourceUpdate>()
        val observedUris = linkedSetOf(
            mediaCollection(MediaStore.VOLUME_EXTERNAL), mediaCollection(MediaStore.VOLUME_INTERNAL),
        )
        val volumes = MediaStore.getExternalVolumeNames(context) + MediaStore.VOLUME_INTERNAL
        var failed = false
        fun record(update: SourceUpdate) {
            retain.add(update.source)
            if (update.modified || update.checkpoint != checkpoints[update.source]) updates.add(update)
        }
        // SAF has no generation, so compare all metadata, including size, and write what differs.
        suspend fun record(source: String, rows: List<IndexedVideo>, mark: MediaCheckpoint? = null) {
            val old = if (source in persisted) dao.indexed(source) else emptyList()
            record(if (old == rows) SourceUpdate(source, emptyList(), emptyList(), mark)
                else sourceUpdate(source, old, rows, mark))
        }
        for (volume in volumes) {
            val source = "media:$volume"
            observedUris.add(mediaCollection(volume))
            try {
                if (access == VideoAccess.Denied) continue
                if (access != VideoAccess.Full) {
                    // Temporary selections may change without a MediaStore generation change.
                    // Without a checkpoint they are read again every time, also after a restart.
                    record(source, resolver.readMedia(volume))
                    selected.add(source)
                    continue
                }
                val before = checkpoint(volume)
                val old = checkpoints[source]
                val refresh = mediaRefresh(access, old, before)
                if (refresh == MediaRefresh.Reuse) {
                    retain.add(source)
                    visible.add(source)
                    continue
                }
                val delta = if (refresh == MediaRefresh.Delta)
                    readDelta(volume, source, checkNotNull(old).generation, before) else null
                val rows = if (delta == null) resolver.readMedia(volume) else null
                val stable = before == null || old == before || checkpoint(volume) == before
                if (delta != null) record(if (stable) delta else delta.copy(checkpoint = null))
                else record(source, checkNotNull(rows), before.takeIf { stable })
                visible.add(source)
                if (!stable) onChange()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: SecurityException) {
                failed = failed || access != VideoAccess.Denied
            } catch (_: Exception) {
                if (access == VideoAccess.Full) retain.add(source)
                failed = true
            }
        }

        val grants = resolver.persistedUriPermissions.filter { it.isReadPermission }
            .mapTo(hashSetOf()) { it.uri.toString() }
        var revoked = false
        val watch = linkedSetOf<Uri>()
        for (folder in dao.folders()) {
            if (folder.uri !in grants) {
                revoked = true
                continue
            }
            if (!refreshTrees && folder.uri in lastVisible) {
                retain.add(folder.uri)
                visible.add(folder.uri)
                watch.addAll(treeWatches)
                continue
            }
            try {
                record(folder.uri, resolver.readTree(Uri.parse(folder.uri), watch))
                visible.add(folder.uri)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: SecurityException) {
                revoked = true
            } catch (_: Exception) {
                retain.add(folder.uri)
                failed = true
            }
        }
        treeWatches = watch
        treesWatchMedia = watch.any { it.authority == MediaStore.AUTHORITY }
        observe(observedUris + watch)

        val currentAccess = context.videoAccess()
        if (access != currentAccess) {
            selected.clear()
            visible.removeAll { it.startsWith("media:") }
            retain.removeAll { it.startsWith("media:") }
            updates.removeAll { it.source.startsWith("media:") }
            onChange()
        }
        val inactive = persisted - retain
        if (updates.any(SourceUpdate::modified)) outdated = true
        if (updates.isNotEmpty() || inactive.isNotEmpty()) dao.updateIndex(updates, inactive)
        knownSources = retain
        // Folders the user added take precedence over a partial media selection.
        val shown = (visible + selected).toList()
        if (outdated || lastAccess != currentAccess || shown != lastVisible) {
            outdated = true
            catalog = Catalog.create(dao, shown)
            lastVisible = shown
            lastAccess = currentAccess
            outdated = false
        }
        val clips = catalog
        val messages = buildList {
            if (revoked) add("部分文件夹授权已失效，请重新添加")
            if (failed) add("部分位置无法读取，可重试扫描")
            when (currentAccess) {
                VideoAccess.Denied -> add("可授予视频权限或添加文件夹")
                VideoAccess.Selected -> add("系统仅允许访问所选视频")
                VideoAccess.Full -> if (clips.isEmpty() && !failed && !revoked) add("没有找到视频")
            }
        }
        return LibraryScanResult(clips, messages.joinToString("；"))
    }

    private fun observe(uris: Set<Uri>) {
        if (uris == watched) return
        if (watched.any { it !in uris }) {
            resolver.unregisterContentObserver(observer)
            watched = emptySet()
        }
        val additions = (uris - watched).filter { uri ->
            runCatching { resolver.registerContentObserver(uri, true, observer) }.isSuccess
        }
        watched = watched + additions
    }
}
