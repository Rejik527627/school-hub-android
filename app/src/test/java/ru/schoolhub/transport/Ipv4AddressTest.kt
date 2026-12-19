package ru.schoolhub.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Ipv4AddressTest {
    @Test
    fun normalizesValidAddressAndWhitespace() {
        assertEquals("192.168.43.1", normalizeIpv4Address(" 192.168.043.001 "))
    }

    @Test
    fun rejectsOutOfRangeOctets() {
        assertNull(normalizeIpv4Address("192.168.43.256"))
    }

    @Test
    fun rejectsHostnamesAndIncompleteAddresses() {
        assertNull(normalizeIpv4Address("school-hub.local"))
        assertNull(normalizeIpv4Address("192.168.1"))
    }
}
