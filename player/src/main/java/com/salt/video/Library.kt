package com.salt.video

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.room.Room
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class Clip(
    val uri: String,
    val title: String,
    val folder: String = "",
    val duration: Long = 0,
    val modified: Long = 0,
    val bytes: Long = 0,
)

internal fun indexClips(clips: List<Clip>) = clips.associateBy(Clip::uri)

object Library {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanRequests = Channel<Unit>(Channel.CONFLATED)
    private val writes = Channel<suspend (LibraryDao) -> Unit>(Channel.UNLIMITED)
    private val mutableVideos = MutableStateFlow<List<Clip>>(emptyList())
    @Volatile private var catalog = emptyMap<String, Clip>()
    private val mutableHistory = MutableStateFlow<List<Clip>>(emptyList())
    private val mutableFavorites = MutableStateFlow<List<Clip>>(emptyList())
    private val mutableStatus = MutableStateFlow("")
    private val mutableScanning = MutableStateFlow(false)
    private val mutablePositions = MutableStateFlow<Map<String, Long>>(emptyMap())

    val videos = mutableVideos.asStateFlow()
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
            .build().libraryDao()
        val scanner = LibraryIndex(app, dao, ::scan)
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
            var watching = false
            for (request in scanRequests) {
                if (!watching) { scanner.observeStorage(); watching = true }
                delay(200)
                // Coalesce the notifications already received during the delay.
                scanRequests.tryReceive()
                mutableScanning.value = true
                try {
                    val result = scanner.refresh()
                    catalog = indexClips(result.clips)
                    mutableVideos.value = result.clips
                    mutableStatus.value = result.status
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    catalog = emptyMap()
                    mutableVideos.value = emptyList()
                    mutableStatus.value = "无法读取视频，请重试"
                } finally {
                    mutableScanning.value = false
                }
            }
        }
        scope.launch {
            try {
                dao.observeActivity().collect { rows ->
                    val played = rows.filter { it.playedAt > 0 }
                        .sortedWith(compareByDescending<VideoActivity> { it.playedAt }.thenBy { it.uri })
                    mutableHistory.value = played.map(VideoActivity::clip)
                    mutablePositions.value = played.associate { it.uri to it.position }
                    mutableFavorites.value = rows.filter { it.favoriteAt > 0 }
                        .sortedWith(compareByDescending<VideoActivity> { it.favoriteAt }.thenBy { it.uri })
                        .map(VideoActivity::clip)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                mutableStatus.value = "无法读取播放记录"
            }
        }
    }

    fun scan() {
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
        val metadata = catalogMetadata(clip)
        writes.trySend { it.toggleFavorite(metadata, now) }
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
        val metadata = catalogMetadata(clip)
        writes.trySend { it.save(metadata, position, completed, now) }
    }

    private fun catalogMetadata(clip: Clip): Clip {
        val indexed = catalog[clip.uri] ?: return clip
        return indexed.copy(duration = clip.duration.takeIf { it > 0 } ?: indexed.duration)
    }

    private fun isContentUri(value: String): Boolean {
        val uri = Uri.parse(value)
        return uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()
    }
}

private data class LibraryScanResult(val clips: List<Clip>, val status: String)

private class LibraryIndex(
    private val context: Context,
    private val dao: LibraryDao,
    private val onChange: () -> Unit,
) {
    private val resolver = context.contentResolver
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) = this@LibraryIndex.onChange()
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

    suspend fun refresh(): LibraryScanResult {
        val access = context.videoAccess()
        val snapshots = linkedMapOf<String, List<IndexedVideo>>()
        val activeSources = mutableSetOf<String>()
        val observedUris = linkedSetOf(
            mediaCollection(MediaStore.VOLUME_EXTERNAL), mediaCollection(MediaStore.VOLUME_INTERNAL),
        )
        val volumes = MediaStore.getExternalVolumeNames(context) + MediaStore.VOLUME_INTERNAL
        var failed = false
        for (volume in volumes) {
            val source = "media:$volume"
            activeSources.add(source)
            observedUris.add(mediaCollection(volume))
            try {
                snapshots[source] = resolver.readMedia(volume)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: SecurityException) {
                snapshots[source] = emptyList()
                failed = failed || access != VideoAccess.Denied
            } catch (_: Exception) {
                failed = true
            }
        }

        val grants = resolver.persistedUriPermissions.filter { it.isReadPermission }
            .mapTo(hashSetOf()) { it.uri.toString() }
        var revoked = false
        for (folder in dao.folders()) {
            if (folder.uri !in grants) {
                revoked = true
                continue
            }
            activeSources.add(folder.uri)
            val tree = Uri.parse(folder.uri)
            try {
                snapshots[folder.uri] = resolver.readTree(tree, observedUris)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: SecurityException) {
                revoked = true
                snapshots[folder.uri] = emptyList()
            } catch (_: Exception) {
                failed = true
            }
        }
        observe(observedUris)

        val currentAccess = context.videoAccess()
        val mediaSources = activeSources.filter { it.startsWith("media:") }
        if (access != currentAccess) {
            for (source in mediaSources) {
                snapshots[source] = emptyList()
            }
            onChange()
        }
        val persistentSnapshots = snapshots.toMutableMap()
        if (currentAccess != VideoAccess.Full) {
            // Selection can expire while the process is alive, so only expose fresh MediaStore results.
            for (source in mediaSources) persistentSnapshots[source] = emptyList()
        }
        dao.updateIndex(persistentSnapshots, activeSources)
        val clips = snapshots.values.asSequence().flatten().map(IndexedVideo::clip)
            .distinctBy(Clip::uri).sortedWith(NaturalVideoOrder()).toList()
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
