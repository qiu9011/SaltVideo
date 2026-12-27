package com.salt.video

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

// now carries no progress ticks. Only the player itself reads the clock.
data class PlayerViewState(val controller: PlaybackController? = null, val now: Now = Now())

class PlaybackViewModel(
    private val service: StateFlow<PlaybackController?>, private val options: OptionsStore
) : ViewModel() {
    private var opening: Job? = null
    private val mutable = MutableStateFlow(PlayerViewState())
    val state = mutable.asStateFlow()
    // Read from the service: a view model created a moment ago has not collected yet.
    val idle get() = service.value?.status?.value?.clip == null

    init {
        viewModelScope.launch {
            service.collectLatest { controller ->
                if (controller == null) mutable.value = PlayerViewState()
                else controller.status.collect { mutable.value = PlayerViewState(controller, it) }
            }
        }
    }

    fun pause() { service.value?.pause(true) }
    // An open request that arrives during the closing animation must survive this.
    fun stop() { service.value?.stop() }

    fun onBackground(pause: Boolean) {
        if (pause) pause() else service.value?.save()
    }

    fun open(queue: List<Clip>, index: Int, at: Long = -1L) = open(at) { queue to index }

    // The last request wins, even while an earlier one waits for its title or the service.
    fun open(at: Long = -1L, load: suspend () -> Pair<List<Clip>, Int>) {
        opening?.cancel()
        opening = viewModelScope.launch {
            val (queue, index) = load()
            options.awaitReady()
            service.filterNotNull().first().open(queue, index, at)
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                PlaybackViewModel(PlaybackService.current, (checkNotNull(this[APPLICATION_KEY]) as VideoApp).options)
            }
        }
    }
}
