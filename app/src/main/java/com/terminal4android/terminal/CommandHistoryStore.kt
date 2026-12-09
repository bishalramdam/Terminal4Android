package com.terminal4android.terminal

import com.terminal4android.distro.DistroType
import java.io.File

data class SuggestionItem(
    val display: String,
    val insertText: String,
    val isHistory: Boolean
)

class CommandHistoryStore(
    private val storageDir: File,
    private val distro: DistroType = DistroType.ALPINE
) {
    private val historyFile = File(storageDir, ".t4a_history")
    private val mkshHistoryFile = File(storageDir, ".mksh_history")
    private val entries = ArrayDeque<String>()

    private val pkgUpdateCmd = if (distro == DistroType.DEBIAN) "sudo apt update" else "sudo apk update"
    private val pkgInstallPrefix = if (distro == DistroType.DEBIAN) "sudo apt install -y " else "sudo apk add "
    private val pkgSearchPrefix = if (distro == DistroType.DEBIAN) "apt search " else "apk search "

    private val builtInCommands = listOf(
        "t4a-storage", "t4a-debug", "sudo ", "sudo whoami", pkgUpdateCmd, pkgInstallPrefix, "sudo -s", "sudo -i", "sudo -k",
        pkgSearchPrefix, "sysinfo", "help", "ls -la", "cd ", "pwd", "cat ", "grep ", "find ",
        "mkdir ", "cp ", "mv ", "rm ", "chmod ", "df -h", "ps -ef", "top",
        "uname -a", "whoami", "id", "env", "clear", "sdcard", "ping -c 4 "
    )

    init {
        load()
    }

    @Synchronized
    fun load() {
        entries.clear()
        if (historyFile.exists()) {
            historyFile.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { if (!entries.contains(it)) entries.addLast(it) }
        }
        if (entries.isEmpty()) {
            val seed = listOf(
                "sysinfo",
                "whoami",
                "sudo whoami",
                pkgUpdateCmd,
                "${pkgInstallPrefix}git python3 vim",
                "ls -la",
                "help"
            )
            seed.forEach { entries.addLast(it) }
            persist()
        }
    }

    @Synchronized
    fun recordCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty() || cmd.length > 500) return
        entries.remove(cmd)
        entries.addFirst(cmd)
        while (entries.size > MAX_HISTORY) {
            entries.removeLast()
        }
        persist()
    }

    @Synchronized
    fun getAllHistory(): List<String> = entries.toList()

    @Synchronized
    fun clearHistory() {
        entries.clear()
        persist()
        if (mkshHistoryFile.exists()) {
            mkshHistoryFile.writeText("")
        }
    }

    @Synchronized
    fun findGhostSuffix(prefix: String): String? {
        if (prefix.isEmpty()) return null
        val match = entries.firstOrNull { it.startsWith(prefix) && it.length > prefix.length }
            ?: builtInCommands.firstOrNull { it.startsWith(prefix) && it.length > prefix.length }
            ?: return null
        return match.substring(prefix.length)
    }

    @Synchronized
    fun getSuggestions(prefix: String, cwd: File? = null, limit: Int = 6): List<SuggestionItem> {
        val result = ArrayList<SuggestionItem>(limit)
        val seenDisplay = HashSet<String>()

        if (prefix.isEmpty()) {
            for (item in entries) {
                if (result.size >= limit) break
                if (seenDisplay.add(item)) {
                    result.add(SuggestionItem(display = item, insertText = item, isHistory = true))
                }
            }
            return result
        }

        // 1. History prefix matches (most recent first)
        for (item in entries) {
            if (result.size >= limit) break
            if (item.startsWith(prefix) && item.length > prefix.length && seenDisplay.add(item)) {
                result.add(
                    SuggestionItem(
                        display = item,
                        insertText = item.substring(prefix.length),
                        isHistory = true
                    )
                )
            }
        }

        // 2. Local file/directory completion for last token when typing a command with space or path
        val lastSpace = prefix.lastIndexOf(' ')
        if (cwd != null && (lastSpace >= 0 || prefix.contains('/'))) {
            val token = if (lastSpace >= 0) prefix.substring(lastSpace + 1) else prefix
            val slashIdx = token.lastIndexOf('/')
            val (searchDir, namePrefix) = if (slashIdx >= 0) {
                val dirPart = token.substring(0, slashIdx + 1)
                val targetDir = if (dirPart.startsWith("/")) File(dirPart) else File(cwd, dirPart)
                targetDir to token.substring(slashIdx + 1)
            } else {
                cwd to token
            }

            val children = searchDir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name }))
            if (children != null) {
                for (child in children) {
                    if (result.size >= limit) break
                    if (child.name.startsWith(namePrefix) && child.name != namePrefix) {
                        val suffix = child.name.substring(namePrefix.length) + if (child.isDirectory) "/" else ""
                        val label = child.name + if (child.isDirectory) "/" else ""
                        if (seenDisplay.add(label)) {
                            result.add(SuggestionItem(display = label, insertText = suffix, isHistory = false))
                        }
                    }
                }
            }
        }

        // 3. Built-in command completions
        if (lastSpace < 0) {
            for (cmd in builtInCommands) {
                if (result.size >= limit) break
                if (cmd.startsWith(prefix) && cmd.length > prefix.length && seenDisplay.add(cmd)) {
                    result.add(
                        SuggestionItem(
                            display = cmd.trimEnd(),
                            insertText = cmd.substring(prefix.length),
                            isHistory = false
                        )
                    )
                }
            }
        }

        // 4. History substring matches as fallback
        if (result.size < limit) {
            for (item in entries) {
                if (result.size >= limit) break
                if (!item.startsWith(prefix) && item.contains(prefix, ignoreCase = true) && seenDisplay.add(item)) {
                    // Substring matches clear current line via Ctrl+U and insert full command
                    result.add(
                        SuggestionItem(
                            display = item,
                            insertText = "\u0015$item",
                            isHistory = true
                        )
                    )
                }
            }
        }

        return result
    }

    private fun persist() {
        try {
            if (!storageDir.exists()) storageDir.mkdirs()
            historyFile.writeText(entries.joinToString("\n"))
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_HISTORY = 2000
    }
}
