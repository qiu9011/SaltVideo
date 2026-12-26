package com.salt.video

import java.text.Collator
import java.util.Locale

// Baseline from 05c7a61 for differential checks and timing.
internal class OriginalVideoOrder : Comparator<Clip> {
    private val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply {
        strength = Collator.PRIMARY
    }
    private val runs = Regex("\\p{Nd}+|[^\\p{Nd}]+")

    override fun compare(a: Clip, b: Clip): Int = compareNames(a.title, b.title)
        .takeIf { it != 0 } ?: compareNames(a.folder, b.folder)
        .takeIf { it != 0 } ?: a.uri.compareTo(b.uri)

    private fun compareNames(left: String, right: String): Int {
        val a = runs.findAll(left).iterator()
        val b = runs.findAll(right).iterator()
        while (a.hasNext() && b.hasNext()) {
            val x = a.next().value
            val y = b.next().value
            val result = if (x[0].isDigit() && y[0].isDigit()) {
                compareDigits(x, y)
            } else {
                collator.compare(x, y)
            }
            if (result != 0) return result
        }
        return a.hasNext().compareTo(b.hasNext())
    }

    private fun compareDigits(left: String, right: String): Int {
        val a = left.map(Char::digitToInt).dropWhile { it == 0 }
        val b = right.map(Char::digitToInt).dropWhile { it == 0 }
        val length = a.size.compareTo(b.size)
        if (length != 0) return length
        for (index in a.indices) {
            val digit = a[index].compareTo(b[index])
            if (digit != 0) return digit
        }
        return left.length.compareTo(right.length)
    }
}
