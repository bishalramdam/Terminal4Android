package com.terminal4android.distro

enum class DistroType(
    val id: String,
    val displayName: String,
    val releaseInfo: String,
    val libc: String,
    val pkgManager: String,
    val defaultShell: String,
    val defaultPort: Int,
    val description: String,
    val isLightweight: Boolean,
    val bundledAsset: String?,
    val downloadUrl: String?
) {
    ALPINE(
        id = "alpine",
        displayName = "Alpine Linux",
        releaseInfo = "v3.21 · musl",
        libc = "musl libc",
        pkgManager = "apk",
        defaultShell = "/bin/sh",
        defaultPort = 8022,
        description = "Ultra-lightweight (~3.8 MB), fast boot, minimal RAM. Ideal for shell scripts, lightweight servers, and quick commands.",
        isLightweight = true,
        bundledAsset = "bootstrap/alpine-minirootfs-aarch64.tgz",
        downloadUrl = null
    ),
    DEBIAN(
        id = "debian",
        displayName = "Debian Linux",
        releaseInfo = "13 (Trixie) · glibc",
        libc = "glibc (GNU C / gcc)",
        pkgManager = "apt",
        defaultShell = "/bin/bash",
        defaultPort = 8023,
        description = "Standard Linux environment with full glibc compatibility, gcc, and complete Debian package repository (apt). 100% compatible with npm, python wheels, rust, and AI tools.",
        isLightweight = false,
        bundledAsset = null,
        downloadUrl = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz"
    );

    companion object {
        fun fromId(id: String): DistroType {
            return entries.find { it.id.equals(id, ignoreCase = true) } ?: ALPINE
        }
    }
}

data class DistroStatus(
    val distro: DistroType,
    val isInstalled: Boolean,
    val sizeBytes: Long = 0L,
    val isActive: Boolean = false,
    val username: String = "user",
    val sshPort: Int = distro.defaultPort,
    val isSshRunning: Boolean = false
)
