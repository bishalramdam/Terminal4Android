package com.terminal4android.env

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SafeFsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deleteRecursivelySafe_normalDirectory_deletesAllContents() {
        val boundary = tempFolder.newFolder("sandbox")
        val target = File(boundary, "rootfs").apply { mkdirs() }
        val subDir = File(target, "usr/bin").apply { mkdirs() }
        val testFile = File(subDir, "hello.txt").apply { writeText("world") }

        assertTrue(testFile.exists())
        SafeFs.deleteRecursivelySafe(target, boundary)

        assertFalse(target.exists())
        assertTrue(boundary.exists())
    }

    @Test
    fun deleteRecursivelySafe_rejectsTargetOutsideBoundary() {
        val boundary = tempFolder.newFolder("sandbox")
        val outsideDir = tempFolder.newFolder("outside_host")
        val targetFile = File(outsideDir, "secret.txt").apply { writeText("secret") }

        try {
            SafeFs.deleteRecursivelySafe(outsideDir, boundary)
            fail("Expected SecurityException when target is outside boundary")
        } catch (_: SecurityException) {
            // Expected
        }

        assertTrue("External file must remain untouched", targetFile.exists())
    }

    @Test
    fun deleteRecursivelySafe_rejectsBoundaryRootItself() {
        val boundary = tempFolder.newFolder("sandbox")

        try {
            SafeFs.deleteRecursivelySafe(boundary, boundary)
            fail("Expected SecurityException when target is boundary itself")
        } catch (_: SecurityException) {
            // Expected
        }

        assertTrue(boundary.exists())
    }

    @Test
    fun deleteRecursivelySafe_symlinkToExternalDirectory_neverTraversesOrDeletesTarget() {
        // Mock external host storage (e.g. /sdcard/DCIM)
        val hostStorage = tempFolder.newFolder("mock_sdcard")
        val photo1 = File(hostStorage, "photo1.jpg").apply { writeText("JPEG_DATA_1") }
        val photo2 = File(hostStorage, "photo2.jpg").apply { writeText("JPEG_DATA_2") }

        // Sandbox boundary (e.g. context.filesDir)
        val sandboxBoundary = tempFolder.newFolder("mock_filesDir")
        val rootfs = File(sandboxBoundary, "rootfs").apply { mkdirs() }
        val userHome = File(rootfs, "home/user").apply { mkdirs() }

        // Create a symlink pointing to the external host storage
        val symlink = File(userHome, "storage")
        Files.createSymbolicLink(symlink.toPath(), hostStorage.toPath())
        assertTrue("Symlink must exist", Files.isSymbolicLink(symlink.toPath()))

        // Run deletion
        SafeFs.deleteRecursivelySafe(rootfs, sandboxBoundary)

        // Verify: rootfs was deleted
        assertFalse("Rootfs must be deleted", rootfs.exists())

        // CRITICAL: Host storage and all its files must be 100% intact!
        assertTrue("Host storage directory must remain completely intact", hostStorage.exists())
        assertTrue("photo1 must remain intact", photo1.exists())
        assertTrue("photo2 must remain intact", photo2.exists())
        assertEquals("JPEG_DATA_1", photo1.readText())
        assertEquals("JPEG_DATA_2", photo2.readText())
    }
}
