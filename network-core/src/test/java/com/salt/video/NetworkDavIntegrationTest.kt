package com.salt.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue

class NetworkDavIntegrationTest {
    @Test
    fun listsAuthenticatedDirectoriesAndReadsAnEncodedFileRange() {
        val requests = ConcurrentLinkedQueue<String>()
        withWebDav { exchange ->
            val path = exchange.requestURI.rawPath
            val method = exchange.requestMethod
            val depth = exchange.requestHeaders.getFirst("Depth")
            val range = exchange.requestHeaders.getFirst("Range")
            requests += listOfNotNull(method, path, depth, range).joinToString(" ")

            if (exchange.requestHeaders.getFirst("Authorization") != TEST_AUTHORIZATION) {
                exchange.responseHeaders.set("WWW-Authenticate", "Basic realm=\"local-test\"")
                exchange.sendResponseHeaders(401, -1)
            } else if (method == "PROPFIND" && depth == "1") {
                val propfind = exchange.requestBody.bufferedReader().use { it.readText() }
                if (!propfind.contains("getcontentlength") || !propfind.contains("resourcetype")) {
                    exchange.sendResponseHeaders(400, -1)
                } else {
                    when (path) {
                        "/dav/" -> exchange.sendXml(ROOT_XML)
                        "/dav/Films/" -> exchange.sendXml(FOLDER_XML)
                        else -> exchange.sendResponseHeaders(404, -1)
                    }
                }
            } else if (method == "GET" && path == "/dav/Films/clip%20one.mp4" && range == "bytes=2-5") {
                exchange.responseHeaders.set("Content-Range", "bytes 2-5/10")
                exchange.send(206, "2345")
            } else {
                exchange.sendResponseHeaders(404, -1)
            }
        }.use { fixture ->
            val unauthorized = makeNetworkRemote(NetworkProtocol.WEB_DAV, fixture.root, "viewer", "wrong", "")
            assertThrows(NetworkIssue::class.java) { unauthorized.list(emptyList()) }

            val remote = makeNetworkRemote(NetworkProtocol.WEB_DAV, fixture.root, "viewer", "example", "") as MediaRemote
            val folder = remote.list(emptyList()).single()
            assertEquals(NetworkEntry(listOf("Films"), directory = true), folder)

            val clip = remote.list(folder.path).single()
            assertEquals(
                NetworkEntry(
                    listOf("Films", "clip one.mp4"), directory = false,
                    size = 10, modified = Instant.parse("2026-02-02T09:08:07Z").toEpochMilli()
                ),
                clip
            )
            assertEquals(10L, remote.size(clip))
            NetworkRangeReader(NetworkFile(remote, clip), 2, 4).use { reader ->
                val buffer = ByteArray(8)
                var used = 0
                while (reader.remaining > 0) used += reader.read(buffer, used, buffer.size - used)
                assertArrayEquals("2345".toByteArray(), buffer.copyOf(used))
                assertEquals(-1, reader.read(buffer, 0, buffer.size))
            }
            assertEquals(
                listOf(
                    "PROPFIND /dav/ 1", "PROPFIND /dav/ 1", "PROPFIND /dav/Films/ 1",
                    "GET /dav/Films/clip%20one.mp4 bytes=2-5"
                ),
                requests.toList()
            )
        }
    }

    @Test
    fun rejectsDirectoryXmlWithADoctype() {
        val xml = """<!DOCTYPE multistatus><multistatus xmlns="DAV:"/>"""
        assertThrows(NetworkIssue::class.java) {
            readNetworkDavListing(xml.byteInputStream())
        }
    }

    private class Fixture(private val server: HttpServer) : AutoCloseable {
        val root = "http://127.0.0.1:" + server.address.port + "/dav"
        override fun close() = server.stop(0)
    }

    private fun withWebDav(handle: (HttpExchange) -> Unit): Fixture {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                handle(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
        return Fixture(server)
    }

    private fun HttpExchange.sendXml(body: String) {
        responseHeaders.set("Content-Type", "application/xml; charset=utf-8")
        send(207, body)
    }

    private fun HttpExchange.send(status: Int, body: String) {
        val data = body.toByteArray()
        sendResponseHeaders(status, data.size.toLong())
        responseBody.use { it.write(data) }
    }

    companion object {
        private const val TEST_AUTHORIZATION = "Basic dmlld2VyOmV4YW1wbGU="
        private val ROOT_XML = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
                <D:response>
                    <D:href>/dav/</D:href>
                    <D:propstat>
                        <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                        <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat>
                </D:response>
                <D:response>
                    <D:href>Films/</D:href>
                    <D:propstat>
                        <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                        <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat>
                </D:response>
                <D:response>
                    <D:href>/outside.mp4</D:href>
                    <D:propstat>
                        <D:prop><D:getcontentlength>12</D:getcontentlength></D:prop>
                        <D:status>HTTP/1.1 200 OK</D:status>
                    </D:propstat>
                </D:response>
            </D:multistatus>
        """.trimIndent()
        private val FOLDER_XML = """
            <multistatus xmlns="DAV:">
                <response>
                    <href>/dav/Films/clip%20one.mp4</href>
                    <propstat>
                        <prop>
                            <resourcetype/>
                            <getcontentlength>10</getcontentlength>
                            <getlastmodified>Mon, 2 Feb 2026 09:08:07 GMT</getlastmodified>
                        </prop>
                        <status>HTTP/1.1 200 OK</status>
                    </propstat>
                    <propstat>
                        <prop><getcontentlength>42</getcontentlength></prop>
                        <status>HTTP/1.1 404 Not Found</status>
                    </propstat>
                </response>
            </multistatus>
        """.trimIndent()
    }
}
