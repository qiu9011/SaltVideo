package com.salt.video

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class VideoApp : Application(), SingletonImageLoader.Factory {
    // Services and view models take this instance instead of naming the global.
    val options: OptionsStore get() = Prefs
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Library.init(this)
    }
    override fun newImageLoader(context: Context) = ImageLoader.Builder(context)
        .components { add(VideoFrameDecoder.Factory()) }.build()
}

data class Options(
    val hardware: Boolean = true,
    val pitch: Boolean = true,
    val continuous: Boolean = true,
    val resume: Boolean = true,
    val background: Boolean = false,
    val quality: Boolean = false,
    val hdr: Boolean = true,
    val theme: String = "system",
    val studio: Boolean = true,
    val wallpaper: String = "",
    val blur: Int = 12,
    val sort: String = "Modified",
    val folderSort: String = "Title",
    val preferMpv: Boolean = false,
    val softwareFallback: Boolean = true
)

interface OptionsStore {
    val state: StateFlow<Options>
    suspend fun awaitReady()
    fun change(edit: (Options) -> Options)
}

private val Context.store by preferencesDataStore("playback")
object Prefs : OptionsStore {
    private val initialized = CompletableDeferred<Unit>()
    override suspend fun awaitReady() = initialized.await()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val options = MutableStateFlow(Options())
    override val state = options.asStateFlow()
    private val writes = kotlinx.coroutines.channels.Channel<(Options) -> Options>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val keys = listOf("hardware","pitch","continuous","resume","background","quality","hdr")
        .map(::booleanPreferencesKey)

    private val mpvKey = booleanPreferencesKey("preferMpvDecoder")
    private val fallbackKey = booleanPreferencesKey("ffmpegFallback")
    private val themeKey = stringPreferencesKey("theme")
    private val studioKey = booleanPreferencesKey("studio")
    private val wallpaperKey = stringPreferencesKey("wallpaper")
    private val blurKey = intPreferencesKey("blur")
    private val sortKey = stringPreferencesKey("sort")
    private val folderKey = stringPreferencesKey("folderSort")

    fun init(context: Context) {
        val store = context.applicationContext.store
        scope.launch {
            val data = store.data.catch { error ->
                if (error is java.io.IOException) emit(emptyPreferences()) else throw error
            }.first()
            fun read(i: Int) = data[keys[i]] ?: (i != 4 && i != 5)
            options.value = Options(read(0),read(1),read(2),read(3),read(4),read(5),read(6),
                data[themeKey] ?: "system", data[studioKey] ?: true, data[wallpaperKey].orEmpty(),
                (data[blurKey] ?: 12).coerceIn(0,40), data[sortKey] ?: "Modified", data[folderKey] ?: "Title",
                preferMpv = data[mpvKey] ?: false, softwareFallback = data[fallbackKey] ?: true)
            initialized.complete(Unit)
            // Serialize edits after the initial read so rapid switches cannot restore stale values.
            for (change in writes) {
                val next = change(options.value)
                options.value = next
                try {
                    store.edit { dest -> with(next) {
                        dest[mpvKey] = preferMpv
                        dest[fallbackKey] = softwareFallback
                        dest[themeKey] = theme
                        dest[studioKey] = studio
                        dest[wallpaperKey] = wallpaper
                        dest[blurKey] = blur
                        dest[sortKey] = sort
                        dest[folderKey] = folderSort
                        listOf(hardware,pitch,continuous,resume,background,quality,hdr)
                            .forEachIndexed { index, value -> dest[keys[index]] = value }
                    } }
                } catch (_: java.io.IOException) {
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(context, "本次设置未能持久保存", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    override fun change(edit: (Options) -> Options) {
        writes.trySend(edit)
    }
}
