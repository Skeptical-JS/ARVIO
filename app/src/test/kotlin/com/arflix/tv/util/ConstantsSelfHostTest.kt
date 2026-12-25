package com.arflix.tv.util

import com.arflix.tv.data.selfhost.SelfHostServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstantsSelfHostTest {

    private val server = "http://media.tailnet.ts.net:3000"

    @After
    fun reset() = SelfHostServer.set(null)

    @Test
    fun `sign-in and account sync go to the self-hosted server when one is set`() {
        SelfHostServer.set(server)

        assertTrue(Constants.USE_NETLIFY_CLOUD_SYNC)
        assertEquals("$server/api/account/auth-login", Constants.AUTH_LOGIN_URL)
        assertEquals("$server/api/account/auth-refresh", Constants.AUTH_REFRESH_URL)
        assertEquals("$server/api/account/account-sync-pull", Constants.NETLIFY_ACCOUNT_SYNC_PULL_URL)
        assertEquals("$server/api/account/account-sync-push", Constants.NETLIFY_ACCOUNT_SYNC_PUSH_URL)
        assertEquals("$server/api/account/account-sync-cursor", Constants.NETLIFY_ACCOUNT_SYNC_CURSOR_URL)
        assertEquals("$server/api/account/account-sync-delta", Constants.NETLIFY_ACCOUNT_SYNC_DELTA_URL)
    }

    @Test
    fun `every other ARVIO Cloud endpoint stays on ARVIO Cloud`() {
        SelfHostServer.set(server)
        val cloud = Constants.NETLIFY_BACKEND_URL

        assertEquals("$cloud/tmdb-proxy", Constants.TMDB_PROXY_URL)
        assertEquals("$cloud/simkl-proxy", Constants.SIMKL_PROXY_URL)
        assertEquals("$cloud/tv-auth-start", Constants.TV_AUTH_START_URL)
        assertEquals("$cloud/tv-auth-complete", Constants.TV_AUTH_COMPLETE_URL)
        assertEquals("$cloud/discord-auth-start", Constants.DISCORD_AUTH_START_URL)
        assertEquals("$cloud/auth-password-start", Constants.AUTH_PASSWORD_START_URL)
        assertEquals("$cloud/cloud-auth-email", Constants.CLOUD_AUTH_EMAIL_URL)
        assertEquals("$cloud/app-usage-event", Constants.APP_USAGE_EVENT_URL)
    }

    @Test
    fun `without a server the account endpoints are ARVIO Cloud's`() {
        val cloud = Constants.NETLIFY_BACKEND_URL

        assertEquals("$cloud/auth-login", Constants.AUTH_LOGIN_URL)
        assertEquals("$cloud/auth-refresh", Constants.AUTH_REFRESH_URL)
        assertEquals("$cloud/account-sync-pull", Constants.NETLIFY_ACCOUNT_SYNC_PULL_URL)
        assertEquals("$cloud/account-sync-push", Constants.NETLIFY_ACCOUNT_SYNC_PUSH_URL)
        assertEquals("$cloud/account-sync-cursor", Constants.NETLIFY_ACCOUNT_SYNC_CURSOR_URL)
    }
}
