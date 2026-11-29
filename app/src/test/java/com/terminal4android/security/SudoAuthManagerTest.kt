package com.terminal4android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SudoAuthManagerTest {

    @Test
    fun configuresVerifiesCachesAndInvalidatesPassword() {
        var now = 1_000_000L
        val auth = SudoAuthManager(InMemoryAuthStorage()) { now }
        assertFalse(auth.isConfigured())

        auth.configure("Bishal!", "secret123")
        assertTrue(auth.isConfigured())
        assertEquals("bishal", auth.getUsername())
        assertFalse(auth.isCacheValid())

        assertEquals(SudoVerifyResult.InvalidPassword, auth.verifyPassword("wrong"))
        assertFalse(auth.isCacheValid())

        assertEquals(SudoVerifyResult.Success, auth.verifyPassword("secret123"))
        assertTrue(auth.isCacheValid())

        // Cache stays valid for 5 minutes (300s)
        now += 299_000L
        assertTrue(auth.isCacheValid())

        // Expires at 300s
        now += 2_000L
        assertFalse(auth.isCacheValid())

        // Re-verify then sudo -k invalidation
        assertEquals(SudoVerifyResult.Success, auth.verifyPassword("secret123"))
        assertTrue(auth.isCacheValid())
        auth.invalidateCache()
        assertFalse(auth.isCacheValid())
    }

    @Test
    fun locksOutAfterThreeFailedAttemptsAndChangesPassword() {
        var now = 10_000L
        val auth = SudoAuthManager(InMemoryAuthStorage()) { now }
        auth.configure("dev", "pass1234")

        assertEquals(SudoVerifyResult.InvalidPassword, auth.verifyPassword("bad1"))
        assertEquals(SudoVerifyResult.InvalidPassword, auth.verifyPassword("bad2"))
        assertEquals(SudoVerifyResult.InvalidPassword, auth.verifyPassword("bad3"))

        val locked = auth.verifyPassword("pass1234")
        assertTrue(locked is SudoVerifyResult.LockedOut)

        // After 5s lockout expires, valid password succeeds
        now += 5_100L
        assertEquals(SudoVerifyResult.Success, auth.verifyPassword("pass1234"))

        assertFalse(auth.changePassword("wrong", "newpass123"))
        assertTrue(auth.changePassword("pass1234", "newpass123"))
        assertFalse(auth.isCacheValid())
        assertEquals(SudoVerifyResult.Success, auth.verifyPassword("newpass123"))
    }
}
