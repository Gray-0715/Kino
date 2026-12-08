package com.kino.desktop.platform

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.domain.model.ContinueWatchingCard
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.Function as JnaFunction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JFileChooser
import javax.swing.UIManager

private interface Kernel32Power : Library {
    fun SetThreadExecutionState(esFlags: Int): Int
}

private interface DwmapiLib : Library {
    fun DwmSetWindowAttribute(hwnd: WinDef.HWND, dwAttribute: Int, pvAttribute: IntByReference, cbAttribute: Int): Int
}

/**
 * Native Windows 10/11 integrations:
 * - Dark/Light DWM title bar
 * - Prevent sleep while playing (SetThreadExecutionState)
 * - Windows Taskbar progress bar (ITaskbarList3 COM)
 * - Windows Taskbar Jump List (Continue Watching tasks)
 * - Global media keys (VK_MEDIA_PLAY_PAUSE / NEXT / PREV / STOP via RegisterHotKey)
 * - Optional HKCU "Open with Kino" file associations (never forces default!)
 * - Single-instance IPC handoff & drag-and-drop
 */
object WindowsIntegration {
    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_SYSTEM_REQUIRED = 0x00000001
    private const val ES_DISPLAY_REQUIRED = 0x00000002
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20

    private const val TBPF_NOPROGRESS = 0x0
    private const val TBPF_NORMAL = 0x2
    private const val TBPF_PAUSED = 0x8

    private val VIDEO_EXTS = listOf(
        ".mkv", ".mp4", ".avi", ".webm", ".mov", ".m4v", ".ts", ".m2ts", ".mts",
        ".wmv", ".flv", ".mpg", ".mpeg", ".vob", ".ogv", ".3gp", ".rmvb", ".divx"
    )
    private const val PROG_ID = "Kino.VideoFile"
    private const val MAGNET_PROG_ID = "Kino.Magnet"
    private const val TORRENT_PROG_ID = "Kino.Torrent"
    private const val CAPABILITIES_KEY = "Software\\Kino\\Capabilities"

    private val kernel32: Kernel32Power? = runCatching { Native.load("kernel32", Kernel32Power::class.java) }.getOrNull()
    private val dwmapi: DwmapiLib? = runCatching { Native.load("dwmapi", DwmapiLib::class.java) }.getOrNull()

    private var taskbarPtr: Pointer? = null
    private var taskbarInitAttempted = false

    private const val WS_EX_DLGMODALFRAME = 0x00000001
    private const val WS_EX_WINDOWEDGE = 0x00000100
    private const val WS_EX_CLIENTEDGE = 0x00000200
    private const val WS_EX_STATICEDGE = 0x00020000
    private const val SW_SHOWMAXIMIZED = 3

    private data class SavedFullscreenState(
        val hwndPointer: Pointer,
        val originalStyle: Int,
        val originalExStyle: Int,
        val placement: WinUser.WINDOWPLACEMENT,
        val rect: WinDef.RECT,
        val wasMaximized: Boolean
    )

    private var savedFullscreenState: SavedFullscreenState? = null

    /**
     * Toggles true Win32 borderless windowed fullscreen on the existing HWND without using
     * AWT's exclusive GraphicsDevice.setFullScreenWindow() mode.
     *
     * Handles:
     * - No minimize on focus loss when clicking another monitor (e.g. second monitor chat)
     * - Taskbar auto-hiding (strips WS_OVERLAPPEDWINDOW + extended frame edges and spans rcMonitor)
     * - Exact size/position & maximized state restoration via GetWindowPlacement/SetWindowPos
     * - Per-monitor mixed-DPI transitions (PerMonitorV2 physical coords via MonitorFromWindow)
     * - Safe cleanup when switching directly to/from mini-player
     */
    fun setBorderlessFullscreen(
        window: Window,
        fullscreen: Boolean,
        restoreMaximized: Boolean = true
    ): Boolean {
        return runCatching {
            val hwndPtr = Native.getWindowPointer(window) ?: return false
            val hwnd = WinDef.HWND(hwndPtr)
            val u32 = User32.INSTANCE
            val frame = window as? Frame

            if (fullscreen) {
                if (savedFullscreenState?.hwndPointer == hwndPtr) return true

                val placement = WinUser.WINDOWPLACEMENT()
                u32.GetWindowPlacement(hwnd, placement)
                val wasMaximized = placement.showCmd == SW_SHOWMAXIMIZED ||
                    (frame != null && (frame.extendedState and Frame.MAXIMIZED_BOTH) != 0)

                val originalStyle = u32.GetWindowLong(hwnd, WinUser.GWL_STYLE)
                val originalExStyle = u32.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE)
                val rect = WinDef.RECT()
                u32.GetWindowRect(hwnd, rect)

                // Query current monitor BEFORE exiting maximized state so we stay on the exact display
                val monitor = u32.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST)
                val monitorInfo = WinUser.MONITORINFO()
                if (!u32.GetMonitorInfo(monitor, monitorInfo).booleanValue()) {
                    return false
                }

                if (wasMaximized) {
                    u32.ShowWindow(hwnd, WinUser.SW_RESTORE)
                    frame?.extendedState = Frame.NORMAL
                }

                savedFullscreenState = SavedFullscreenState(
                    hwndPointer = hwndPtr,
                    originalStyle = originalStyle,
                    originalExStyle = originalExStyle,
                    placement = placement,
                    rect = rect,
                    wasMaximized = wasMaximized
                )

                val chromeMask = WinUser.WS_CAPTION or
                    WinUser.WS_THICKFRAME or
                    WinUser.WS_MINIMIZEBOX or
                    WinUser.WS_MAXIMIZEBOX or
                    WinUser.WS_SYSMENU
                val exFrameMask = WS_EX_DLGMODALFRAME or WS_EX_WINDOWEDGE or WS_EX_CLIENTEDGE or WS_EX_STATICEDGE

                u32.SetWindowLong(hwnd, WinUser.GWL_STYLE, originalStyle and chromeMask.inv())
                u32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, originalExStyle and exFrameMask.inv())

                val rc = monitorInfo.rcMonitor
                val hwndTop = WinDef.HWND(Pointer.createConstant(0))
                u32.SetWindowPos(
                    hwnd,
                    hwndTop,
                    rc.left,
                    rc.top,
                    (rc.right - rc.left).coerceAtLeast(320),
                    (rc.bottom - rc.top).coerceAtLeast(240),
                    WinUser.SWP_NOOWNERZORDER or WinUser.SWP_FRAMECHANGED
                )
                window.invalidate()
                window.validate()
                window.repaint()
                true
            } else {
                val saved = savedFullscreenState
                savedFullscreenState = null
                if (saved == null || saved.hwndPointer != hwndPtr) return true

                u32.SetWindowLong(hwnd, WinUser.GWL_STYLE, saved.originalStyle)
                u32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, saved.originalExStyle)

                if (saved.wasMaximized && restoreMaximized) {
                    // Restore normal rect first via SetWindowPlacement so un-maximizing later returns to the real bounds
                    u32.SetWindowPlacement(hwnd, saved.placement)
                    u32.SetWindowPos(
                        hwnd,
                        null,
                        0,
                        0,
                        0,
                        0,
                        WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE or WinUser.SWP_NOZORDER or
                            WinUser.SWP_NOOWNERZORDER or WinUser.SWP_FRAMECHANGED
                    )
                    frame?.extendedState = Frame.MAXIMIZED_BOTH
                } else {
                    val r = if (saved.wasMaximized) saved.placement.rcNormalPosition else saved.rect
                    u32.SetWindowPos(
                        hwnd,
                        null,
                        r.left,
                        r.top,
                        (r.right - r.left).coerceAtLeast(320),
                        (r.bottom - r.top).coerceAtLeast(240),
                        WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE or
                            WinUser.SWP_NOOWNERZORDER or WinUser.SWP_FRAMECHANGED
                    )
                }
                window.invalidate()
                window.validate()
                window.repaint()
                true
            }
        }.getOrDefault(false)
    }

    fun clearFullscreenStateIfStale(window: Window) {
        val currentPtr = runCatching { Native.getWindowPointer(window) }.getOrNull() ?: return
        if (savedFullscreenState != null && savedFullscreenState?.hwndPointer != currentPtr) {
            savedFullscreenState = null
        }
    }

    fun applyDarkTitleBar(window: Window, dark: Boolean) {
        runCatching {
            val hwnd = WinDef.HWND(Native.getWindowPointer(window))
            val flag = IntByReference(if (dark) 1 else 0)
            dwmapi?.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, flag, 4)
        }
    }

    private val powerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-power-state").apply { isDaemon = true }
    }
    @Volatile
    private var sleepInhibited = false

    /**
     * Routes all SetThreadExecutionState acquire & release calls through a single owning thread
     * because Win32 execution state flags are thread-scoped.
     */
    fun setSleepInhibited(inhibit: Boolean) {
        if (sleepInhibited == inhibit) return
        sleepInhibited = inhibit
        powerExecutor.submit {
            runCatching {
                val flags = if (inhibit) (ES_CONTINUOUS or ES_DISPLAY_REQUIRED or ES_SYSTEM_REQUIRED) else ES_CONTINUOUS
                kernel32?.SetThreadExecutionState(flags)
            }
        }
    }

    fun releaseSleepInhibitionBlocking() {
        sleepInhibited = false
        runCatching {
            powerExecutor.submit {
                runCatching { kernel32?.SetThreadExecutionState(ES_CONTINUOUS) }
            }.get(500, TimeUnit.MILLISECONDS)
        }
    }

    /** Updates Windows Taskbar progress indicator via ITaskbarList3 COM vtable. */
    fun updateTaskbarProgress(window: Window?, positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        if (window == null) return
        runCatching {
            val hwnd = Native.getWindowPointer(window) ?: return
            val tb = getOrInitTaskbarList3() ?: return
            val vtable = tb.getPointer(0)
            // ITaskbarList3 vtable slots: 9 = SetProgressValue(this, hwnd, ullCompleted, ullTotal), 10 = SetProgressState(this, hwnd, tbpFlags)
            val setProgressValue = JnaFunction.getFunction(vtable.getPointer(9L * Native.POINTER_SIZE), JnaFunction.ALT_CONVENTION)
            val setProgressState = JnaFunction.getFunction(vtable.getPointer(10L * Native.POINTER_SIZE), JnaFunction.ALT_CONVENTION)
            if (durationMs <= 0L) {
                setProgressState.invokeInt(arrayOf(tb, hwnd, TBPF_NOPROGRESS))
            } else {
                setProgressState.invokeInt(arrayOf(tb, hwnd, if (isPlaying) TBPF_NORMAL else TBPF_PAUSED))
                setProgressValue.invokeInt(arrayOf(tb, hwnd, positionMs.coerceIn(0L, durationMs), durationMs))
            }
        }
    }

    private fun getOrInitTaskbarList3(): Pointer? {
        if (taskbarInitAttempted) return taskbarPtr
        taskbarInitAttempted = true
        return runCatching {
            Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_APARTMENTTHREADED)
            val clsid = Guid.CLSID("{56FDF344-FD6D-11d0-958A-006097C9A090}")
            val iid = Guid.IID("{EA1AFB91-9E28-4B86-90E9-9E9F8A5EEFAF}")
            val out = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(clsid, null, 1, iid, out)
            if (COMUtils.SUCCEEDED(hr) && out.value != null) {
                val tb = out.value
                val vtable = tb.getPointer(0)
                // Slot 3 = HrInit
                val hrInit = JnaFunction.getFunction(vtable.getPointer(3L * Native.POINTER_SIZE), JnaFunction.ALT_CONVENTION)
                hrInit.invokeInt(arrayOf(tb))
                taskbarPtr = tb
                tb
            } else null
        }.getOrNull()
    }

    @Serializable
    private data class JumpListTaskDescriptor(
        val title: String,
        val description: String,
        val fingerprint: String
    )

    @Serializable
    private data class JumpListPayload(
        val exePath: String,
        val items: List<JumpListTaskDescriptor>
    )

    private val jumpListJson = Json { encodeDefaults = true }
    private val jumpListExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-jumplist").apply { isDaemon = true }
    }
    private val pendingJumpList = AtomicReference<JumpListPayload?>(null)
    @Volatile
    private var lastAppliedJumpList: List<JumpListTaskDescriptor>? = null

    /**
     * Updates Windows Taskbar Jump List ("Continue Watching" items) using a fixed helper script
     * that reads structured JSON from disk (no library metadata ever enters script source),
     * deduplicates identical task lists, clears stale entries when empty, and enforces a timeout.
     */
    fun updateJumpListAsync(items: List<ContinueWatchingCard>) {
        val exePath = resolveKinoExecutablePath() ?: return
        val descriptors = items.take(5).map { item ->
            JumpListTaskDescriptor(
                title = item.title.take(50),
                description = item.subtitleLine.take(60),
                fingerprint = item.fingerprint.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            )
        }
        if (lastAppliedJumpList == descriptors) return
        val payload = JumpListPayload(exePath = exePath, items = descriptors)
        val firstQueued = pendingJumpList.getAndSet(payload) == null
        if (!firstQueued) return

        jumpListExecutor.submit {
            while (true) {
                val next = pendingJumpList.getAndSet(null) ?: break
                if (lastAppliedJumpList == next.items) continue
                runCatching {
                    val scriptFile = ensureJumpListHelperScript() ?: return@runCatching
                    val dataFile = File(AppPaths.cacheDir, "jumplist_data.json")
                    dataFile.parentFile?.mkdirs()
                    dataFile.writeText(jumpListJson.encodeToString(next), Charsets.UTF_8)

                    val proc = ProcessBuilder(
                        "powershell.exe",
                        "-NoProfile",
                        "-NonInteractive",
                        "-ExecutionPolicy",
                        "Bypass",
                        "-WindowStyle",
                        "Hidden",
                        "-STA",
                        "-File",
                        scriptFile.absolutePath,
                        "-DataFile",
                        dataFile.absolutePath
                    )
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start()

                    val finished = proc.waitFor(12, TimeUnit.SECONDS)
                    if (!finished) {
                        proc.destroyForcibly()
                    } else if (proc.exitValue() == 0) {
                        lastAppliedJumpList = next.items
                    }
                }
            }
        }
    }

    private fun ensureJumpListHelperScript(): File? {
        val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("scripts/update_jumplist.ps1")
            ?: return null
        val bytes = stream.use { it.readBytes() }
        val target = File(AppPaths.cacheDir, "update_jumplist.ps1")
        target.parentFile?.mkdirs()
        if (!target.isFile || !target.readBytes().contentEquals(bytes)) {
            target.writeBytes(bytes)
        }
        return target
    }

    fun resolveKinoExecutablePath(): String? {
        val jpkg = System.getProperty("jpackage.app-path")?.takeIf { File(it).isFile }
        if (jpkg != null) return jpkg
        val localExe = File(AppPaths.appInstallDir, "Kino.exe")
        if (localExe.isFile) return localExe.absolutePath
        return null
    }

    /** Registers optional "Open with Kino" HKCU entries without hijacking user defaults. */
    fun registerOpenWithAssociations(): Result<String> = runCatching {
        val exe = resolveKinoExecutablePath()
            ?: error("Run from packaged Kino.exe to register Open with Kino.")
        val base = "Software\\Classes"
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID", "", "Kino Video")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID\\DefaultIcon")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID\\DefaultIcon", "", "\"$exe\",0")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID\\shell\\open\\command")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\$PROG_ID\\shell\\open\\command", "", "\"$exe\" \"%1\"")

        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$base\\Applications\\Kino.exe\\shell\\open\\command")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\Applications\\Kino.exe\\shell\\open\\command", "", "\"$exe\" \"%1\"")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\Applications\\Kino.exe", "FriendlyAppName", "Kino")

        for (ext in VIDEO_EXTS) {
            Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$base\\$ext\\OpenWithProgids")
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$base\\$ext\\OpenWithProgids", PROG_ID, "")
        }
        "Registered \"Open with Kino\" for ${VIDEO_EXTS.size} video formats (existing defaults untouched)."
    }

    fun unregisterOpenWithAssociations(): Result<String> = runCatching {
        val base = "Software\\Classes"
        for (ext in VIDEO_EXTS) {
            runCatching {
                Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, "$base\\$ext\\OpenWithProgids", PROG_ID)
            }
        }
        deleteKeyTree("$base\\$PROG_ID")
        deleteKeyTree("$base\\Applications\\Kino.exe")
        "Removed \"Open with Kino\" registry entries."
    }

    fun isOpenWithRegistered(): Boolean = runCatching {
        Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, "Software\\Classes\\$PROG_ID\\shell\\open\\command")
    }.getOrDefault(false)

    fun openDefaultAppsSettings(): Result<String> = runCatching {
        if (!isOpenWithRegistered()) {
            registerOpenWithAssociations().getOrThrow()
        }
        ProcessBuilder("explorer.exe", "ms-settings:defaultapps").start()
        "Opened Windows Default Apps — select Kino for your video types."
    }

    /**
     * Registers per-user (HKCU, no admin) magnet: URI and .torrent file capabilities so Kino appears
     * cleanly in Windows Default Apps. Never modifies or hacks Windows UserChoice hashes.
     */
    fun registerTorrentHandlers(): Result<String> = runCatching {
        val exe = resolveKinoExecutablePath()
            ?: error("Run from packaged Kino.exe to register magnet: and .torrent handlers.")
        val classes = "Software\\Classes"

        // 1. magnet: protocol ProgId
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID", "", "URL:Magnet Protocol")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID", "URL Protocol", "")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID\\DefaultIcon")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID\\DefaultIcon", "", "\"$exe\",0")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID\\shell\\open\\command")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$MAGNET_PROG_ID\\shell\\open\\command", "", "\"$exe\" \"%1\"")

        // Also register HKCU\Software\Classes\magnet fallback for apps invoking ShellExecute directly
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\magnet")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\magnet", "", "URL:Magnet Protocol")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\magnet", "URL Protocol", "")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\magnet\\DefaultIcon")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\magnet\\DefaultIcon", "", "\"$exe\",0")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\magnet\\shell\\open\\command")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\magnet\\shell\\open\\command", "", "\"$exe\" \"%1\"")

        // 2. .torrent file ProgId + OpenWithProgids
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID", "", "BitTorrent File")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID\\DefaultIcon")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID\\DefaultIcon", "", "\"$exe\",0")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID\\shell\\open\\command")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\$TORRENT_PROG_ID\\shell\\open\\command", "", "\"$exe\" \"%1\"")
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$classes\\.torrent\\OpenWithProgids")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$classes\\.torrent\\OpenWithProgids", TORRENT_PROG_ID, "")

        // 3. Proper Windows RegisteredApplications Capabilities (shows Kino in Default Apps UI)
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, CAPABILITIES_KEY)
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, CAPABILITIES_KEY, "ApplicationName", "Kino")
        Advapi32Util.registrySetStringValue(
            WinReg.HKEY_CURRENT_USER,
            CAPABILITIES_KEY,
            "ApplicationDescription",
            "Offline media player with built-in BitTorrent downloads"
        )
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$CAPABILITIES_KEY\\URLAssociations")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$CAPABILITIES_KEY\\URLAssociations", "magnet", MAGNET_PROG_ID)
        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "$CAPABILITIES_KEY\\FileAssociations")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "$CAPABILITIES_KEY\\FileAssociations", ".torrent", TORRENT_PROG_ID)

        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, "Software\\RegisteredApplications")
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, "Software\\RegisteredApplications", "Kino", CAPABILITIES_KEY)

        "Registered Kino for magnet: links and .torrent files. Pick Kino in Windows Default Apps to make it default."
    }

    fun unregisterTorrentHandlers(): Result<String> = runCatching {
        val classes = "Software\\Classes"
        runCatching {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, "$classes\\.torrent\\OpenWithProgids", TORRENT_PROG_ID)
        }
        runCatching {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, "Software\\RegisteredApplications", "Kino")
        }
        deleteKeyTree("$classes\\$MAGNET_PROG_ID")
        deleteKeyTree("$classes\\$TORRENT_PROG_ID")
        deleteKeyTree(CAPABILITIES_KEY)
        "Removed Kino magnet: and .torrent registrations."
    }

    fun isTorrentHandlersRegistered(): Boolean = runCatching {
        Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, "$CAPABILITIES_KEY\\URLAssociations")
    }.getOrDefault(false)

    fun openTorrentDefaultAppsSettings(): Result<String> = runCatching {
        if (!isTorrentHandlersRegistered()) {
            registerTorrentHandlers().getOrThrow()
        }
        ProcessBuilder("explorer.exe", "ms-settings:defaultapps").start()
        "Opened Windows Default Apps — search for Kino and assign MAGNET and .torrent."
    }

    fun readClipboardText(): String? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            clipboard.getData(DataFlavor.stringFlavor) as? String
        } else null
    }.getOrNull()

    private fun deleteKeyTree(path: String) {
        runCatching {
            if (!Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, path)) return
            val children = Advapi32Util.registryGetKeys(WinReg.HKEY_CURRENT_USER, path)
            for (c in children) deleteKeyTree("$path\\$c")
            Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, path)
        }
    }

    fun openFolderInExplorer(dir: File) {
        runCatching {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(dir)
            else ProcessBuilder("explorer.exe", dir.absolutePath).start()
        }
    }

    fun installDragAndDrop(window: Window, onDroppedFiles: (List<File>) -> Unit) {
        window.dropTarget = object : DropTarget() {
            override fun drop(evt: DropTargetDropEvent) {
                runCatching {
                    evt.acceptDrop(DnDConstants.ACTION_COPY)
                    @Suppress("UNCHECKED_CAST")
                    val files = evt.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                    if (!files.isNullOrEmpty()) onDroppedFiles(files)
                    evt.dropComplete(true)
                }.onFailure { evt.dropComplete(false) }
            }
        }
    }

    fun pickFolder(parent: Frame?, title: String = "Choose video folder"): File? {
        runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        val chooser = JFileChooser().apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        return if (chooser.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }

    fun pickFile(parent: Frame?, title: String, extensions: Set<String>? = null): File? {
        val dlg = FileDialog(parent, title, FileDialog.LOAD)
        if (!extensions.isNullOrEmpty()) {
            dlg.file = extensions.joinToString(";") { "*.$it" }
        }
        dlg.isVisible = true
        val dir = dlg.directory ?: return null
        val name = dlg.file ?: return null
        return File(dir, name)
    }

    fun pickSaveFile(parent: Frame?, title: String, defaultName: String): File? {
        val dlg = FileDialog(parent, title, FileDialog.SAVE)
        dlg.file = defaultName
        dlg.isVisible = true
        val dir = dlg.directory ?: return null
        val name = dlg.file ?: return null
        return File(dir, name)
    }
}

/**
 * Global Windows Media Key listener (Play/Pause, Next, Previous, Stop) using Win32 RegisterHotKey
 * on a lightweight background message pump thread. Zero overhead, works even when Kino is unfocused!
 */
class WindowsMediaKeyListener(
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrev: () -> Unit,
    private val onStop: () -> Unit
) {
    private val lock = Any()
    private var thread: Thread? = null
    @Volatile private var running = false

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            thread = Thread({
                val registeredIds = mutableListOf<Int>()
                var user32: User32? = null
                try {
                    val u32 = User32.INSTANCE
                    user32 = u32
                    val WM_HOTKEY = 0x0312
                    val hotkeys = listOf(
                        1 to 0xB3, // VK_MEDIA_PLAY_PAUSE
                        2 to 0xB0, // VK_MEDIA_NEXT_TRACK
                        3 to 0xB1, // VK_MEDIA_PREV_TRACK
                        4 to 0xB2  // VK_MEDIA_STOP
                    )

                    for ((id, vk) in hotkeys) {
                        if (runCatching { u32.RegisterHotKey(null, id, 0, vk) }.getOrDefault(false)) {
                            registeredIds.add(id)
                        }
                    }
                    if (registeredIds.isEmpty()) return@Thread

                    val msg = com.sun.jna.platform.win32.WinUser.MSG()
                    while (running) {
                        if (u32.PeekMessage(msg, null, WM_HOTKEY, WM_HOTKEY, 1)) {
                            when (msg.wParam.toInt()) {
                                1 -> onPlayPause()
                                2 -> onNext()
                                3 -> onPrev()
                                4 -> onStop()
                            }
                        } else {
                            Thread.sleep(60)
                        }
                    }
                } catch (_: Throwable) {
                    // Best-effort media key listener
                } finally {
                    val u32 = user32
                    if (u32 != null) {
                        for (id in registeredIds) {
                            runCatching { u32.UnregisterHotKey(null, id) }
                        }
                    }
                    synchronized(lock) {
                        if (thread === Thread.currentThread()) {
                            thread = null
                            running = false
                        }
                    }
                }
            }, "kino-media-keys").apply { isDaemon = true; start() }
        }
    }

    fun stop() {
        val t = synchronized(lock) {
            running = false
            thread
        }
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(250L) }
        }
    }
}

/**
 * Single-instance IPC over loopback so opening a video via "Open with Kino", clicking a
 * Jump List item, or launching a magnet forwards to the running Kino window.
 *
 * Build-aware: if a launch comes from a different build ID (e.g. after upgrading), it sends
 * `QUIT_FOR_UPGRADE` to the older running instance, waits for it to exit cleanly, and takes over.
 */
class SingleInstanceBridge(private val dataDir: File = AppPaths.dataDir) {
    private val portFile = File(dataDir, "instance.port")
    private var server: ServerSocket? = null

    private fun readInstanceInfo(): Pair<Int, String?>? {
        if (!portFile.isFile) return null
        val raw = runCatching { portFile.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        if (raw.isBlank()) return null
        val parts = raw.split("|", limit = 2)
        val port = parts[0].toIntOrNull() ?: return null
        val buildId = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
        return port to buildId
    }

    private fun sendRaw(port: Int, payload: String): Boolean = runCatching {
        Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
            sock.soTimeout = 1000
            sock.getOutputStream().bufferedWriter(Charsets.UTF_8).use { w ->
                w.write(payload)
                w.newLine()
                w.flush()
            }
        }
        true
    }.getOrDefault(false)

    private fun isPortAlive(port: Int): Boolean = runCatching {
        Socket(InetAddress.getLoopbackAddress(), port).use { true }
    }.getOrDefault(false)

    fun trySendToExistingInstance(payload: String): Boolean {
        val (port, _) = readInstanceInfo() ?: return false
        return sendRaw(port, payload)
    }

    /**
     * Coordinates startup with an already-running instance:
     * - Same buildId: forwards [payload] and returns `true` (caller should exit).
     * - Different (or legacy/missing) buildId: requests `QUIT_FOR_UPGRADE`, waits up to 3s for exit,
     *   and returns `false` so the new build takes over cleanly.
     * - No live listener: cleans stale portFile and returns `false`.
     */
    fun coordinateWithExistingInstance(myBuildId: String, payload: String): Boolean {
        val (port, existingBuildId) = readInstanceInfo() ?: return false
        if (existingBuildId == myBuildId) {
            return sendRaw(port, payload)
        }
        if (!sendRaw(port, "QUIT_FOR_UPGRADE")) {
            runCatching { portFile.delete() }
            return false
        }
        // Wait up to 3s for the older instance to persist state and close its socket
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            if (!portFile.isFile || !isPortAlive(port)) break
            runCatching { Thread.sleep(100) }
        }
        return false
    }

    fun startServer(buildId: String = BuildInfo.BUILD_ID, onMessage: (String) -> Unit) {
        runCatching {
            val srv = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
            server = srv
            portFile.parentFile?.mkdirs()
            portFile.writeText("${srv.localPort}|$buildId", Charsets.UTF_8)
            Thread({
                while (!srv.isClosed) {
                    runCatching {
                        srv.accept().use { client ->
                            val line = client.getInputStream().bufferedReader(Charsets.UTF_8).readLine()
                            if (!line.isNullOrBlank()) onMessage(line)
                        }
                    }
                }
            }, "kino-ipc").apply { isDaemon = true; start() }
        }
    }

    fun close() {
        runCatching { server?.close() }
        runCatching { portFile.delete() }
    }
}

/**
 * Lightweight Windows System Tray icon so Kino can keep active torrent downloads running
 * quietly in the background when the user chooses "Keep in tray" on window close.
 */
class KinoSystemTray(
    private val onRestore: () -> Unit,
    private val onQuit: () -> Unit
) {
    private var trayIcon: TrayIcon? = null

    fun show(tooltip: String = "Kino — Downloads running in background"): Boolean {
        if (!SystemTray.isSupported()) return false
        if (trayIcon != null) {
            trayIcon?.toolTip = tooltip
            return true
        }
        return runCatching {
            val iconUrl = Thread.currentThread().contextClassLoader.getResource("icons/kino-32.png")
                ?: Thread.currentThread().contextClassLoader.getResource("icons/kino-64.png")
            val image = if (iconUrl != null) {
                Toolkit.getDefaultToolkit().getImage(iconUrl)
            } else {
                java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            }
            val menu = PopupMenu().apply {
                add(MenuItem("Open Kino").apply { addActionListener { onRestore() } })
                addSeparator()
                add(MenuItem("Pause & Quit").apply { addActionListener { onQuit() } })
            }
            val icon = TrayIcon(image, tooltip, menu).apply {
                isImageAutoSize = true
                addActionListener { onRestore() }
            }
            SystemTray.getSystemTray().add(icon)
            trayIcon = icon
            true
        }.getOrDefault(false)
    }

    fun hide() {
        val icon = trayIcon ?: return
        trayIcon = null
        runCatching { SystemTray.getSystemTray().remove(icon) }
    }
}
