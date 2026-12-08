package com.kino.desktop.data.local

import java.io.File

object AppPaths {
    val appInstallDir: File by lazy {
        val jpackageApp = System.getProperty("jpackage.app-path")?.let { File(it).parentFile }
        val codeSource = runCatching {
            File(AppPaths::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull()
        val working = File(System.getProperty("user.dir"))
        when {
            jpackageApp != null && jpackageApp.isDirectory -> jpackageApp
            codeSource != null && File(codeSource, "portable.txt").exists() -> codeSource
            codeSource?.parentFile != null && File(codeSource.parentFile, "portable.txt").exists() -> codeSource.parentFile
            else -> working
        }
    }

    val isPortable: Boolean by lazy {
        File(appInstallDir, "portable.txt").exists() ||
            File(System.getProperty("user.dir"), "portable.txt").exists()
    }

    val dataDir: File by lazy {
        val override = System.getProperty("kino.data.dir")?.takeIf { it.isNotBlank() }
        val base = when {
            override != null -> File(override)
            isPortable -> File(appInstallDir, "data")
            else -> {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                    ?: System.getProperty("user.home")
                File(appData, "Kino")
            }
        }
        base.apply { mkdirs() }
    }

    val dbFile: File get() = File(dataDir, "kino.db")
    val settingsFile: File get() = File(dataDir, "settings.json")
    val thumbnailsDir: File get() = File(dataDir, "thumbnails").apply { mkdirs() }
    val postersDir: File get() = File(dataDir, "posters").apply { mkdirs() }
    val tmdbCacheDir: File get() = File(dataDir, "tmdb_cache").apply { mkdirs() }
    val cacheDir: File get() = File(dataDir, "cache").apply { mkdirs() }
    val torrentsDir: File get() = File(dataDir, "torrents").apply { mkdirs() }
    val torrentsManifestFile: File get() = File(torrentsDir, "torrents.json")

    val documentsBackupDir: File
        get() {
            val home = System.getProperty("user.home")
            return File(File(home, "Documents"), "Kino").apply { mkdirs() }
        }

    fun defaultLibraryFolders(): Set<String> {
        val home = System.getProperty("user.home")
        val videos = File(home, "Videos")
        val downloads = File(home, "Downloads")
        return buildSet {
            if (videos.isDirectory) add(videos.absolutePath)
            if (downloads.isDirectory) add(downloads.absolutePath)
            if (isEmpty()) {
                add(videos.absolutePath)
                add(downloads.absolutePath)
            }
        }
    }

    fun resolveLibMpvPath(): String? {
        val envPath = System.getenv("KINO_LIBMPV_PATH")?.takeIf { it.isNotBlank() }
        val localAppData = System.getenv("LOCALAPPDATA")
        val candidates = listOfNotNull(
            envPath?.let { File(it) },
            File(appInstallDir, "libmpv-2.dll"),
            File(appInstallDir, "native/libmpv-2.dll"),
            File(appInstallDir, "app/libmpv-2.dll"),
            File(appInstallDir, "app/native/libmpv-2.dll"),
            File(System.getProperty("user.dir"), "native/libmpv-2.dll"),
            File(System.getProperty("user.dir"), "libmpv-2.dll"),
            localAppData?.let { File(it, "kino-desktop-cache/mpv-dev/libmpv-2.dll") }
        )
        return candidates.firstOrNull { it.isFile }?.absolutePath
    }
}
