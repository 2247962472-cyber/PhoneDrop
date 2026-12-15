package com.phonedrop.app

import org.junit.Assert.*
import org.junit.Test

class PairParserTest {
    @Test fun uri() {
        val p = PairParser.parseUri("phonedrop://pair?name=My%20PC&port=53318&token=abc123&ips=192.168.1.5,10.0.0.2,127.0.0.1")!!
        assertEquals("My PC", p.name); assertEquals(53318, p.port); assertEquals("abc123", p.token)
        assertEquals(listOf("192.168.1.5", "10.0.0.2", "127.0.0.1"), p.ips)
    }
    @Test fun manual() {
        val p = PairParser.parse("192.168.1.5:53318:tok")!!
        assertEquals("192.168.1.5", p.ips[0]); assertEquals("tok", p.token); assertEquals(53318, p.port)
    }
    @Test fun bad() {
        assertNull(PairParser.parse("hello")); assertNull(PairParser.parseUri("phonedrop://pair?port=1"))
    }
}
