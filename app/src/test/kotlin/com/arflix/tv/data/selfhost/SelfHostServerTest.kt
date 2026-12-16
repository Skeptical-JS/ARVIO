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
    fun `an invalid address clears the server`() {
        SelfHostServer.set("http://media:3000")
        SelfHostServer.set("ftp://media")
        assertNull(SelfHostServer.current())
    }
}
