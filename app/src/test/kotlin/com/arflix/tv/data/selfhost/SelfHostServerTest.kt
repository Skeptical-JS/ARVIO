package com.arflix.tv.data.selfhost

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfHostServerTest {

    @After
    fun reset() = SelfHostServer.set(null)

    @Test
    fun `adds http to a bare host and port`() {
        assertEquals("http://media.tailnet.ts.net:3000", SelfHostServer.normalize("media.tailnet.ts.net:3000"))
        assertEquals("http://media:3000", SelfHostServer.normalize("media:3000"))
        assertEquals("http://100.64.0.5:3000", SelfHostServer.normalize("  100.64.0.5:3000  "))
    }

    @Test
    fun `drops trailing slashes and keeps a path`() {
        assertEquals("http://media.tailnet.ts.net:3000", SelfHostServer.normalize("http://media.tailnet.ts.net:3000/"))
        assertEquals("https://arvio.example.com/some/path", SelfHostServer.normalize("https://arvio.example.com/some/path//"))
    }

    @Test
    fun `rejects what is not an http server address`() {
        assertNull(SelfHostServer.normalize(null))
        assertNull(SelfHostServer.normalize(""))
        assertNull(SelfHostServer.normalize("   "))
        assertNull(SelfHostServer.normalize("http://"))
        assertNull(SelfHostServer.normalize("ftp://media:21"))
        assertNull(SelfHostServer.normalize("file:///etc/passwd"))
        assertNull(SelfHostServer.normalize("http://media:3000/?next=1"))
        assertNull(SelfHostServer.normalize("http://media:3000/#top"))
    }

    @Test
    fun `set normalizes and the API bases follow`() {
        SelfHostServer.set("media.tailnet.ts.net:3000/")
        assertTrue(SelfHostServer.isActive)
        assertEquals("http://media.tailnet.ts.net:3000", SelfHostServer.current())
        assertEquals("http://media.tailnet.ts.net:3000/api/account", SelfHostServer.accountApiBase())
        assertEquals("http://media.tailnet.ts.net:3000/api/remote", SelfHostServer.remoteApiBase())

        SelfHostServer.set(null)
        assertFalse(SelfHostServer.isActive)
        assertNull(SelfHostServer.accountApiBase())
    }

    @Test
    fun `a password goes only over https or a private network`() {
        listOf(
            "https://media.tailnet.ts.net", "https://arvio.example.com:8443/path",
            "http://media.tailnet.ts.net:3000", "http://media:3000", "http://nas.local:3000",
            "http://100.64.0.5:3000", "http://192.168.1.4:3000", "http://10.0.0.2", "http://172.16.0.1",
            "http://127.0.0.1:3000", "http://[::1]:3000", "http://[fd7a:115c:a1e0::1]:3000"
        ).forEach { assertTrue(it, SelfHostServer.canSendPasswordTo(it)) }
        listOf(
            "http://arvio.example.com", "http://8.8.8.8:3000", "http://100.128.0.1", "http://172.32.0.1",
            "http://192.169.1.1", "http://ts.net.example.com", "http://10.0.0.2.example.com", "http://[2001:db8::1]:3000"
        ).forEach { assertFalse(it, SelfHostServer.canSendPasswordTo(it)) }
    }

    @Test
    fun `an invalid address clears the server`() {
        SelfHostServer.set("http://media:3000")
        SelfHostServer.set("ftp://media")
        assertNull(SelfHostServer.current())
    }
}
