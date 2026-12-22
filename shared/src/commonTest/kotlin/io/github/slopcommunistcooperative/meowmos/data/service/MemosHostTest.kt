package io.github.slopcommunistcooperative.meowmos.data.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MemosHostTest {
    @Test fun defaultsToHttpsWithoutChangingPortOrPrefix() {
        assertEquals("https://memos.example.com/", normalizeMemosHost(" memos.example.com "))
        assertEquals("https://box.local:8443/Memos/", normalizeMemosHost("box.local:8443/Memos/"))
    }

    @Test fun explicitHttpSupportsSelfHostedAddresses() {
        for (address in listOf("localhost", "nas:5230", "192.168.1.2:8080/memos", "[::1]:5230")) {
            val base = "http://$address/"
            assertEquals(base, normalizeMemosHost("HTTP://$address"))
            assertEquals(base, normalizeMemosHost(base))
        }
    }

    @Test fun rejectsAmbiguousServerAddresses() {
        for (address in listOf("", "http://", "https:///path", "https:/host", "//server", ":5230",
            "ftp://server", "user@host", "host?token", "host#fragment", "two hosts", "host:bad", "host:65536")) {
            assertNull(normalizeMemosHost(address), address)
        }
    }
}
