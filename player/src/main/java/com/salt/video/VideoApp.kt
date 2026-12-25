package com.salt.video

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class VideoApp : Application(), SingletonImageLoader.Factory {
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
    val hdr: Boolean = true
)

private val Context.store by preferencesDataStore("playback")
object Prefs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val options = MutableStateFlow(Options())
    val state = options.asStateFlow()
    private lateinit var app: Context
    private val keys = listOf("hardware","pitch","continuous","resume","background","quality","hdr")
        .map(::booleanPreferencesKey)

    fun init(context: Context) {
        app = context
        scope.launch {
            app.store.data.collect { data ->
                fun read(i: Int) = data[keys[i]] ?: (i != 4 && i != 5)
                options.value = Options(read(0),read(1),read(2),read(3),read(4),read(5),read(6))
            }
        }
    }

    fun change(edit: (Options) -> Options) {
        options.update(edit)
        scope.launch {
            app.store.edit { dest ->
                with(options.value) {
                    listOf(hardware,pitch,continuous,resume,background,quality,hdr)
                        .forEachIndexed { index, value -> dest[keys[index]] = value }
                }
            }
        }
    }
}
