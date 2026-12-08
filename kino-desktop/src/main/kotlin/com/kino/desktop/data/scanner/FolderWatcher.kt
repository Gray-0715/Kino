package com.kino.desktop.data.scanner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/**
 * Watches configured library folders recursively via Java NIO WatchService and triggers
 * a debounced incremental rescan whenever videos are added, renamed, moved, or deleted.
 */
class FolderWatcher(
    private val scope: CoroutineScope,
    private val onChangeDetected: suspend () -> Unit
) {
    private var watchJob: Job? = null
    private var debounceJob: Job? = null
    private var watchService: WatchService? = null

    fun updateFolders(folders: Set<String>) {
        stop()
        val existingDirs = folders.map { File(it) }.filter { it.isDirectory }
        if (existingDirs.isEmpty()) return

        watchJob = scope.launch(Dispatchers.IO) {
            val ws = runCatching { FileSystems.getDefault().newWatchService() }.getOrNull() ?: return@launch
            watchService = ws
            val keyToPath = mutableMapOf<WatchKey, Path>()

            fun registerTree(root: Path) {
                runCatching {
                    Files.walkFileTree(root, emptySet(), 6, object : SimpleFileVisitor<Path>() {
                        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                            val name = dir.fileName?.toString().orEmpty()
                            if (name.startsWith(".") || name.equals("\$recycle.bin", true)) {
                                return FileVisitResult.SKIP_SUBTREE
                            }
                            runCatching {
                                val k = dir.register(
                                    ws,
                                    StandardWatchEventKinds.ENTRY_CREATE,
                                    StandardWatchEventKinds.ENTRY_DELETE,
                                    StandardWatchEventKinds.ENTRY_MODIFY
                                )
                                keyToPath[k] = dir
                            }
                            return FileVisitResult.CONTINUE
                        }
                    })
                }
            }

            existingDirs.forEach { registerTree(it.toPath()) }

            try {
                while (isActive) {
                    val key = ws.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    val dir = keyToPath[key]
                    var shouldTrigger = false
                    for (ev in key.pollEvents()) {
                        val kind = ev.kind()
                        if (kind == StandardWatchEventKinds.OVERFLOW) {
                            shouldTrigger = true
                            continue
                        }
                        val rel = ev.context() as? Path ?: continue
                        val full = dir?.resolve(rel)
                        if (kind == StandardWatchEventKinds.ENTRY_CREATE && full != null && Files.isDirectory(full)) {
                            registerTree(full)
                            shouldTrigger = true
                        } else {
                            shouldTrigger = true
                        }
                    }
                    if (!key.reset()) {
                        keyToPath.remove(key)
                    }
                    if (shouldTrigger) {
                        debounceJob?.cancel()
                        debounceJob = scope.launch(Dispatchers.IO) {
                            delay(1_200L)
                            onChangeDetected()
                        }
                    }
                }
            } catch (_: Throwable) {
                // Closed cleanly
            } finally {
                runCatching { ws.close() }
            }
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        watchJob?.cancel()
        watchJob = null
        runCatching { watchService?.close() }
        watchService = null
    }
}
