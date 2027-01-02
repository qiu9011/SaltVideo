package com.salt.video

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkHistoryTest {
    @Test fun linkNoteSurvivesReplayAndCanBeCleared() {
        val link = NetworkRecord("https://example.org/movie?id=123#part")
        val named = listOf(link).withRecent(link.copy(note = "  电影  ")).withRecent(link).single()
        assertEquals("电影", named.title)
        assertEquals("https://example.org/movie", named.displayAddress)
        assertEquals(link, listOf(named).editRecord(named, named.copy(note = " "), null).single())
    }

    @Test fun renamingServerKeepsCredentialIdentityAndPin() {
        val server = NetworkRecord("smb://nas/video", NetworkProtocol.SMB, "user", "work", "sealed", true)
        val draft = server.copy(note = " 家里 ", sealedPassword = "")
        val renamed = listOf(server).editRecord(server, draft, null).single()
        assertEquals(server.copy(note = "家里"), renamed)
        assertEquals(server.identity, renamed.identity)
        assertEquals(renamed, listOf(renamed).withRecent(server).single())
    }

    @Test fun editKeepsPositionPinAndFullUrl() {
        val a = NetworkRecord("https://example.org/a", pinned = true)
        val b = NetworkRecord("https://example.org/b", pinned = true)
        val draft = NetworkRecord(" https://example.org/c?id=123#start ")
        val result = listOf(a, b).editRecord(b, draft, null)
        assertEquals(listOf(a, draft.copy(address = draft.address.trim(), pinned = true)), result)
    }

    @Test(expected = RecordEditError::class) fun editRejectsDuplicateAfterNormalization() {
        val a = NetworkRecord("https://example.org/")
        val b = NetworkRecord("https://example.org/b")
        listOf(a, b).editRecord(b, NetworkRecord("https://example.org"), null)
    }

    @Test(expected = RecordEditError::class) fun editRejectsInvalidLink() {
        val a = NetworkRecord("https://example.org/")
        listOf(a).editRecord(a, NetworkRecord("invalid"), null)
    }

    @Test fun editChangesProtocolAndClearsPasswordAndSmbDomain() {
        val a = NetworkRecord("smb://nas/media", NetworkProtocol.SMB, "user", "work", "old")
        val draft = a.copy(protocol = NetworkProtocol.WEB_DAV, address = "https://nas/media", username = " guest ")
        val result = listOf(a).editRecord(a, draft, "")
        assertEquals(listOf(NetworkRecord("https://nas/media", NetworkProtocol.WEB_DAV, "guest")), result)
    }

    @Test(expected = NetworkIssue::class) fun invalidSmbAddressCannotReplaceServer() {
        val a = NetworkRecord("smb://nas/media", NetworkProtocol.SMB)
        listOf(a).editRecord(a, a.copy(address = "smb://nas"), "")
    }

    @Test fun passwordUpdateKeepsPinWithoutDuplicatingServer() {
        val server = NetworkRecord("https://example.org/", NetworkProtocol.WEB_DAV, "user")
        val pinned = listOf(server).togglePin(server)
        val link = NetworkRecord("https://example.org/video")
        val updated = server.copy(sealedPassword = "new")
        val recent = pinned.withRecent(link).withRecent(updated)
        assertEquals(listOf(updated.copy(pinned = true), link), recent)
        assertEquals(listOf(link, updated), recent.togglePin(recent.first()).withRecent(link))
    }

    @Test fun passwordBindingDistinguishesDomainAndAccount() {
        val a = NetworkRecord("smb://nas/video", NetworkProtocol.SMB, "ab", "c")
        val b = a.copy(username = "a", domain = "bc")
        assertEquals(2, listOf(a).withRecent(b).size)
        assertEquals("", ServerPasswords.open(a))
    }
    @Test fun recentRecordMovesToFrontWithoutMergingAccountsOrLinks() {
        val link = NetworkRecord("https://example.org/media")
        val first = NetworkRecord(link.address, NetworkProtocol.WEB_DAV, "first")
        val second = first.copy(username = "second")
        val records = listOf(link, first, second).withRecent(second.copy())
        assertEquals(listOf(second, link, first), records)
    }

    @Test fun queryAndFragmentStayAvailableForPlaybackButHiddenInList() {
        val address = "https://example.org/media?id=123#part"
        val record = NetworkRecord(address)
        assertEquals("https://example.org/media", record.title)
        assertEquals(address, record.address)
    }
}
