package com.salt.video

import java.io.ByteArrayOutputStream
import java.text.Collator
import java.util.Locale

data class Clip(
    val uri: String,
    val title: String,
    val folder: String = "",
    val duration: Long = 0,
    val modified: Long = 0,
    val bytes: Long = 0,
)

fun indexClips(clips: List<Clip>) = clips.associateBy(Clip::uri)

fun compareMediaValue(x: Long, y: Long, ascending: Boolean): Int = when {
    x == y || (x <= 0 && y <= 0) -> 0
    x <= 0 -> 1
    y <= 0 -> -1
    ascending -> x.compareTo(y)
    else -> y.compareTo(x)
}

enum class HomeSort(val label: String) {
    Modified("最近修改"), Oldest("最早修改"), Title("名称升序"), Reverse("名称降序"),
    Duration("时长从长到短"), Shortest("时长从短到长"), Largest("大小从大到小"),
    Smallest("大小从小到大"), Format("文件格式"), Folder("所在文件夹"),
    Most("视频最多"), Least("视频最少")
}

fun List<Clip>.sortedForHome(sort: HomeSort): List<Clip> {
    val natural = NaturalVideoOrder()
    return sortedWith { a, b ->
        val order = when (sort) {
            HomeSort.Title -> natural.compare(a,b)
            HomeSort.Reverse -> natural.compare(b,a)
            HomeSort.Modified, HomeSort.Oldest -> compareMediaValue(a.modified,b.modified,sort == HomeSort.Oldest)
            HomeSort.Duration, HomeSort.Shortest -> compareMediaValue(a.duration,b.duration,sort == HomeSort.Shortest)
            HomeSort.Largest, HomeSort.Smallest -> compareMediaValue(a.bytes,b.bytes,sort == HomeSort.Smallest)
            HomeSort.Format -> compareFoldCase(a.title.substringAfterLast('.', ""), b.title.substringAfterLast('.', ""))
            HomeSort.Folder -> natural.compareNames(a.folder,b.folder)
            HomeSort.Most, HomeSort.Least -> compareMediaValue(a.duration,b.duration,sort == HomeSort.Least)
        }
        if (order != 0) order else natural.compare(a,b)
    }
}

fun List<Clip>.foldersBy(sort: HomeSort): List<Pair<String,Int>> {
    val grouped = groupBy { it.folder }
    return grouped.map { (name, clips) ->
        Clip(name, name.substringAfterLast('/'), name, clips.size.toLong(),
            clips.maxOf { it.modified }, clips.sumOf { it.bytes })
    }.sortedForHome(sort).map { it.uri to it.duration.toInt() }
}

private fun nameCollator() = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply {
    strength = Collator.PRIMARY
}

class NaturalVideoOrder : Comparator<Clip> {
    private val collator = nameCollator()
    // Allocate collation keys only for unequal text. Numeric runs stay in the
    // original string, including episode numbers too large for a Long.
    private val keys = HashMap<String, java.text.CollationKey>()
    private fun key(text: String) = keys.getOrPut(text) { collator.getCollationKey(text) }

    override fun compare(a: Clip, b: Clip): Int = compareNames(a.title, b.title)
        .takeIf { it != 0 } ?: compareNames(a.folder, b.folder)
        .takeIf { it != 0 } ?: a.uri.compareTo(b.uri)

    fun compareNames(left: String, right: String): Int {
        if (left == right) return 0
        var i = 0
        var j = 0
        while (i < left.length && j < right.length) {
            val digit = left[i].isDigit()
            if (digit != right[j].isDigit()) return if (digit) -1 else 1
            val a = i
            val b = j
            do { i++ } while (i < left.length && left[i].isDigit() == digit)
            do { j++ } while (j < right.length && right[j].isDigit() == digit)
            if (!digit) {
                if (i-a == j-b && left.regionMatches(a, right, b, i-a)) continue
                val cmp = key(left.substring(a, i)).compareTo(key(right.substring(b, j)))
                if (cmp != 0) return cmp
                continue
            }
            var x = a
            var y = b
            while (x < i && left[x].digitToInt() == 0) x++
            while (y < j && right[y].digitToInt() == 0) y++
            if (i-x != j-y) return (i-x).compareTo(j-y)
            while (x < i) {
                val cmp = left[x++].digitToInt() - right[y++].digitToInt()
                if (cmp != 0) return cmp
            }
            if (i-a != j-b) return (i-a).compareTo(j-b)
        }
        return (left.length - i).compareTo(right.length - j)
    }
}

// NaturalVideoOrder.compareNames as bytes: two keys compared as unsigned bytes (memcmp,
// then length, which is how SQLite orders blobs) give the sign compareNames would give.
// A name is a chain of digit and text runs, so each run is written so that it can never be
// a prefix of a different run. The collation bytes depend on the platform's Unicode data;
// stored keys must be rebuilt when that changes.
class NaturalNameKeys {
    private val collator = nameCollator()
    // Series titles repeat the same non-numeric runs. Bound both count and input length.
    private val runs = HashMap<String, ByteArray>()
    private fun textKey(value: String): ByteArray {
        runs[value]?.let { return it }
        val bytes = collator.getCollationKey(value).toByteArray()
        if (value.length <= 96) {
            if (runs.size >= 256) runs.clear()
            runs[value] = bytes
        }
        return bytes
    }

    fun key(name: String): ByteArray {
        val out = ByteArrayOutputStream(name.length * 3 + 8)
        var i = 0
        while (i < name.length) {
            val start = i
            val digit = name[i].isDigit()
            do { i++ } while (i < name.length && name[i].isDigit() == digit)
            if (digit) {
                out.write(1)
                var first = start
                while (first < i && name[first].digitToInt() == 0) first++
                out.length(i - first)
                for (x in first until i) out.write(name[x].digitToInt())
                out.length(i - start)
            } else {
                out.write(2)
                val text = textKey(name.substring(start, i))
                // ICU ends every key with a zero that carries no order.
                val end = if (text.isNotEmpty() && text.last() == 0.toByte()) text.size - 1 else text.size
                for (x in 0 until end) {
                    out.write(text[x].toInt())
                    if (text[x] == 0.toByte()) out.write(255)
                }
                out.write(0)
                out.write(1)
            }
        }
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.length(n: Int) {
        if (n < 255) write(n) else {
            write(255)
            for (shift in 24 downTo 0 step 8) write(n ushr shift)
        }
    }
}

// String.compareTo(other, ignoreCase = true) as Android implements it: one UTF-16 unit at
// a time. The JDK compares whole code points, which orders a surrogate before U+E000..U+FFFF
// differently, so spell it out to get one result everywhere and the one Android had.
fun compareFoldCase(a: String, b: String): Int {
    for (i in 0 until minOf(a.length, b.length)) {
        val x = a[i].uppercaseChar().lowercaseChar()
        val y = b[i].uppercaseChar().lowercaseChar()
        if (x != y) return x - y
    }
    return a.length - b.length
}

// Two characters match without case in String.compareTo/contains exactly when these are equal.
fun foldCase(text: String) = String(CharArray(text.length) { text[it].uppercaseChar().lowercaseChar() })

// The same order as comparing the extensions without case, one UTF-16 unit at a time.
fun formatKey(title: String): ByteArray {
    val text = foldCase(title.substringAfterLast('.', ""))
    return ByteArray(text.length * 2) { (text[it / 2].code ushr (if (it % 2 == 0) 8 else 0)).toByte() }
}
