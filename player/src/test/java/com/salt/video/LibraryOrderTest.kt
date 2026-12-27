package com.salt.video

import java.io.File
import java.net.URLClassLoader
import java.sql.Connection
import java.sql.Driver
import java.util.Properties
import kotlin.math.sign
import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LibraryOrderTest {
    private val random = Random(20261227)
    private val pieces = listOf("第", "集", "视频", "片段", "阿姨", "A", "a", "Ab", "ß", "ı", "İ", "K", "Ａ", "é", "e\u0301", "Я",
        "あ", "ア", "한", " ", "  ", "-", "_", "!", ".", "(", "）", "\u0000", "\u0001", "\u0100", "\u200b", "\u0301", "😀", "\uE000", "\uFFFD",
        "0", "00", "1", "2", "9", "10", "007", "٣", "３", "९", "99999999999999999999", ".mp4", ".MKV")
    private fun name() = buildString { repeat(random.nextInt(7)) { append(pieces.random(random)) } }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int = java.util.Arrays.compareUnsigned(a, b).sign
    // Android compares strings without case one UTF-16 unit at a time, the JDK by code point.
    // The app runs on Android, so the expected values follow that implementation.
    private fun foldUnit(text: String) = String(CharArray(text.length) { text[it].uppercaseChar().lowercaseChar() })
    private fun compareIgnoreCase(a: String, b: String): Int {
        for (i in 0 until minOf(a.length, b.length)) {
            val x = a[i].uppercaseChar().lowercaseChar()
            val y = b[i].uppercaseChar().lowercaseChar()
            if (x != y) return x - y
        }
        return a.length - b.length
    }

    @Test fun nameKeysCompareExactlyLikeNaturalOrder() {
        val order = NaturalVideoOrder()
        val original = OriginalVideoOrder()
        val keys = NaturalNameKeys()
        var ties = 0
        fun check(a: String, b: String) {
            val expected = order.compareNames(a, b).sign
            if (expected == 0 && a != b) ties++
            assertEquals("$a | $b", expected, compareBytes(keys.key(a), keys.key(b)))
            // The first implementation let punctuation sort before a leading number. That had
            // already changed before keys existed, so compare it only where the runs line up.
            if (a.isNotEmpty() && b.isNotEmpty() && a[0].isDigit() == b[0].isDigit())
                assertEquals("$a | $b", expected, original.compare(Clip("u", a), Clip("u", b)).sign)
        }
        repeat(300_000) { check(name(), name()) }
        repeat(100_000) { // Neighbours: one edit apart.
            val a = name()
            val at = random.nextInt(a.length + 1)
            check(a, a.take(at) + pieces.random(random) + a.drop(minOf(a.length, at + random.nextInt(2))))
        }
        for (n in listOf(1, 254, 255, 256, 300)) for (m in listOf(1, 254, 255, 256, 300)) {
            check("第" + "1".repeat(n), "第" + "1".repeat(m))
            check("第" + "0".repeat(n) + "7集", "第" + "0".repeat(m) + "7集")
            check("字".repeat(n) + "1", "字".repeat(m) + "1")
        }
        assertTrue(ties > 1000)
    }

    @Test fun nameKeysCoverTheWholeBasicPlane() {
        val order = NaturalVideoOrder()
        val keys = NaturalNameKeys()
        val chars = (0..0xffff).map(Int::toChar).filterNot(Char::isSurrogate).shuffled(random)
        for (i in 1 until chars.size) {
            val a = "x${chars[i - 1]}1"
            val b = "x${chars[i]}1"
            assertEquals(order.compareNames(a, b).sign, compareBytes(keys.key(a), keys.key(b)))
        }
    }

    @Test fun formatAndSearchFoldingMatchStringComparison() {
        val chars = (0..0xffff).map(Int::toChar).filterNot(Char::isSurrogate)
        repeat(200_000) {
            fun text() = buildString { repeat(random.nextInt(4)) {
                append(if (random.nextBoolean()) "aAbBkKſsSıiİIβΒϐµμΜǅǆǄ.中".random(random) else chars.random(random)) } }
            val a = text()
            val b = text()
            val x = a.substringAfterLast('.', "")
            val y = b.substringAfterLast('.', "")
            assertEquals(x.compareTo(y, true).sign, compareIgnoreCase(x, y).sign)
            assertEquals(compareIgnoreCase(x, y).sign, compareBytes(formatKey(a), formatKey(b)))
            assertEquals("$a | $b", foldUnit(a).contains(foldUnit(b)), foldCase(a).contains(foldCase(b)))
        }
        // Supplementary letters only differ from Android's folding on the JDK.
        assertEquals(foldUnit("😀Ａ"), foldCase("😀Ａ"))
        assertNull(folded("第01集 Movie.MP4"))
        assertEquals("ａé", folded("ＡÉ"))
    }

    // The statements themselves run against a real SQLite when one is named, e.g. the
    // sqlite-jdbc jar that Room's compiler keeps in the Gradle cache. It is not a dependency.
    private fun sqlite(block: (Connection) -> Unit) {
        val jar = System.getenv("SALT_SQLITE_JAR")
        assumeTrue("SALT_SQLITE_JAR is not set", jar != null)
        URLClassLoader(arrayOf(File(jar!!).toURI().toURL()), javaClass.classLoader).use { loader ->
            val driver = loader.loadClass("org.sqlite.JDBC").getDeclaredConstructor().newInstance() as Driver
            driver.connect("jdbc:sqlite::memory:", Properties()).use(block)
        }
    }
    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql); Unit }
    private fun <T> Connection.read(sql: String, args: List<Any>, row: (java.sql.ResultSet) -> T): List<T> =
        prepareStatement(sql).use { s ->
            args.forEachIndexed { i, value -> s.setObject(i + 1, value) }
            s.executeQuery().use { r -> buildList { while (r.next()) add(row(r)) } }
        }
    private fun <T> Connection.read(text: CatalogText, row: (java.sql.ResultSet) -> T) = read(text.sql, text.args, row)

    private fun Connection.insert(rows: List<IndexedVideo>) {
        val maker = OrderKeyMaker()
        autoCommit = false
        prepareStatement("INSERT INTO library_rows(source,uri,title,folder,duration,modified,bytes," +
            "nameKey,folderKey,formatKey,foldedTitle,foldedFolder) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)").use { s ->
            for (row in rows) {
                val keys = maker.keys(row.title, row.folder)
                listOf(row.source, row.uri, row.title, row.folder, row.duration, row.modified, row.bytes, keys.nameKey,
                    keys.folderKey, keys.formatKey, keys.foldedTitle, keys.foldedFolder)
                    .forEachIndexed { i, value -> s.setObject(i + 1, value) }
                s.addBatch()
            }
            s.executeBatch()
        }
        commit()
        autoCommit = true
    }

    private fun schema(version: Int): List<String> {
        val text = File("schemas/com.salt.video.LibraryDatabase/$version.json").readText()
        fun values(key: String, from: String) = Regex("\"$key\": \"((?:[^\"\\\\]|\\\\.)*)\"").findAll(from)
            .map { it.groupValues[1].replace("\\\"", "\"") }
        return text.split("\"tableName\": \"").drop(1).flatMap { part ->
            values("createSql", part).map { it.replace("\${TABLE_NAME}", part.substringBefore('"')) }
        }
    }
    private fun Connection.objects() = read("SELECT sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%'",
        emptyList()) { it.getString(1).replace("IF NOT EXISTS ", "") }.toSet()

    @Test fun upgradeKeepsUserDataAndEndsInTheExportedSchema() = sqlite { db ->
        schema(2).forEach { db.exec(it) }
        db.exec("INSERT INTO indexed_videos VALUES('tree','u1','第2集.mp4','目录',5,6,7),('media:a','u1','第10集.mp4','',0,0,0)")
        db.exec("INSERT INTO video_activity VALUES('u1','第2集.mp4','目录',5,6,3,100,200)")
        db.exec("INSERT INTO video_folders VALUES('tree')")
        db.exec("INSERT INTO media_checkpoints VALUES('media:a','v',9)")
        val kept = listOf("video_activity", "video_folders", "media_checkpoints")
        fun contents() = kept.map { table ->
            db.read("SELECT * FROM $table", emptyList()) { r -> List(r.metaData.columnCount) { r.getObject(it + 1) } }
        }
        val before = contents()
        libraryUpgradeSql.forEach { db.exec(it) }
        assertEquals(before, contents())
        assertEquals(schema(3).map { it.replace("IF NOT EXISTS ", "") }.toSet(), db.objects())
        assertEquals(setOf("tree|u1|第2集.mp4|目录|5|6|7", "media:a|u1|第10集.mp4||0|0|0"),
            db.read("SELECT * FROM library_rows", emptyList()) { r -> (2..8).joinToString("|") { r.getString(it) } }.toSet())
    }

    @Test fun queriesMatchTheInMemoryCatalog() = sqlite { db ->
        schema(3).forEach { db.exec(it) }
        repeat(60) { round ->
            db.exec("DELETE FROM library_rows")
            val sources = listOf("media:a", "media:b", "tree'1", "hidden").shuffled(random)
            val overlapping = round % 2 == 0
            val rows = sources.flatMap { source ->
                List(random.nextInt(70)) { i ->
                    IndexedVideo(source, if (overlapping) "u${random.nextInt(90)}" else "$source/$i", name(), "目录/" + name(),
                        random.nextLong(-1, 4), random.nextLong(-1, 4), if (random.nextInt(9) == 0) Long.MAX_VALUE / 200 else random.nextLong(-1, 4))
                }.distinctBy(IndexedVideo::uri)
            }.shuffled(random)
            db.insert(rows)
            val visible = sources - "hidden"
            val byRank = rows.filter { it.source in visible }.sortedBy { visible.indexOf(it.source) }
            val owners = byRank.reversed().associate { it.uri to it.source }
            val clips = byRank.distinctBy(IndexedVideo::uri).associate { it.uri to it.clip() }
            val expected = Catalog(null, owners, clips)
            val shared = db.read(CatalogSql(visible, false).overlap) { it.getLong(1) }.isNotEmpty()
            assertEquals(byRank.size != clips.size, shared)
            val sql = CatalogSql(visible, shared)
            assertEquals(clips.isEmpty(), db.read(sql.any) { 1 }.isEmpty())
            val clip = rows.associateBy { it.source to it.uri }
            fun ids(text: CatalogText): List<Clip> = db.read(text) { it.getLong(1) }.map { id ->
                db.read("SELECT source,uri FROM library_rows WHERE id=?", listOf(id)) { it.getString(1) to it.getString(2) }.single()
                    .let { clip.getValue(it).clip() }
            }
            fun ClipPages.all() = runBlocking { List(size) { item(it) } }
            runBlocking {
                for (sort in videoOrders) for (folder in listOf(null, rows.randomOrNull(random)?.folder))
                    assertEquals(sort.name, expected.ordered(sort, folder).all(), ids(sql.ordered(sort, folder)))
                for (sort in folderOrders) assertEquals(expected.foldersBy(sort), clips.values.toList().foldersBy(sort))
                assertEquals(clips.values.groupBy(Clip::folder).mapValues { (folder, all) ->
                    FolderStat(folder, all.size.toLong(), all.maxOf(Clip::modified), all.sumOf(Clip::bytes)) }.values.toSet(),
                    db.read(sql.folders) { FolderStat(it.getString(1), it.getLong(2), it.getLong(3), it.getLong(4)) }.toSet())
                for (query in pieces.filterNot { '\u0000' in it } + listOf("录/", "k", "s", "i", "MP4", "%", "")) assertEquals(query,
                    expected.search(query, emptyList()).all(), ids(sql.search(query)))
                val some = List(20) { "u$it" }
                assertEquals(some.filter { it in clips }.toSet(), db.read(sql.known(some)) { it.getString(1) }.toSet())
            }
        }
    }

    @Test fun listingCostAtScale() = sqlite { db ->
        schema(3).forEach { db.exec(it) }
        val count = 50_000
        val rows = List(count) { i -> IndexedVideo("media:external_primary", "content://media/external_primary/video/media/${i + 1000}",
            "节目${i % 211} 第${i / 211}集 1080p.mp4", "Movies/合集${i % 97}", i * 37L % 100_000, i % 9_000 * 1000L, i * 71L % 1_000_003) }.shuffled(random)
        println("insert ms=" + measureNanoTime { db.insert(rows) } / 1_000_000)
        val sql = CatalogSql(listOf("media:external_primary"), false)
        fun time(label: String, text: CatalogText) {
            val plan = db.read("EXPLAIN QUERY PLAN " + text.sql, text.args) { it.getString("detail") }
            val times = List(5) { measureNanoTime { db.read(text) { it.getObject(1) } } / 1_000_000.0 }
            println("$label ms=${times.min()} plan=$plan")
        }
        for (sort in videoOrders) time(sort.name, sql.ordered(sort, null))
        time("folder", sql.ordered(HomeSort.Modified, "Movies/合集5"))
        time("search", sql.search("第10集"))
        time("folders", sql.folders)
        time("overlap", CatalogSql(listOf("media:external_primary", "x"), false).overlap)
        println("bytes=" + db.read("SELECT page_count*page_size FROM pragma_page_count, pragma_page_size", emptyList()) { it.getLong(1) })
        println("keys=" + db.read("SELECT avg(length(nameKey)),avg(length(folderKey)) FROM library_rows", emptyList()) { it.getString(1) + " " + it.getString(2) })
    }
}
