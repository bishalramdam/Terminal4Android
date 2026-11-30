package com.terminal4android.env

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

data class ProotLaunchSpec(
    val command: String,
    val hostCwd: String,
    val args: Array<String>,
    val env: Array<String>
)

class RootfsManager(private val context: Context) {

    val rootfsDir: File = File(context.filesDir, "rootfs")
    val runDir: File = File(context.filesDir, "run")
    val sudoSocketFile: File = File(runDir, "sudo.sock")
    private val readyMarker: File = File(rootfsDir, ".t4a_rootfs_v1")

    fun isInstalled(): Boolean {
        if (!readyMarker.exists()) return false
        val busybox = File(rootfsDir, "bin/busybox")
        if (busybox.exists()) return true
        return try {
            Os.lstat(File(rootfsDir, "bin/sh").absolutePath)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun userHomeInsideRootfs(username: String): String = "/home/$username"

    fun hostUserHome(username: String): File = File(rootfsDir, "home/$username")

    fun installIfNeeded(
        username: String,
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        if (!isInstalled()) {
            onProgress(0.05f, "Preparing Linux rootfs directory...")
            if (rootfsDir.exists()) SafeFs.deleteRecursivelySafe(rootfsDir, context.filesDir)
            rootfsDir.mkdirs()
            runDir.mkdirs()
            try {
                Os.chmod(runDir.absolutePath, 0b111_000_000) // 0700
            } catch (_: Exception) {
            }

            extractAssetTarGz(
                assetPath = ASSET_MINIROOTFS,
                targetDir = rootfsDir,
                onProgress = { p -> onProgress(0.05f + p * 0.80f, "Extracting Alpine Linux aarch64...") }
            )
        }

        onProgress(0.90f, "Configuring user account & sudo environment...")
        configureRootfs(username)
        readyMarker.writeText("ok\n")
        onProgress(1.0f, "Ready!")
    }

    fun resetRootfs() {
        if (rootfsDir.exists()) SafeFs.deleteRecursivelySafe(rootfsDir, context.filesDir)
        if (runDir.exists()) SafeFs.deleteRecursivelySafe(runDir, context.filesDir)
    }

    fun configureRootfs(username: String) {
        runDir.mkdirs()
        File(rootfsDir, "run/t4a").mkdirs()
        File(rootfsDir, "usr/local/bin").mkdirs()
        val tmpDir = File(rootfsDir, "tmp")
        tmpDir.mkdirs()
        try {
            // 01777 (drwxrwxrwt) with sticky bit 't'
            Os.chmod(tmpDir.absolutePath, 0b001_111_111_111)
        } catch (_: Exception) {
        }

        val hostname = DeviceNameProvider.getHostname(context)
        File(rootfsDir, "etc/resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        File(rootfsDir, "etc/hostname").writeText("$hostname\n")
        File(rootfsDir, "etc/hosts").writeText("127.0.0.1 localhost $hostname\n::1 localhost\n")

        // Ensure /etc/passwd and /etc/group include our non-root user (UID 1000)
        val passwdFile = File(rootfsDir, "etc/passwd")
        val existingPasswd = if (passwdFile.exists()) passwdFile.readLines() else listOf(
            "root:x:0:0:root:/root:/bin/sh"
        )
        val filteredPasswd = existingPasswd.filterNot { it.startsWith("$username:") || it.contains(":1000:1000:") }
        passwdFile.writeText(
            (filteredPasswd + "$username:x:1000:1000:Terminal User:/home/$username:/bin/sh").joinToString("\n") + "\n"
        )

        val groupFile = File(rootfsDir, "etc/group")
        val existingGroup = if (groupFile.exists()) groupFile.readLines() else listOf("root:x:0:root")
        val filteredGroup = existingGroup.filterNot { it.startsWith("$username:") || it.contains(":1000:") }
        groupFile.writeText(
            (filteredGroup + "$username:x:1000:").joinToString("\n") + "\n"
        )

        // Ensure /etc/shadow has an entry for the user so Dropbear / PAM / shadow auth works
        val shadowFile = File(rootfsDir, "etc/shadow")
        val existingShadow = if (shadowFile.exists()) shadowFile.readLines() else listOf("root:*::0:::::")
        val hasUserShadow = existingShadow.any { it.startsWith("$username:") }
        if (!hasUserShadow) {
            shadowFile.writeText(
                (existingShadow.filterNot { it.startsWith("$username:") } + "$username::19000:0:99999:7:::").joinToString("\n") + "\n"
            )
        }

        // Ensure /etc/environment and /etc/profile.d/00-localbin.sh make ~/.local/bin universal across all shells
        val envFile = File(rootfsDir, "etc/environment")
        envFile.writeText("PATH=/home/$username/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")

        val profileD = File(rootfsDir, "etc/profile.d")
        profileD.mkdirs()
        File(profileD, "00-localbin.sh").writeText(
            "export PATH=\"\$HOME/.local/bin:\$HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:\$PATH\"\n"
        )

        // Ensure OpenSSH server configuration is in place for fixed port 8022
        val sshDir = File(rootfsDir, "etc/ssh")
        sshDir.mkdirs()
        val sshdConfig = File(sshDir, "sshd_config")
        sshdConfig.writeText(
            "Port 8022\nPasswordAuthentication yes\nPermitRootLogin yes\nPubkeyAuthentication yes\nPrintMotd no\nSetEnv PATH=/home/$username/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\nSubsystem sftp /usr/lib/ssh/sftp-server\n"
        )

        // Create placeholder /usr/local/bin/sudo target so proot -b binds cleanly onto it
        val sudoMountPoint = File(rootfsDir, "usr/local/bin/sudo")
        if (!sudoMountPoint.exists()) {
            sudoMountPoint.writeText("")
        }
        try {
            Os.chmod(sudoMountPoint.absolutePath, 0b111_101_101)
        } catch (_: Exception) {
        }

        val t4aDebugScript = File(rootfsDir, "usr/local/bin/t4a-debug")
        File(rootfsDir, "usr/local/bin").mkdirs()
        t4aDebugScript.writeText(
            """
            #!/bin/sh
            printf '\033[1;36m=== Terminal4Android Debug & Network Info ===\033[0m\n'
            printf '\033[1;32mHost:\033[0m   %s | \033[1;32mArch:\033[0m %s | \033[1;32mUser:\033[0m %s\n' "${'$'}(hostname 2>/dev/null)" "${'$'}(uname -m)" "${'$'}(whoami)"
            printf '\033[1;32mIP:\033[0m     %s\n' "${'$'}(ip -4 addr show 2>/dev/null | grep -E 'inet ' | grep -v '127.0.0.1' | awk '{print ${'$'}2}' | cut -d/ -f1 | head -n 1 || echo 'Not connected')"
            printf '\n\033[1;36m=== Fixed SSH Server (Port 8022) ===\033[0m\n'
            if nc -z -w 1 127.0.0.1 8022 2>/dev/null || pgrep sshd >/dev/null 2>&1 || pgrep dropbear >/dev/null 2>&1; then
                printf '\033[1;32mStatus:\033[0m  RUNNING on port 8022\n'
                printf '\033[1;33mWi-Fi:\033[0m   ssh %s@<device-ip> -p 8022\n' "${'$'}(whoami)"
                printf '\033[1;33mUSB:\033[0m     adb forward tcp:8022 tcp:8022 && ssh %s@localhost -p 8022\n' "${'$'}(whoami)"
            else
                printf '\033[1;31mStatus:\033[0m  STOPPED (Start via top-bar Bug icon or run: dropbear -R -p 8022 -E &)\n'
            fi
            printf '\n\033[1;36m=== Sockets & Permissions ===\033[0m\n'
            ls -ld /tmp /run/t4a 2>/dev/null
            """.trimIndent() + "\n"
        )
        try {
            Os.chmod(t4aDebugScript.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        // Initialize scoped storage configuration
        com.terminal4android.storage.StorageMountManager.loadMounts(rootfsDir)

        val t4aStorageScript = File(rootfsDir, "usr/local/bin/t4a-storage")
        t4aStorageScript.writeText(
            """
            #!/usr/bin/python3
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
            """.trimIndent() + "\n"
        )
        try {
            Os.chmod(t4aStorageScript.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        val userHome = File(rootfsDir, "home/$username").apply { mkdirs() }
        File(userHome, "projects").mkdirs()
        File(userHome, "storage").mkdirs()
        File(userHome, ".local/bin").mkdirs()
        File(userHome, "bin").mkdirs()
        val rootHome = File(rootfsDir, "root").apply { mkdirs() }
        File(rootHome, "storage").mkdirs()
        File(rootHome, ".local/bin").mkdirs()
        File(rootHome, "bin").mkdirs()

        val userRc = """
            # Terminal4Android Alpine shell profile
            export PATH="${'$'}HOME/.local/bin:${'$'}HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            export HISTFILE="${'$'}HOME/.ash_history"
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
                printf '\033[1;32mDistro:\033[0m %s\n' "$(cat /etc/alpine-release 2>/dev/null || echo Alpine)"
                printf '\033[1;32mHost:\033[0m   %s\n' "$(hostname 2>/dev/null || echo '"$hostname"')"
                printf '\033[1;32mArch:\033[0m   %s\n' "$(uname -m)"
                printf '\033[1;32mKernel:\033[0m %s\n' "$(uname -r)"
                printf '\033[1;32mUser:\033[0m   %s (uid=%s)\n' "$(id -un)" "$(id -u)"
                printf '\033[1;32mHome:\033[0m   %s\n' "${'$'}HOME"
            }

            help() {
                printf '\033[1;32mUser scope:\033[0m run commands freely as %s\n' "$(id -un)"
                printf '\033[1;32mRoot scope:\033[0m sudo <cmd>, sudo -s, sudo -i, sudo -k\n'
                printf '\033[1;32mPackages:\033[0m   sudo apk update && sudo apk add git python3 vim bash\n'
            }
        """.trimIndent() + "\n"

        File(userHome, ".ashrc").writeText(userRc)
        File(userHome, ".profile").writeText(
            """
            export PATH="${'$'}HOME/.local/bin:${'$'}HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            export ENV="${'$'}HOME/.ashrc"
            . "${'$'}HOME/.ashrc"
            printf '\033[1;37mTerminal4Android\033[0m \033[2m· Alpine %s · %s\033[0m\n' "$(uname -m)" "$(id -un)"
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
            . "${'$'}HOME/.ashrc"
            """.trimIndent() + "\n"
        )
        File(rootHome, ".bashrc").writeText(
            """
            export PATH="/root/.local/bin:/root/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${'$'}PATH"
            [ -f "/root/.ashrc" ] && . "/root/.ashrc"
            """.trimIndent() + "\n"
        )
    }

    fun ensureUserShellConfig(username: String) {
        val tmpDir = File(rootfsDir, "tmp")
        tmpDir.mkdirs()
        try {
            // Ensure /tmp is always 01777 (drwxrwxrwt) with sticky bit 't'
            Os.chmod(tmpDir.absolutePath, 0b001_111_111_111)
        } catch (_: Exception) {
        }

        val t4aDebugScript = File(rootfsDir, "usr/local/bin/t4a-debug")
        File(rootfsDir, "usr/local/bin").mkdirs()
        t4aDebugScript.writeText(
            """
            #!/bin/sh
            printf '\033[1;36m=== Terminal4Android Debug & Network Info ===\033[0m\n'
            printf '\033[1;32mHost:\033[0m   %s | \033[1;32mArch:\033[0m %s | \033[1;32mUser:\033[0m %s\n' "${'$'}(hostname 2>/dev/null)" "${'$'}(uname -m)" "${'$'}(whoami)"
            printf '\033[1;32mIP:\033[0m     %s\n' "${'$'}(ip -4 addr show 2>/dev/null | grep -E 'inet ' | grep -v '127.0.0.1' | awk '{print ${'$'}2}' | cut -d/ -f1 | head -n 1 || echo 'Not connected')"
            printf '\n\033[1;36m=== Fixed SSH Server (Port 8022) ===\033[0m\n'
            if nc -z -w 1 127.0.0.1 8022 2>/dev/null || pgrep sshd >/dev/null 2>&1 || pgrep dropbear >/dev/null 2>&1; then
                printf '\033[1;32mStatus:\033[0m  RUNNING on port 8022\n'
                printf '\033[1;33mWi-Fi:\033[0m   ssh %s@<device-ip> -p 8022\n' "${'$'}(whoami)"
                printf '\033[1;33mUSB:\033[0m     adb forward tcp:8022 tcp:8022 && ssh %s@localhost -p 8022\n' "${'$'}(whoami)"
            else
                printf '\033[1;31mStatus:\033[0m  STOPPED (Start via top-bar Bug icon or run: dropbear -R -p 8022 -E &)\n'
            fi
            printf '\n\033[1;36m=== Sockets & Permissions ===\033[0m\n'
            ls -ld /tmp /run/t4a 2>/dev/null
            """.trimIndent() + "\n"
        )
        try {
            Os.chmod(t4aDebugScript.absolutePath, 0b111_101_101)
        } catch (_: Exception) {}

        val userHome = File(rootfsDir, "home/$username")
        if (!userHome.exists()) return
        File(userHome, ".local/bin").mkdirs()
        File(userHome, "bin").mkdirs()
        File(userHome, "projects").mkdirs()

        val ashrcFile = File(userHome, ".ashrc")
        if (!ashrcFile.exists() || !ashrcFile.readText().contains(".local/bin")) {
            val existing = if (ashrcFile.exists()) ashrcFile.readText() else ""
            ashrcFile.writeText("export PATH=\"\$HOME/.local/bin:\$HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:\$PATH\"\n" + existing)
        }

        val profileFile = File(userHome, ".profile")
        if (!profileFile.exists() || !profileFile.readText().contains(".local/bin")) {
            val existing = if (profileFile.exists()) profileFile.readText() else ""
            profileFile.writeText("export PATH=\"\$HOME/.local/bin:\$HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:\$PATH\"\n" + existing)
        }

        val bashrcFile = File(userHome, ".bashrc")
        if (!bashrcFile.exists() || !bashrcFile.readText().contains(".local/bin")) {
            bashrcFile.writeText("export PATH=\"\$HOME/.local/bin:\$HOME/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:\$PATH\"\n[ -f \"\$HOME/.ashrc\" ] && . \"\$HOME/.ashrc\"\n")
        }
    }

    fun buildProotLaunchSpec(
        asRoot: Boolean,
        username: String,
        cwd: String,
        cmdArgs: List<String>,
        sudoToken: String,
        term: String = "xterm-256color"
    ): ProotLaunchSpec {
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

        args.addAll(cmdArgs)

        val homeInside = if (asRoot) "/root" else "/home/$username"
        val userInside = if (asRoot) "root" else username
        val env = arrayOf(
            "HOME=$homeInside",
            "USER=$userInside",
            "LOGNAME=$userInside",
            "TERM=$term",
            "COLORTERM=truecolor",
            "LANG=C.UTF-8",
            "SHELL=/bin/sh",
            "ENV=$homeInside/.ashrc",
            "TMPDIR=/tmp",
            "PATH=$homeInside/.local/bin:$homeInside/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "PROOT_LOADER=$loaderBin",
            "PROOT_LOADER_32=$loader32Bin",
            "PROOT_TMP_DIR=${context.cacheDir.absolutePath}",
            "T4A_SUDO_SOCK=/run/t4a/sudo.sock",
            "T4A_SUDO_TOKEN=$sudoToken",
            "T4A_SUDO_USER=$username"
        )

        return ProotLaunchSpec(
            command = prootBin,
            hostCwd = rootfsDir.absolutePath,
            args = args.toTypedArray(),
            env = env
        )
    }

    private fun extractAssetTarGz(
        assetPath: String,
        targetDir: File,
        onProgress: (Float) -> Unit
    ) {
        val totalBytes = try {
            context.assets.openFd(assetPath).length.coerceAtLeast(1L)
        } catch (_: Exception) {
            4_030_000L
        }

        context.assets.open(assetPath).use { rawStream ->
            val counting = CountingInputStream(rawStream)
            GZIPInputStream(BufferedInputStream(counting, 65536)).use { tarStream ->
                val header = ByteArray(512)
                val copyBuf = ByteArray(32768)
                var nextLongName: String? = null
                var nextLongLink: String? = null
                val pendingModes = ArrayList<Pair<File, Int>>()

                while (readFully(tarStream, header)) {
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
                        if (!readFully(tarStream, metaBytes)) break
                        skipPadding(tarStream, size)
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

                    val cleanPath = fullName.removePrefix("./").removePrefix("/")
                    if (cleanPath.isEmpty() || cleanPath == ".") {
                        skipDataAndPadding(tarStream, size)
                        continue
                    }

                    val outFile = File(targetDir, cleanPath)
                    if (!outFile.canonicalPath.startsWith(targetDir.canonicalPath)) {
                        skipDataAndPadding(tarStream, size)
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
                            try {
                                Os.symlink(linkName, outFile.absolutePath)
                            } catch (_: Exception) {
                            }
                        }
                        '1' -> {
                            outFile.parentFile?.mkdirs()
                            val target = File(targetDir, linkName.removePrefix("./").removePrefix("/"))
                            if (target.exists()) {
                                try {
                                    Os.link(target.absolutePath, outFile.absolutePath)
                                } catch (_: Exception) {
                                    target.copyTo(outFile, overwrite = true)
                                }
                            }
                        }
                        '0', '\u0000' -> {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                var remaining = size
                                while (remaining > 0) {
                                    val toRead = minOf(copyBuf.size.toLong(), remaining).toInt()
                                    val r = tarStream.read(copyBuf, 0, toRead)
                                    if (r <= 0) break
                                    fos.write(copyBuf, 0, r)
                                    remaining -= r
                                }
                            }
                            skipPadding(tarStream, size)
                            try {
                                Os.chmod(outFile.absolutePath, (mode and 0xFFF).coerceAtLeast(0b110_100_100))
                            } catch (_: Exception) {
                            }
                        }
                        else -> skipDataAndPadding(tarStream, size)
                    }

                    onProgress((counting.bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                }

                for ((dir, m) in pendingModes) {
                    try {
                        Os.chmod(dir.absolutePath, m or 0b111_000_000)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun readFully(stream: java.io.InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val r = stream.read(buf, off, buf.size - off)
            if (r < 0) return false
            off += r
        }
        return true
    }

    private fun skipPadding(stream: java.io.InputStream, size: Long) {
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

    private fun skipDataAndPadding(stream: java.io.InputStream, size: Long) {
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

    private fun readCString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = offset + len
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    private fun readOctal(buf: ByteArray, offset: Int, len: Int): Int =
        readOctalLong(buf, offset, len).toInt()

    private fun readOctalLong(buf: ByteArray, offset: Int, len: Int): Long {
        val s = readCString(buf, offset, len).trim()
        if (s.isEmpty()) return 0L
        return s.toLongOrNull(8) ?: 0L
    }

    private class CountingInputStream(private val inner: java.io.InputStream) : java.io.InputStream() {
        var bytesRead: Long = 0
        override fun read(): Int {
            val b = inner.read()
            if (b >= 0) bytesRead++
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = inner.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }
    }

    companion object {
        private const val ASSET_MINIROOTFS = "bootstrap/alpine-minirootfs-aarch64.tgz"
    }
}
