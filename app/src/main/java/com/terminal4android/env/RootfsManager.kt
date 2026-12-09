package com.terminal4android.env

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.terminal4android.distro.DistroType
import org.apache.commons.codec.digest.Sha2Crypt
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

data class ProotLaunchSpec(
    val command: String,
    val hostCwd: String,
    val args: Array<String>,
    val env: Array<String>
)

class RootfsManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("t4a_distro_store", Context.MODE_PRIVATE)

    val runDir: File = File(context.filesDir, "run")
    val sudoSocketFile: File = File(runDir, "sudo.sock")

    var activeDistro: DistroType
        get() {
            val id = prefs.getString("active_distro", null)
            if (id != null) return DistroType.fromId(id)
            val installed = getInstalledDistros()
            return installed.firstOrNull() ?: DistroType.ALPINE
        }
        set(value) {
            prefs.edit().putString("active_distro", value.id).apply()
        }

    fun getDistroRootDir(distro: DistroType): File = File(context.filesDir, "distros/${distro.id}/rootfs")

    fun getRootfsDir(distro: DistroType = activeDistro): File {
        val target = getDistroRootDir(distro)
        // Migration check for legacy Alpine installation
        if (distro == DistroType.ALPINE && !target.exists()) {
            val legacy = File(context.filesDir, "rootfs")
            if (legacy.exists()) {
                target.parentFile?.mkdirs()
                if (legacy.renameTo(target)) {
                    return target
                } else {
                    return legacy
                }
            }
        }
        return target
    }

    val rootfsDir: File
        get() = getRootfsDir(activeDistro)

    fun isInstalled(distro: DistroType = activeDistro): Boolean {
        val dir = getRootfsDir(distro)
        val marker = File(dir, ".t4a_rootfs_v1")
        if (!marker.exists()) {
            if (distro == DistroType.ALPINE) {
                val legacy = File(context.filesDir, "rootfs")
                if (File(legacy, ".t4a_rootfs_v1").exists()) return true
            }
            return false
        }
        val busybox = File(dir, "bin/busybox")
        val bash = File(dir, "bin/bash")
        val sh = File(dir, "bin/sh")
        return busybox.exists() || bash.exists() || sh.exists()
    }

    fun getInstalledDistros(): List<DistroType> {
        return DistroType.entries.filter { isInstalled(it) }
    }

    fun userHomeInsideRootfs(username: String): String = "/home/$username"

    fun hostUserHome(username: String, distro: DistroType = activeDistro): File =
        File(getRootfsDir(distro), "home/$username")

    fun installIfNeeded(
        username: String,
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        if (!isInstalled(activeDistro)) {
            installDistro(activeDistro, username, "", onProgress)
        }
    }

    fun installDistro(
        distro: DistroType,
        username: String,
        password: String = "",
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        val targetDir = getDistroRootDir(distro)
        targetDir.mkdirs()
        runDir.mkdirs()
        try {
            Os.chmod(runDir.absolutePath, 0b111_000_000) // 0700
        } catch (_: Exception) {}

        if (distro == DistroType.ALPINE) {
            onProgress(0.05f, "Extracting Alpine Linux aarch64 (musl)...")
            val assetPath = distro.bundledAsset ?: ASSET_MINIROOTFS
            context.assets.open(assetPath).use { rawStream ->
                val totalBytes = try {
                    context.assets.openFd(assetPath).length.coerceAtLeast(1L)
                } catch (_: Exception) {
                    4_030_000L
                }
                extractArchiveStream(rawStream, totalBytes, targetDir) { p ->
                    onProgress(0.05f + p * 0.80f, "Extracting Alpine Linux (%d%%)...".format((p * 100).toInt()))
                }
            }
        } else {
            // Debian installation
            val archiveFile = downloadDistroArchive(distro) { p, msg ->
                onProgress(p, msg)
            }
            onProgress(0.60f, "Extracting Debian Linux aarch64 (glibc / gcc)...")
            val totalBytes = archiveFile.length().coerceAtLeast(1L)
            FileInputStream(archiveFile).use { rawStream ->
                extractArchiveStream(rawStream, totalBytes, targetDir) { p ->
                    onProgress(0.60f + p * 0.30f, "Extracting Debian rootfs (%d%%)...".format((p * 100).toInt()))
                }
            }
        }

        onProgress(0.92f, "Configuring ${distro.displayName} environment & user account...")
        configureRootfs(username, distro, password)
        File(targetDir, ".t4a_rootfs_v1").writeText("ok\n")
        activeDistro = distro
        onProgress(1.0f, "${distro.displayName} initialized successfully!")
    }

    fun downloadDistroArchive(
        distro: DistroType,
        onProgress: (progress: Float, message: String) -> Unit
    ): File {
        val localCandidates = listOf(
            File(context.cacheDir, "${distro.id}-rootfs.tar.xz"),
            File(context.filesDir, "bootstrap/${distro.id}-rootfs.tar.xz"),
            File("/data/local/tmp/${distro.id}-rootfs.tar.xz")
        )
        for (cand in localCandidates) {
            if (cand.exists() && cand.length() > 20_000_000L) {
                onProgress(0.55f, "Found preloaded ${distro.displayName} archive (${cand.length() / (1024 * 1024)} MB)")
                return cand
            }
        }

        val downloadUrl = distro.downloadUrl ?: throw IllegalStateException("No download URL for ${distro.id}")
        val targetFile = File(context.cacheDir, "${distro.id}-rootfs.tar.xz")
        val tempFile = File(context.cacheDir, "${distro.id}-rootfs.tar.xz.tmp")
        if (targetFile.exists() && targetFile.length() > 30_000_000L) {
            return targetFile
        }

        onProgress(0.02f, "Connecting to download ${distro.displayName} rootfs...")
        var curUrl = downloadUrl
        var conn: HttpURLConnection? = null
        var redirects = 0
        while (redirects < 6) {
            val url = URL(curUrl)
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            val status = conn.responseCode
            if (status == HttpURLConnection.HTTP_MOVED_TEMP || status == HttpURLConnection.HTTP_MOVED_PERM || status == 307 || status == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc != null) {
                    curUrl = loc
                    redirects++
                    continue
                }
            }
            break
        }

        val finalConn = conn ?: throw IllegalStateException("Could not establish connection to $curUrl")
        val totalLen = finalConn.contentLengthLong.coerceAtLeast(1L)
        finalConn.inputStream.use { inStream ->
            FileOutputStream(tempFile).use { outStream ->
                val buf = ByteArray(65536)
                var downloaded = 0L
                while (true) {
                    val r = inStream.read(buf)
                    if (r <= 0) break
                    outStream.write(buf, 0, r)
                    downloaded += r
                    val pct = (downloaded.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f)
                    val mbDown = "%.1f".format(downloaded / (1024f * 1024f))
                    val mbTotal = "%.1f".format(totalLen / (1024f * 1024f))
                    onProgress(pct * 0.55f, "Downloading ${distro.displayName}... ($mbDown / $mbTotal MB)")
                }
            }
        }
        finalConn.disconnect()
        tempFile.renameTo(targetFile)
        return targetFile
    }

    fun resetRootfs() {
        resetDistro(activeDistro)
    }

    fun resetDistro(distro: DistroType) {
        val dir = getRootfsDir(distro)
        if (dir.exists()) SafeFs.deleteRecursivelySafe(dir, context.filesDir)
    }

    fun configureRootfs(
        username: String,
        distro: DistroType = activeDistro,
        password: String? = null
    ) {
        val rootfsDir = getRootfsDir(distro)
        runDir.mkdirs()
        File(rootfsDir, "run/t4a").mkdirs()
        File(rootfsDir, "usr/local/bin").mkdirs()
        val tmpDir = File(rootfsDir, "tmp")
        tmpDir.mkdirs()
        try {
            Os.chmod(tmpDir.absolutePath, 0b001_111_111_111) // 01777
        } catch (_: Exception) {}

        val hostname = DeviceNameProvider.getHostname(context)
        File(rootfsDir, "etc/resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        File(rootfsDir, "etc/hostname").writeText("$hostname\n")
        File(rootfsDir, "etc/hosts").writeText("127.0.0.1 localhost $hostname\n::1 localhost\n")

        val userShell = if (distro == DistroType.DEBIAN) "/bin/bash" else "/bin/sh"

        // /etc/passwd
        val passwdFile = File(rootfsDir, "etc/passwd")
        val existingPasswd = if (passwdFile.exists()) passwdFile.readLines() else listOf("root:x:0:0:root:/root:$userShell")
        val filteredPasswd = existingPasswd.filterNot { it.startsWith("$username:") || it.contains(":1000:1000:") }
        passwdFile.writeText(
            (filteredPasswd + "$username:x:1000:1000:Terminal User:/home/$username:$userShell").joinToString("\n") + "\n"
        )

        // /etc/group
        val groupFile = File(rootfsDir, "etc/group")
        val existingGroup = if (groupFile.exists()) groupFile.readLines() else listOf("root:x:0:root")
        val filteredGroup = existingGroup.filterNot { it.startsWith("$username:") || it.contains(":1000:") }
        groupFile.writeText(
            (filteredGroup + "$username:x:1000:").joinToString("\n") + "\n"
        )

        // /etc/shadow
        val shadowFile = File(rootfsDir, "etc/shadow")
        val existingShadow = if (shadowFile.exists()) shadowFile.readLines() else listOf("root:*::0:::::")
        val cryptHash = if (!password.isNullOrBlank()) {
            try {
                Sha2Crypt.sha512Crypt(password.toByteArray(Charsets.UTF_8))
            } catch (_: Exception) {
                ""
            }
        } else ""

        val shadowEntry = if (cryptHash.isNotEmpty()) {
            "$username:$cryptHash:19000:0:99999:7:::"
        } else {
            val oldEntry = existingShadow.find { it.startsWith("$username:") }
            oldEntry ?: "$username::19000:0:99999:7:::"
        }

        val filteredShadow = existingShadow.filterNot { it.startsWith("$username:") }
        shadowFile.writeText((filteredShadow + shadowEntry).joinToString("\n") + "\n")

        // Universal PATH in /etc/environment and /etc/profile.d/00-localbin.sh
        val envFile = File(rootfsDir, "etc/environment")
        envFile.writeText("PATH=/home/$username/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")

        val profileD = File(rootfsDir, "etc/profile.d")
        profileD.mkdirs()
        File(profileD, "00-localbin.sh").writeText(
            "export PATH=\"\$HOME/.local/bin:\$HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:\$PATH\"\n"
        )

        // SSH config with dedicated port (8022 for Alpine, 8023 for Debian)
        val sshDir = File(rootfsDir, "etc/ssh")
        sshDir.mkdirs()
        File(rootfsDir, "run/sshd").mkdirs()
        val sftpPath = if (distro == DistroType.DEBIAN) "/usr/lib/openssh/sftp-server" else "/usr/lib/ssh/sftp-server"
        val sshdConfig = File(sshDir, "sshd_config")
        sshdConfig.writeText(
            "Port ${distro.defaultPort}\nPasswordAuthentication yes\nPermitRootLogin yes\nPubkeyAuthentication yes\nPrintMotd no\nSetEnv PATH=/home/$username/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\nSubsystem sftp $sftpPath\n"
        )

        // Sudo proxy mount point
        val sudoMountPoint = File(rootfsDir, "usr/local/bin/sudo")
        if (!sudoMountPoint.exists()) sudoMountPoint.writeText("")
        try {
            Os.chmod(sudoMountPoint.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        // t4a-debug script
        val hexPort = "%04X".format(distro.defaultPort)
        val t4aDebugScript = File(rootfsDir, "usr/local/bin/t4a-debug")
        t4aDebugScript.writeText(
            """
            #!/bin/sh
            printf '\033[1;36m=== Terminal4Android Debug & Network Info ===\033[0m\n'
            printf '\033[1;32mDistro:\033[0m %s (%s)\n' "${distro.displayName}" "${distro.libc}"
            printf '\033[1;32mHost:\033[0m   %s | \033[1;32mArch:\033[0m %s | \033[1;32mUser:\033[0m %s\n' "${'$'}(hostname 2>/dev/null)" "${'$'}(uname -m)" "${'$'}(whoami)"
            printf '\033[1;32mIP:\033[0m     %s\n' "${'$'}(ip -4 addr show 2>/dev/null | grep -E 'inet ' | grep -v '127.0.0.1' | awk '{print ${'$'}2}' | cut -d/ -f1 | head -n 1 || echo 'Check Bug icon')"
            printf '\n\033[1;36m=== Dedicated SSH Server (Port %s) ===\033[0m\n' "${distro.defaultPort}"
            if grep -qi ":$hexPort " /proc/net/tcp 2>/dev/null || grep -qi ":$hexPort " /proc/net/tcp6 2>/dev/null || nc -z -w 1 127.0.0.1 ${distro.defaultPort} 2>/dev/null; then
                printf '\033[1;32mStatus:\033[0m  RUNNING on port %s\n' "${distro.defaultPort}"
                printf '\033[1;33mWi-Fi:\033[0m   ssh %s@<device-ip> -p %s\n' "${'$'}(whoami)" "${distro.defaultPort}"
                printf '\033[1;33mUSB:\033[0m     adb forward tcp:%s tcp:%s && ssh %s@localhost -p %s\n' "${distro.defaultPort}" "${distro.defaultPort}" "${'$'}(whoami)" "${distro.defaultPort}"
            else
                printf '\033[1;31mStatus:\033[0m  STOPPED (Start via top-bar Bug icon)\n'
            fi
            printf '\n\033[1;36m=== Scoped Storage & Sockets ===\033[0m\n'
            ls -ld ~/storage /run/t4a 2>/dev/null
            """.trimIndent() + "\n"
        )
        try {
            Os.chmod(t4aDebugScript.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        // Initialize scoped storage configuration
        com.terminal4android.storage.StorageMountManager.loadMounts(rootfsDir)

        val pythonInstallHint = if (distro == DistroType.DEBIAN) {
            "sudo apt update && sudo apt install -y python3"
        } else {
            "sudo apk add python3"
        }

        // Install t4a-storage CLI
        val t4aStorageScript = File(rootfsDir, "usr/local/bin/t4a-storage")
        t4aStorageScript.writeText(
            """
            #!/bin/sh
            if ! command -v python3 >/dev/null 2>&1; then
                printf '\033[1;33m[!]\033[0m python3 is needed for the t4a-storage CLI.\n'
                printf 'Run: %s\n' "$pythonInstallHint"
                printf 'Or manage storage mounts via the Scoped Storage UI in Settings.\n'
                exit 1
            fi
            exec python3 - "$@" <<'PYEOF'
            import sys, json, os

            config_path = "/etc/t4a/storage_mounts.json"
            if not os.path.exists(config_path):
                print("Configuration file /etc/t4a/storage_mounts.json not found.")
                sys.exit(1)

            with open(config_path, "r") as f:
                mounts = json.load(f)

            cmd = sys.argv[1].lower() if len(sys.argv) > 1 else "list"

            if cmd in ["list", "status"]:
                print("\033[1;36m=== Scoped Storage Mounts ===\033[0m")
                hdr_status = "STATUS"
                hdr_id = "ID"
                hdr_guest = "GUEST PATH"
                hdr_host = "PHONE STORAGE PATH"
                print(f"{hdr_status:<12} {hdr_id:<14} {hdr_guest:<22} {hdr_host}")
                print("-" * 75)
                for m in mounts:
                    status = "\033[1;32mENABLED \033[0m" if m.get("enabled") else "\033[1;31mDISABLED\033[0m"
                    guest = "~/{}".format(m.get("guestSubpath", ""))
                    mid = m.get("id", "")
                    host = m.get("hostPath", "")
                    print(f"{status}   {mid:<14} {guest:<22} {host}")
                print("\n\033[2mToggle via: t4a-storage enable <id> | t4a-storage disable <id>\033[0m")
            elif cmd in ["enable", "disable"]:
                if len(sys.argv) < 3:
                    print("Usage: t4a-storage enable|disable <id|all>")
                    sys.exit(1)
                target = sys.argv[2].lower()
                enable = (cmd == "enable")
                updated = False
                for m in mounts:
                    if target == "all" or m.get("id", "").lower() == target or m.get("name", "").lower() == target:
                        m["enabled"] = enable
                        updated = True
                        state = "Enabled" if enable else "Disabled"
                        name = m.get("name", "")
                        sub = m.get("guestSubpath", "")
                        print(f"\033[1;32m[✓]\033[0m {state} {name} -> ~/{sub}")
                if updated:
                    with open(config_path, "w") as f:
                        json.dump(mounts, f, indent=2)
                    print("\033[1;33m[*] Changes saved. Please open a new tab to apply mounts.\033[0m")
                else:
                    print(f"\033[1;31m[!] Mount '{target}' not found.\033[0m Run 't4a-storage list' for valid IDs.")
            elif cmd == "add":
                if len(sys.argv) < 4:
                    print("Usage: t4a-storage add <name> <phone_host_path>")
                    sys.exit(1)
                name = sys.argv[2]
                host_path = sys.argv[3]
                mid = name.lower().replace(" ", "_")
                guest_sub = f"storage/{mid}"
                mounts.append({
                    "id": mid,
                    "name": name,
                    "hostPath": host_path,
                    "guestSubpath": guest_sub,
                    "enabled": True,
                    "isPreset": False
                })
                with open(config_path, "w") as f:
                    json.dump(mounts, f, indent=2)
                print(f"\033[1;32m[✓]\033[0m Added custom mount '{name}': {host_path} -> ~/{guest_sub}")
                print("\033[1;33m[*] Please open a new tab to mount the new folder.\033[0m")
            elif cmd == "remove":
                if len(sys.argv) < 3:
                    print("Usage: t4a-storage remove <id>")
                    sys.exit(1)
                target = sys.argv[2].lower()
                orig = len(mounts)
                mounts = [m for m in mounts if m.get("id", "").lower() != target or m.get("isPreset", True)]
                if len(mounts) < orig:
                    with open(config_path, "w") as f:
                        json.dump(mounts, f, indent=2)
                    print(f"\033[1;32m[✓]\033[0m Removed custom mount '{target}'.")
                else:
                    print(f"\033[1;31m[!] Custom mount '{target}' not found (preset folders cannot be removed, only disabled).\033[0m")
            else:
                print("\033[1;36m=== Terminal4Android Storage Access Manager ===\033[0m")
                print("Commands:")
                print("  t4a-storage list               List all mounts & status")
                print("  t4a-storage enable <id|all>    Enable access to a folder (e.g. downloads, documents)")
                print("  t4a-storage disable <id|all>   Disable access to a folder")
                print("  t4a-storage add <name> <path>  Map a custom phone folder")
                print("  t4a-storage remove <id>        Remove a custom mapped folder")
            PYEOF
            """.trimIndent() + "\n"
        )
        try {
            Os.chmod(t4aStorageScript.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        // User Home directories
        val userHome = File(rootfsDir, "home/$username").apply { mkdirs() }
        File(userHome, "projects").mkdirs()
        File(userHome, "storage").mkdirs()
        File(userHome, ".local/bin").mkdirs()
        File(userHome, "bin").mkdirs()
        val rootHome = File(rootfsDir, "root").apply { mkdirs() }
        File(rootHome, "storage").mkdirs()
        File(rootHome, ".local/bin").mkdirs()
        File(rootHome, "bin").mkdirs()

        val distroLabel = if (distro == DistroType.DEBIAN) "Debian 13 (Trixie)" else "Alpine Linux"
        val pkgHint = if (distro == DistroType.DEBIAN) "sudo apt update && sudo apt install -y <pkg>" else "sudo apk update && sudo apk add <pkg>"

        val userRc = """
            # Terminal4Android shell profile for ${distro.displayName}
            export PATH="${'$'}HOME/.local/bin:${'$'}HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            export HISTSIZE=5000

            _t4a_pwd() {
                local d="${'$'}{PWD:-$(pwd)}"
                local h="${'$'}HOME"
                if [ "${'$'}d" = "${'$'}h" ]; then
                    printf '~'
                else
                    case "${'$'}d" in
                        "${'$'}h"/*) printf '~/%s' "${'$'}{d#"${'$'}h"/}" ;;
                        *) printf '%s' "${'$'}d" ;;
                    esac
                fi
            }

            if [ "$(id -u)" -eq 0 ]; then
                PS1='\[\e[1;31m\]root@'"$hostname"'\[\e[0m\] \[\e[1;33m\]$(_t4a_pwd)\[\e[0m\]\n\[\e[1;31m\]#\[\e[0m\] '
            else
                PS1='\[\e[1;37m\]'"$username"'@'"$hostname"'\[\e[0m\] \[\e[1;33m\]$(_t4a_pwd)\[\e[0m\]\n\[\e[1;32m\]❯\[\e[0m\] '
            fi

            alias ll='ls -la'
            alias la='ls -A'
            alias l='ls -CF'
            alias cls='clear'
            alias ..='cd ..'
            alias ...='cd ../..'

            sysinfo() {
                printf '\033[1;32mDistro:\033[0m %s (%s)\n' "$distroLabel" "${distro.libc}"
                printf '\033[1;32mHost:\033[0m   %s\n' "$(hostname 2>/dev/null || echo '"$hostname"')"
                printf '\033[1;32mArch:\033[0m   %s\n' "$(uname -m)"
                printf '\033[1;32mUser:\033[0m   %s (uid=%s)\n' "$(id -un)" "$(id -u)"
                printf '\033[1;32mHome:\033[0m   %s\n' "${'$'}HOME"
            }

            help() {
                printf '\033[1;32mUser scope:\033[0m run commands freely as %s\n' "$(id -un)"
                printf '\033[1;32mRoot scope:\033[0m sudo <cmd>, sudo -s, sudo -i, sudo -k\n'
                printf '\033[1;32mPackages:\033[0m   %s\n' "$pkgHint"
                printf '\033[1;32mStorage:\033[0m    t4a-storage list\n'
            }
        """.trimIndent() + "\n"

        File(userHome, ".ashrc").writeText(userRc)
        File(userHome, ".profile").writeText(
            """
            export PATH="${'$'}HOME/.local/bin:${'$'}HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            export ENV="${'$'}HOME/.ashrc"
            [ -f "${'$'}HOME/.ashrc" ] && . "${'$'}HOME/.ashrc"
            printf '\033[1;37mTerminal4Android\033[0m \033[2m· %s (%s) · %s\033[0m\n' "$distroLabel" "$(uname -m)" "$(id -un)"
            """.trimIndent() + "\n"
        )
        File(userHome, ".bashrc").writeText(
            """
            export PATH="${'$'}HOME/.local/bin:${'$'}HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            [ -f "${'$'}HOME/.ashrc" ] && . "${'$'}HOME/.ashrc"
            """.trimIndent() + "\n"
        )

        File(rootHome, ".ashrc").writeText(userRc)
        File(rootHome, ".profile").writeText(
            """
            export PATH="/root/.local/bin:/root/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            export ENV="${'$'}HOME/.ashrc"
            [ -f "${'$'}HOME/.ashrc" ] && . "${'$'}HOME/.ashrc"
            """.trimIndent() + "\n"
        )
        File(rootHome, ".bashrc").writeText(
            """
            export PATH="/root/.local/bin:/root/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            [ -f "/root/.ashrc" ] && . "/root/.ashrc"
            """.trimIndent() + "\n"
        )
    }

    fun ensureUserShellConfig(username: String, distro: DistroType = activeDistro) {
        val rootfsDir = getRootfsDir(distro)
        val tmpDir = File(rootfsDir, "tmp")
        tmpDir.mkdirs()
        try {
            Os.chmod(tmpDir.absolutePath, 0b001_111_111_111) // 01777
        } catch (_: Exception) {}

        val userHome = File(rootfsDir, "home/$username")
        if (!userHome.exists()) return
        File(userHome, ".local/bin").mkdirs()
        File(userHome, "bin").mkdirs()
        File(userHome, "projects").mkdirs()
        File(userHome, "storage").mkdirs()
    }

    fun buildProotLaunchSpec(
        asRoot: Boolean,
        username: String,
        cwd: String,
        cmdArgs: List<String>,
        sudoToken: String,
        distro: DistroType = activeDistro,
        term: String = "xterm-256color"
    ): ProotLaunchSpec {
        val rootfsDir = getRootfsDir(distro)
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val prootBin = File(nativeDir, "libproot.so").absolutePath
        val loaderBin = File(nativeDir, "libproot-loader.so").absolutePath
        val loader32Bin = File(nativeDir, "libproot-loader32.so").absolutePath
        val sudoBin = File(nativeDir, "libt4asudo.so").absolutePath

        val args = ArrayList<String>()
        args.add("--link2symlink")
        args.add("-r")
        args.add(rootfsDir.absolutePath)
        if (asRoot) {
            args.add("-0")
        } else {
            args.add("-i")
            args.add("1000:1000")
        }
        args.add("-w")
        args.add(cwd)
        args.add("-b")
        args.add("/dev")
        args.add("-b")
        args.add("/proc")
        args.add("-b")
        args.add("/sys")
        args.add("-b")
        args.add("/dev/urandom:/dev/random")
        args.add("-b")
        args.add("${runDir.absolutePath}:/run/t4a")
        args.add("-b")
        args.add("$sudoBin:/usr/local/bin/sudo")

        // Scoped phone storage mounts
        val storageBindings = com.terminal4android.storage.StorageMountManager.getProotBindings(
            context = context,
            rootfsDir = rootfsDir,
            username = username,
            asRoot = asRoot
        )
        args.addAll(storageBindings)

        val actualCmdArgs = if (cmdArgs.isEmpty()) listOf(distro.defaultShell, "-l") else cmdArgs
        args.addAll(actualCmdArgs)

        val homeInside = if (asRoot) "/root" else "/home/$username"
        val userInside = if (asRoot) "root" else username
        val env = arrayOf(
            "HOME=$homeInside",
            "USER=$userInside",
            "LOGNAME=$userInside",
            "TERM=$term",
            "COLORTERM=truecolor",
            "LANG=C.UTF-8",
            "SHELL=${distro.defaultShell}",
            "ENV=$homeInside/.ashrc",
            "TMPDIR=/tmp",
            "PATH=$homeInside/.local/bin:$homeInside/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "PROOT_LOADER=$loaderBin",
            "PROOT_LOADER_32=$loader32Bin",
            "PROOT_TMP_DIR=${context.cacheDir.absolutePath}",
            "T4A_SUDO_SOCK=/run/t4a/sudo.sock",
            "T4A_SUDO_TOKEN=$sudoToken",
            "T4A_SUDO_USER=$username",
            "T4A_DISTRO=${distro.id}"
        )

        return ProotLaunchSpec(
            command = prootBin,
            hostCwd = rootfsDir.absolutePath,
            args = args.toTypedArray(),
            env = env
        )
    }

    fun extractArchiveStream(
        rawStream: InputStream,
        totalBytes: Long,
        targetDir: File,
        onProgress: (Float) -> Unit
    ) {
        val buffered = BufferedInputStream(rawStream, 65536)
        buffered.mark(32)
        val magic = ByteArray(6)
        val readBytes = buffered.read(magic)
        buffered.reset()

        val counting = CountingInputStream(buffered)

        val isGzip = readBytes >= 2 && magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte()
        val isXz = readBytes >= 6 && magic[0] == 0xFD.toByte() &&
            magic[1] == '7'.code.toByte() &&
            magic[2] == 'z'.code.toByte() &&
            magic[3] == 'X'.code.toByte() &&
            magic[4] == 'Z'.code.toByte() &&
            magic[5] == 0x00.toByte()

        val decompressStream: InputStream = when {
            isGzip -> GZIPInputStream(counting, 65536)
            isXz -> XZInputStream(counting)
            else -> counting
        }

        val prefixesToStrip = listOf(
            "debian-trixie-aarch64/",
            "debian-bookworm-aarch64/",
            "debian-arm64/",
            "alpine-minirootfs-aarch64/"
        )

        val header = ByteArray(512)
        val copyBuf = ByteArray(32768)
        var nextLongName: String? = null
        var nextLongLink: String? = null
        val pendingModes = ArrayList<Pair<File, Int>>()

        while (readFully(decompressStream, header)) {
            if (header.all { it == 0.toByte() }) break

            val rawName = readCString(header, 0, 100)
            val prefix = readCString(header, 345, 155)
            val fullName = nextLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            nextLongName = null

            val mode = readOctal(header, 100, 8)
            val size = readOctalLong(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val linkName = nextLongLink ?: readCString(header, 157, 100)
            nextLongLink = null

            if (typeFlag == 'L' || typeFlag == 'K' || typeFlag == 'x' || typeFlag == 'g') {
                val metaBytes = ByteArray(size.toInt())
                if (!readFully(decompressStream, metaBytes)) break
                skipPadding(decompressStream, size)
                val metaStr = String(metaBytes, Charsets.UTF_8).trimEnd('\u0000', '\n')
                if (typeFlag == 'L') nextLongName = metaStr
                if (typeFlag == 'K') nextLongLink = metaStr
                if (typeFlag == 'x') {
                    metaStr.lineSequence().forEach { line ->
                        val idx = line.indexOf(" path=")
                        if (idx > 0) nextLongName = line.substring(idx + 6)
                    }
                }
                continue
            }

            var cleanPath = fullName.removePrefix("./").removePrefix("/")
            for (p in prefixesToStrip) {
                if (cleanPath.startsWith(p)) {
                    cleanPath = cleanPath.removePrefix(p)
                    break
                }
            }

            if (cleanPath.isEmpty() || cleanPath == ".") {
                skipDataAndPadding(decompressStream, size)
                continue
            }

            val outFile = File(targetDir, cleanPath)
            if (!outFile.canonicalPath.startsWith(targetDir.canonicalPath)) {
                skipDataAndPadding(decompressStream, size)
                continue
            }

            when (typeFlag) {
                '5' -> {
                    outFile.mkdirs()
                    pendingModes.add(outFile to (mode and 0xFFF))
                }
                '2' -> {
                    outFile.parentFile?.mkdirs()
                    if (outFile.exists()) outFile.delete()
                    var cleanLink = linkName.removePrefix("./")
                    for (p in prefixesToStrip) {
                        if (cleanLink.startsWith(p)) {
                            cleanLink = cleanLink.removePrefix(p)
                            break
                        }
                    }
                    try {
                        Os.symlink(cleanLink, outFile.absolutePath)
                    } catch (_: Exception) {}
                }
                '1' -> {
                    outFile.parentFile?.mkdirs()
                    var cleanTarget = linkName.removePrefix("./").removePrefix("/")
                    for (p in prefixesToStrip) {
                        if (cleanTarget.startsWith(p)) {
                            cleanTarget = cleanTarget.removePrefix(p)
                            break
                        }
                    }
                    val target = File(targetDir, cleanTarget)
                    if (target.exists()) {
                        try {
                            Os.link(target.absolutePath, outFile.absolutePath)
                        } catch (_: Exception) {
                            try {
                                target.copyTo(outFile, overwrite = true)
                            } catch (_: Exception) {}
                        }
                    }
                }
                '0', '\u0000' -> {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var remaining = size
                        while (remaining > 0) {
                            val toRead = minOf(copyBuf.size.toLong(), remaining).toInt()
                            val r = decompressStream.read(copyBuf, 0, toRead)
                            if (r <= 0) break
                            fos.write(copyBuf, 0, r)
                            remaining -= r
                        }
                    }
                    skipPadding(decompressStream, size)
                    try {
                        Os.chmod(outFile.absolutePath, (mode and 0xFFF).coerceAtLeast(0b110_100_100))
                    } catch (_: Exception) {}
                }
                else -> skipDataAndPadding(decompressStream, size)
            }

            onProgress((counting.bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
        }

        for ((dir, m) in pendingModes) {
            try {
                Os.chmod(dir.absolutePath, m or 0b111_000_000)
            } catch (_: Exception) {}
        }
    }

    private fun readFully(stream: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val r = stream.read(buf, off, buf.size - off)
            if (r < 0) return false
            off += r
        }
        return true
    }

    private fun skipPadding(stream: InputStream, size: Long) {
        val rem = (512 - (size % 512)) % 512
        var toSkip = rem
        while (toSkip > 0) {
            val s = stream.skip(toSkip)
            if (s <= 0) {
                if (stream.read() < 0) break
                toSkip--
            } else {
                toSkip -= s
            }
        }
    }

    private fun skipDataAndPadding(stream: InputStream, size: Long) {
        var toSkip = size
        while (toSkip > 0) {
            val s = stream.skip(toSkip)
            if (s <= 0) {
                if (stream.read() < 0) break
                toSkip--
            } else {
                toSkip -= s
            }
        }
        skipPadding(stream, size)
    }

    private fun readCString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = offset + length
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun readOctal(buf: ByteArray, offset: Int, length: Int): Int {
        var end = offset + length - 1
        while (end >= offset && (buf[end] == 0.toByte() || buf[end] == ' '.code.toByte())) end--
        if (end < offset) return 0
        var start = offset
        while (start <= end && buf[start] == ' '.code.toByte()) start++
        var result = 0
        for (i in start..end) {
            val digit = buf[i] - '0'.code.toByte()
            if (digit in 0..7) result = (result shl 3) or digit
        }
        return result
    }

    private fun readOctalLong(buf: ByteArray, offset: Int, length: Int): Long {
        var end = offset + length - 1
        while (end >= offset && (buf[end] == 0.toByte() || buf[end] == ' '.code.toByte())) end--
        if (end < offset) return 0L
        var start = offset
        while (start <= end && buf[start] == ' '.code.toByte()) start++
        var result = 0L
        for (i in start..end) {
            val digit = buf[i] - '0'.code.toByte()
            if (digit in 0..7) result = (result shl 3) or digit.toLong()
        }
        return result
    }

    private class CountingInputStream(inStream: InputStream) : java.io.FilterInputStream(inStream) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val r = super.read()
            if (r >= 0) bytesRead++
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val r = super.read(b, off, len)
            if (r > 0) bytesRead += r
            return r
        }
    }

    companion object {
        private const val ASSET_MINIROOTFS = "bootstrap/alpine-minirootfs-aarch64.tgz"
    }
}
