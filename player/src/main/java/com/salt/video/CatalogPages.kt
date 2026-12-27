package com.salt.video

import androidx.compose.runtime.mutableIntStateOf
import androidx.room.RoomRawQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PageSize = 64

// The immutable id sequence is also the identity of a queue. A scan can remove a row
// between page loads, so never use the position of a different item as a fallback.
// Clips that have no row (search results known only from history) follow the ids.
internal class ClipPages(
    private val ids: LongArray,
    private val extras: List<Clip> = emptyList(),
    private val fetch: suspend (LongArray) -> Map<Long, Clip> = { emptyMap() },
) {
    private val pages = LinkedHashMap<Int, List<Clip?>>(8, .75f, true)
    private val lock = Mutex()
    val size get() = ids.size + extras.size
    val cachedPages get() = pages.size
    fun isEmpty() = size == 0

    // Stable across rescans, so the grid keeps its scroll position.
    fun key(index: Int): Any = if (index < ids.size) ids[index] else "clip:${extras[index - ids.size].uri}"

    private suspend fun read(number: Int): List<Clip?> {
        val start = number * PageSize
        val end = minOf(size, start + PageSize)
        val group = if (start < ids.size) ids.copyOfRange(start, minOf(end, ids.size)) else LongArray(0)
        val rows = if (group.isEmpty()) emptyMap() else fetch(group)
        return List(end - start) { if (it < group.size) rows[group[it]] else extras[start + it - ids.size] }
    }
    private suspend fun page(number: Int): List<Clip?> = lock.withLock {
        pages[number] ?: read(number).also {
            pages[number] = it
            if (pages.size > 6) pages.remove(pages.keys.first())
        }
    }
    suspend fun item(index: Int): Clip? = page(index / PageSize)[index % PageSize]

    // Revalidate only the clicked page. get() prefetches neighbours off the critical path.
    suspend fun queue(index: Int): List<Clip> =
        if (ids.isEmpty()) extras else ClipQueue(size, ::read).also { it.await(index) }

    companion object {
        val empty = ClipPages(LongArray(0))
    }
}

// What the player gets. get() never waits: it returns what is in memory and has the
// neighbouring pages read in the background, so the next and previous item are ready long
// before they are needed. Pages are never dropped, because the item being played must not
// disappear while someone scrolls through the queue. An item that is not available has an
// empty uri; the player reports that as an error and can never open another file instead.
internal class ClipQueue(
    override val size: Int,
    private val scope: CoroutineScope = background,
    private val read: suspend (Int) -> List<Clip?>,
) : AbstractList<Clip>() {
    constructor(size: Int, read: suspend (Int) -> List<Clip?>) : this(size, background, read)

    private val pages = HashMap<Int, List<Clip?>>()
    private val pending = HashSet<Int>()
    private val arrivals = mutableIntStateOf(0) // Lets a visible queue redraw its placeholders.
    val loadedPages get() = synchronized(pages) { pages.size }

    private fun around(index: Int) = (index / PageSize).let {
        (it - 1).coerceAtLeast(0)..(it + 1).coerceAtMost((size - 1) / PageSize)
    }
    // The first read of a page wins. A clip someone may already be playing is never replaced.
    private fun store(number: Int, rows: List<Clip?>) = synchronized(pages) {
        val added = pages.putIfAbsent(number, rows) == null
        if (added) arrivals.intValue++
        added
    }

    suspend fun load(index: Int) {
        for (number in around(index)) if (synchronized(pages) { number !in pages }) store(number, read(number))
    }

    // For callers on the main thread that must open an item right away: waits until that
    // item is really in memory. Null when the row has been removed.
    suspend fun await(index: Int): Clip? {
        if (index !in 0..<size) return null
        val number = index / PageSize
        // A neighbour may be slow or unavailable. Only the requested page gates playback.
        if (synchronized(pages) { number !in pages }) store(number, read(number))
        return synchronized(pages) { pages[number] }?.get(index % PageSize)?.takeIf { it.uri.isNotEmpty() }
    }

    override fun get(index: Int): Clip {
        if (index !in 0..<size) throw IndexOutOfBoundsException("$index of $size")
        val number = index / PageSize
        val missing = synchronized(pages) { around(index).filter { it !in pages && pending.add(it) } }
        for (page in missing) scope.launch {
            try { store(page, read(page)) } catch (failure: CancellationException) { throw failure }
            catch (_: Exception) { } // Asked for again on the next access.
            finally { synchronized(pages) { pending.remove(page) } }
        }
        val rows = synchronized(pages) { pages[number] } ?: run {
            // Read the state before looking again, or an arrival in between would be missed.
            arrivals.intValue
            synchronized(pages) { pages[number] }
        } ?: return loading
        return rows[index % PageSize] ?: removed
    }

    // Now is compared on every progress update. Never walk (and so load) the whole list.
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
    override fun toString() = "ClipQueue($size)"

    companion object {
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val loading = Clip("", "正在读取")
        private val removed = Clip("", "视频已移除")
    }
}

internal data class FolderStat(val folder: String, val total: Long, val modified: Long, val bytes: Long)

private fun List<FolderStat>.sortedFolders(sort: HomeSort) = map {
    Clip(it.folder, it.folder.substringAfterLast('/'), it.folder, it.total, it.modified, it.bytes)
}.sortedForHome(sort).map { it.uri to it.duration.toInt() }

internal class CatalogText(val sql: String, val args: List<String>) {
    fun query() = RoomRawQuery(sql) { statement -> args.forEachIndexed { i, text -> statement.bindText(i + 1, text) } }
}

// Sources are given by priority: when several list the same uri, the first one owns it.
// The extra check only runs when such rows exist, which providers normally never produce.
internal class CatalogSql(private val sources: List<String>, private val shared: Boolean) {
    private val listed = sources.indices.joinToString(",", "source IN (", ")") { "?${it + 1}" }
    // SQLite would otherwise walk the whole uri index for a source condition, or sort
    // through a secondary index, instead of one scan of the rows in the order they were read.
    private val scanned = sources.indices.joinToString(",", "+v.source IN (", ")") { "?${it + 1}" }
    private fun rank(table: String) =
        sources.indices.joinToString(" ", "CASE $table.source ", " END") { "WHEN ?${it + 1} THEN $it" }
    private val owned = scanned + if (!shared || sources.size < 2) "" else
        " AND NOT EXISTS (SELECT 1 FROM library_rows o WHERE o.uri = v.uri AND ${rank("o")} < ${rank("v")})"
    private val next = "?${sources.size + 1}"
    private val natural = "v.nameKey, v.folderKey, v.uri"

    val any = CatalogText("SELECT id FROM library_rows WHERE $listed LIMIT 1", sources)
    val overlap = CatalogText(
        "SELECT MIN(id) FROM library_rows WHERE $listed GROUP BY uri HAVING COUNT(*) > 1 LIMIT 1", sources)

    // Unknown (non-positive) amounts stay last either way.
    private fun amount(column: String, ascending: Boolean) =
        if (ascending) "v.$column <= 0, max(v.$column, 0), $natural" else "max(v.$column, 0) DESC, $natural"

    fun ordered(sort: HomeSort, folder: String?) = CatalogText(
        "SELECT v.id FROM library_rows v WHERE $owned" + (if (folder == null) "" else " AND v.folder = $next") +
            " ORDER BY " + when (sort) {
                HomeSort.Title -> natural
                HomeSort.Reverse -> "v.nameKey DESC, v.folderKey DESC, v.uri DESC"
                HomeSort.Folder -> "v.folderKey, $natural"
                HomeSort.Format -> "v.formatKey, $natural"
                HomeSort.Duration, HomeSort.Shortest -> amount("duration", sort == HomeSort.Shortest)
                HomeSort.Largest, HomeSort.Smallest -> amount("bytes", sort == HomeSort.Smallest)
                else -> amount("modified", sort == HomeSort.Oldest)
            }, sources + listOfNotNull(folder))

    fun search(query: String) = CatalogText("SELECT v.id FROM library_rows v WHERE $owned AND " +
        "(instr(ifnull(v.foldedTitle, lower(v.title)), $next) > 0 OR " +
        "instr(ifnull(v.foldedFolder, lower(v.folder)), $next) > 0) ORDER BY $natural", sources + foldCase(query))

    fun known(uris: List<String>) = CatalogText("SELECT DISTINCT uri FROM library_rows WHERE $listed AND uri IN (" +
        uris.indices.joinToString(",") { "?${sources.size + it + 1}" } + ")", sources + uris)

    val folders = CatalogText("SELECT v.folder AS folder, COUNT(*) AS total, MAX(v.modified) AS modified, " +
        "SUM(v.bytes) AS bytes FROM library_rows v WHERE $owned GROUP BY v.folder", sources)
    fun destinations(source: String) =
        CatalogText("SELECT DISTINCT folder FROM library_rows WHERE source = ?1", listOf(source))
}

internal abstract class Catalog {
    abstract fun isEmpty(): Boolean
    abstract suspend fun ordered(sort: HomeSort, folder: String? = null): ClipPages
    abstract suspend fun search(query: String, extra: List<Clip>): ClipPages
    abstract suspend fun foldersBy(sort: HomeSort): List<Pair<String, Int>>
    abstract suspend fun destinations(volume: String): List<String>

    companion object {
        val empty: Catalog = MemoryCatalog(emptyMap(), emptyList())

        // Fixed clips without a database, for samples and for checking the queries below.
        @Suppress("UNUSED_PARAMETER")
        operator fun invoke(dao: LibraryDao?, sources: Map<String, String>, clips: Map<String, Clip>): Catalog =
            MemoryCatalog(sources, sources.keys.mapNotNull(clips::get))

        // visible is ordered by priority.
        suspend fun create(dao: LibraryDao, visible: Collection<String>, order: String = orderVersion): Catalog {
            dao.ensureOrder(order)
            val sources = visible.toList()
            val sql = CatalogSql(sources, false)
            if (dao.ids(sql.any.query()).isEmpty()) return empty
            val shared = sources.size > 1 && dao.ids(sql.overlap.query()).isNotEmpty()
            return StoredCatalog(dao, sources, CatalogSql(sources, shared))
        }
    }
}

private class StoredCatalog(
    private val dao: LibraryDao, private val sources: List<String>, private val sql: CatalogSql
) : Catalog() {
    // Returning to the home page shows the list it left, with its pages.
    @Volatile private var recent: Pair<HomeSort, ClipPages>? = null
    override fun isEmpty() = false

    private suspend fun load(ids: LongArray) = dao.page(ids).associate { it.id to it.clip() }

    override suspend fun ordered(sort: HomeSort, folder: String?): ClipPages {
        if (folder == null) recent?.let { (last, pages) -> if (last == sort) return pages }
        val pages = ClipPages(dao.ids(sql.ordered(sort, folder).query()), fetch = ::load)
        if (folder == null) recent = sort to pages
        return pages
    }

    override suspend fun search(query: String, extra: List<Clip>): ClipPages = withContext(Dispatchers.Default) {
        val ids = dao.ids(sql.search(query).query())
        val other = extra.distinctBy(Clip::uri).filter { it.title.contains(query, true) || it.folder.contains(query, true) }
        val known = other.chunked(400).flatMapTo(HashSet()) { dao.texts(sql.known(it.map(Clip::uri)).query()) }
        ClipPages(ids, other.filter { it.uri !in known }, ::load)
    }

    override suspend fun foldersBy(sort: HomeSort) = dao.folderStats(sql.folders.query()).sortedFolders(sort)

    override suspend fun destinations(volume: String): List<String> {
        val source = "media:$volume"
        return if (source in sources) dao.texts(sql.destinations(source).query()) else emptyList()
    }
}

private class MemoryCatalog(private val sources: Map<String, String>, private val clips: List<Clip>) : Catalog() {
    override fun isEmpty() = clips.isEmpty()
    private suspend fun pages(make: () -> List<Clip>) = withContext(Dispatchers.Default) { ClipPages(LongArray(0), make()) }

    override suspend fun ordered(sort: HomeSort, folder: String?) = pages {
        clips.filter { folder == null || it.folder == folder }.sortedForHome(sort)
    }
    override suspend fun search(query: String, extra: List<Clip>) = pages {
        fun List<Clip>.found() = filter { it.title.contains(query, true) || it.folder.contains(query, true) }
        clips.found().sortedWith(NaturalVideoOrder()) + extra.distinctBy(Clip::uri).filter { it.uri !in sources }.found()
    }
    override suspend fun foldersBy(sort: HomeSort) = withContext(Dispatchers.Default) { clips.foldersBy(sort) }
    override suspend fun destinations(volume: String) =
        clips.filter { sources[it.uri] == "media:$volume" }.map(Clip::folder).distinct()
}

internal suspend fun <T> catalogRead(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (failure: CancellationException) {
    throw failure
} catch (_: Exception) {
    Library.readFailed()
    fallback
}
