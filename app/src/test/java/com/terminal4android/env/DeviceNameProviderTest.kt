package com.terminal4android.env

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNameProviderTest {

    @Test
    fun sanitizeHostname_variousInputs() {
        assertEquals("denali", DeviceNameProvider.sanitizeHostname("Denali"))
        assertEquals("nothing-phone-2a", DeviceNameProvider.sanitizeHostname("Nothing Phone (2a)"))
        assertEquals("a059", DeviceNameProvider.sanitizeHostname("A059"))
        assertEquals("my-phone", DeviceNameProvider.sanitizeHostname("  My_Phone!  "))
        assertEquals("denali", DeviceNameProvider.sanitizeHostname("   "))
        assertEquals("denali", DeviceNameProvider.sanitizeHostname("!!!@@#"))
    }
}
