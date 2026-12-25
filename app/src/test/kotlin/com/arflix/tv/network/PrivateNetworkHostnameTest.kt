package com.arflix.tv.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateNetworkHostnameTest {

    @Test
    fun tailnetAndLanNamesUseTheDeviceResolver() {
        assertTrue(isPrivateNetworkHostname("media.tail1234.ts.net"))
        assertTrue(isPrivateNetworkHostname("MEDIA.TAIL1234.TS.NET."))
        assertTrue(isPrivateNetworkHostname("media"))
        assertTrue(isPrivateNetworkHostname("nas.local"))
        assertTrue(isPrivateNetworkHostname("router.lan"))
        assertTrue(isPrivateNetworkHostname("box.home.arpa"))
    }

    @Test
    fun publicNamesKeepTheSelectedProvider() {
        assertFalse(isPrivateNetworkHostname("api.themoviedb.org"))
        assertFalse(isPrivateNetworkHostname("auth.arvio.tv"))
        assertFalse(isPrivateNetworkHostname("notts.net"))
        assertFalse(isPrivateNetworkHostname(""))
    }
}
