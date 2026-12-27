package com.salt.video

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.ext.DefaultHandler2
import java.io.InputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.SAXParserFactory

internal data class NetworkDavResource(
    val href: String,
    val directory: Boolean,
    val size: Long,
    val modified: Long
)

internal fun readNetworkDavListing(input: InputStream): List<NetworkDavResource> {
    val listing = WebDavListing()
    val reader = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
    }.newSAXParser().xmlReader
    try {
        reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
        reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", listing)
        reader.contentHandler = listing
        reader.errorHandler = listing
        reader.entityResolver = listing
        reader.parse(InputSource(input))
    } catch (_: SAXException) {
        throw NetworkIssue("WebDAV 返回了无效的目录数据")
    }
    if (!listing.validRoot) throw NetworkIssue("该地址未返回 WebDAV 目录")
    return listing.resources
}

private class WebDavListing : DefaultHandler2() {
    val resources = mutableListOf<NetworkDavResource>()
    var validRoot = false
        private set

    private val path = mutableListOf<String>()
    private var value: StringBuilder? = null
    private var response: Response? = null
    private var properties: Properties? = null

    override fun startElement(namespace: String, localName: String, qualifiedName: String, attributes: Attributes) {
        if (path.size >= 64) throw SAXException("WebDAV XML nesting is too deep")
        path.add(if (namespace == "DAV:") localName else "")
        when (path) {
            MULTISTATUS -> validRoot = true
            RESPONSE -> response = Response()
            PROPSTAT -> properties = Properties()
            COLLECTION -> properties?.directory = true
            HREF, STATUS, LENGTH, MODIFIED -> value = StringBuilder()
        }
    }

    override fun characters(characters: CharArray, start: Int, length: Int) {
        value?.append(characters, start, length)
    }

    override fun endElement(namespace: String, localName: String, qualifiedName: String) {
        when (path) {
            HREF -> response?.href = takeValue()
            STATUS -> properties?.status = takeValue().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            LENGTH -> properties?.size = takeValue().toLongOrNull() ?: -1
            MODIFIED -> {
                val timestamp = takeValue()
                properties?.modified = runCatching {
                    ZonedDateTime.parse(timestamp, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                }.getOrDefault(0)
            }
            PROPSTAT -> {
                val item = properties
                if (item != null && item.status in 200..299) response?.merge(item)
                properties = null
            }
            RESPONSE -> {
                val item = response
                if (item != null && item.href.isNotEmpty() && item.hasProperties) {
                    resources += NetworkDavResource(item.href, item.directory, item.size, item.modified)
                }
                response = null
            }
        }
        path.removeAt(path.lastIndex)
    }

    override fun startDTD(name: String?, publicId: String?, systemId: String?) {
        throw SAXException("DTD declarations are disabled")
    }

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
        throw SAXException("External XML entities are disabled")
    }

    override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
        throw SAXException("External XML entities are disabled")
    }

    override fun fatalError(exception: SAXParseException) = throw exception

    private fun takeValue(): String {
        val result = value?.toString()?.trim().orEmpty()
        value = null
        return result
    }

    private class Properties {
        var status = 0
        var directory = false
        var size = -1L
        var modified = 0L
    }

    private class Response {
        var href = ""
        var directory = false
        var size = -1L
        var modified = 0L
        var hasProperties = false

        fun merge(properties: Properties) {
            hasProperties = true
            directory = directory || properties.directory
            if (properties.size >= 0) size = properties.size
            if (properties.modified != 0L) modified = properties.modified
        }
    }

    companion object {
        private val MULTISTATUS = listOf("multistatus")
        private val RESPONSE = MULTISTATUS + "response"
        private val HREF = RESPONSE + "href"
        private val PROPSTAT = RESPONSE + "propstat"
        private val STATUS = PROPSTAT + "status"
        private val PROP = PROPSTAT + "prop"
        private val LENGTH = PROP + "getcontentlength"
        private val MODIFIED = PROP + "getlastmodified"
        private val COLLECTION = PROP + listOf("resourcetype", "collection")
    }
}
