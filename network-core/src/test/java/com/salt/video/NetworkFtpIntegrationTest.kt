package com.salt.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedWriter
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class NetworkFtpIntegrationTest {
    @Test
    fun logsInAndUsesPassiveDataConnectionsForListingAndRestart() {
        LoopbackFtp().use { server ->
            val wrong = makeNetworkRemote(NetworkProtocol.FTP, server.address, "viewer", "wrong", "")
            assertThrows(NetworkIssue::class.java) { wrong.list(emptyList()) }

            val remote = makeNetworkRemote(NetworkProtocol.FTP, server.address, "viewer", "example", "") as MediaRemote
            val (folder, video) = remote.list(emptyList())
            assertEquals(NetworkEntry(listOf("Films"), directory = true, size = 0), folder)
            assertEquals(NetworkEntry(listOf("视频.mp4"), directory = false, size = 10), video)
            assertEquals(10L, remote.size(video))
            assertArrayEquals("456789".toByteArray(), remote.session(video, 10).use { s -> s.open(4, 9).use { it.readBytes() } })
            NetworkRangeReader(NetworkFile(remote, video), 3, 2).use { reader ->
                val buffer = ByteArray(10)
                var used = 0
                while (reader.remaining > 0) used += reader.read(buffer, used, buffer.size - used)
                assertArrayEquals("34".toByteArray(), buffer.copyOf(used))
                assertEquals(-1, reader.read(buffer, 0, buffer.size))
            }

            assertEquals(3, server.commands.count { it == "TYPE I" })
            assertEquals(3, server.commands.count { it == "PASV" })
            assertTrue("CWD /media" in server.commands)
            assertTrue("MLSD" in server.commands)
            assertTrue("REST 4" in server.commands)
            assertTrue("REST 3" in server.commands)
            assertTrue("RETR /media/视频.mp4" in server.commands)
        }
    }

    private class LoopbackFtp : Closeable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val control = ServerSocket(0, 3, loopback).apply { soTimeout = 5_000 }
        val address = "ftp://127.0.0.1:" + control.localPort + "/media"
        val commands = ConcurrentLinkedQueue<String>()
        private val worker = thread(isDaemon = true, name = "ftp-integration-test") {
            while (!control.isClosed) {
                val connection = try {
                    control.accept()
                } catch (_: java.io.IOException) {
                    break
                }
                connection.use(::serve)
            }
        }

        override fun close() {
            control.close()
            worker.join(2_000)
        }

        private fun serve(connection: Socket) {
            connection.soTimeout = 5_000
            val reader = connection.getInputStream().bufferedReader(Charsets.UTF_8)
            val writer = connection.getOutputStream().bufferedWriter(Charsets.UTF_8)
            var data: ServerSocket? = null
            var username = ""
            var signedIn = false
            var offset = 0
            writer.reply("220 Local FTP test")
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    val command = line.substringBefore(' ')
                    val argument = line.substringAfter(' ', "")
                    if (command != "PASS") commands += line
                    when (command) {
                        "FEAT" -> writer.reply("211-Features\r\n UTF8\r\n MLSD\r\n REST STREAM\r\n211 End")
                        "USER" -> {
                            username = argument
                            writer.reply("331 Password required")
                        }
                        "PASS" -> {
                            signedIn = username == "viewer" && argument == "example"
                            writer.reply(if (signedIn) "230 Signed in" else "530 Incorrect login")
                        }
                        else -> if (!signedIn) writer.reply("530 Sign in first") else when (command) {
                            "TYPE" -> writer.reply(if (argument == "I") "200 Binary mode" else "504 Unsupported mode")
                            "CWD" -> writer.reply(if (argument == "/media") "250 Directory changed" else "550 No directory")
                            "PASV" -> {
                                data?.close()
                                data = ServerSocket(0, 1, loopback).apply { soTimeout = 3_000 }
                                val port = data.localPort
                                writer.reply("227 Entering Passive Mode (127,0,0,1," + port / 256 + "," + port % 256 + ")")
                            }
                            "MLSD" -> {
                                transfer(
                                    data, writer,
                                    "type=dir;size=0; Films\r\ntype=file;size=10; 视频.mp4\r\n".toByteArray()
                                )
                                data = null
                            }
                            "REST" -> {
                                offset = argument.toInt()
                                writer.reply("350 Restart marker accepted")
                            }
                            "RETR" -> {
                                if (argument == "/media/视频.mp4") {
                                    transfer(data, writer, "0123456789".substring(offset).toByteArray())
                                    data = null
                                } else writer.reply("550 No file")
                            }
                            else -> writer.reply("502 Unsupported command")
                        }
                    }
                }
            } finally {
                data?.close()
            }
        }

        private fun transfer(data: ServerSocket?, writer: BufferedWriter, bytes: ByteArray) {
            if (data == null) {
                writer.reply("425 Enter passive mode first")
                return
            }
            writer.reply("150 Opening data connection")
            data.use { listener ->
                listener.accept().use { socket ->
                    socket.getOutputStream().write(bytes)
                }
            }
            writer.reply("226 Transfer complete")
        }

        private fun BufferedWriter.reply(line: String) {
            write(line)
            write("\r\n")
            flush()
        }
    }
}
