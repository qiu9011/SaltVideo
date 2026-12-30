package com.salt.video

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class LibraryObservationTest {
    @Test fun hiddenHistorySleepsAndAnyReturningReaderGetsTheLatestRows() = runBlocking {
        val history = MutableStateFlow(0)
        val favorites = MutableStateFlow(0)
        val rows = MutableStateFlow(1)
        var queries = 0
        val observer = launch {
            whileActivityVisible(history, favorites) {
                rows.collect { queries++; history.value = it; favorites.value = it }
            }
        }
        try {
            withTimeout(5_000) {
                val home = launch { history.collect {} }
                history.first { it == 1 }
                val panel = launch(start = CoroutineStart.UNDISPATCHED) { favorites.collect {} }
                home.cancelAndJoin()
                rows.value = 2
                favorites.first { it == 2 }
                panel.cancelAndJoin()
                rows.subscriptionCount.first { it == 0 }
                repeat(20) { rows.value = it + 3; yield() }
                assertEquals(2, queries)
                assertEquals(2, history.value)
                assertEquals(22, favorites.first { it == 22 })
                assertEquals(22, history.value)
                assertEquals(3, queries)
            }
        } finally {
            observer.cancelAndJoin()
        }
    }
}
