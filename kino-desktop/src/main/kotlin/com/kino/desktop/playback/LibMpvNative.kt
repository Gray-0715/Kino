package com.kino.desktop.playback

import com.kino.desktop.data.local.AppPaths
import com.sun.jna.*
import com.sun.jna.ptr.DoubleByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference

/**
 * Shared JNA bindings for bundled libmpv-2.dll (x86_64 Windows).
 * Supports both OpenGL GPU render API (zero-airspace Compose integration)
 * and SW render API (headless thumbnail extraction + non-GL fallback).
 */
interface LibMpvNative : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_observe_property(ctx: Pointer, replyUserdata: Long, name: String, format: Int): Int
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer?
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_free(data: Pointer?)
    fun mpv_command(ctx: Pointer, args: Array<String?>): Int
    fun mpv_command_async(ctx: Pointer, replyUserdata: Long, args: Array<String?>): Int
    fun mpv_command_string(ctx: Pointer, args: String): Int
    fun mpv_terminate_destroy(ctx: Pointer)

    fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: MpvRenderUpdateFn?, callbackCtx: Pointer?)
    fun mpv_render_context_update(ctx: Pointer): Long
    fun mpv_render_context_render(ctx: Pointer, params: Pointer): Int
    fun mpv_render_context_report_swap(ctx: Pointer)
    fun mpv_render_context_free(ctx: Pointer)

    interface MpvRenderUpdateFn : Callback {
        fun invoke(cbCtx: Pointer?)
    }

    interface GetProcAddressFn : Callback {
        fun invoke(ctx: Pointer?, name: String): Pointer?
    }

    companion object {
        const val MPV_FORMAT_NONE = 0
        const val MPV_FORMAT_STRING = 1
        const val MPV_FORMAT_OSD_STRING = 2
        const val MPV_FORMAT_FLAG = 3
        const val MPV_FORMAT_INT64 = 4
        const val MPV_FORMAT_DOUBLE = 5

        const val MPV_EVENT_NONE = 0
        const val MPV_EVENT_SHUTDOWN = 1
        const val MPV_EVENT_START_FILE = 6
        const val MPV_EVENT_END_FILE = 7
        const val MPV_EVENT_FILE_LOADED = 8
        const val MPV_EVENT_SEEK = 20
        const val MPV_EVENT_PLAYBACK_RESTART = 21
        const val MPV_EVENT_PROPERTY_CHANGE = 22

        const val MPV_END_FILE_REASON_EOF = 0
        const val MPV_END_FILE_REASON_STOP = 2
        const val MPV_END_FILE_REASON_QUIT = 3
        const val MPV_END_FILE_REASON_ERROR = 4

        const val MPV_RENDER_PARAM_INVALID = 0
        const val MPV_RENDER_PARAM_API_TYPE = 1
        const val MPV_RENDER_PARAM_OPENGL_INIT_PARAMS = 2
        const val MPV_RENDER_PARAM_OPENGL_FBO = 3
        const val MPV_RENDER_PARAM_FLIP_Y = 4
        const val MPV_RENDER_PARAM_SW_SIZE = 17
        const val MPV_RENDER_PARAM_SW_FORMAT = 18
        const val MPV_RENDER_PARAM_SW_STRIDE = 19
        const val MPV_RENDER_PARAM_SW_POINTER = 20

        @Volatile
        private var cached: LibMpvNative? = null

        fun loadOrNull(): LibMpvNative? {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val path = AppPaths.resolveLibMpvPath() ?: return null
                return runCatching {
                    Native.load(path, LibMpvNative::class.java).also { cached = it }
                }.getOrNull()
            }
        }

        fun getPropString(lib: LibMpvNative, handle: Pointer, name: String): String? {
            val p = lib.mpv_get_property_string(handle, name) ?: return null
            return try {
                p.getString(0, "UTF-8")
            } finally {
                lib.mpv_free(p)
            }
        }

        fun getPropDouble(lib: LibMpvNative, handle: Pointer, name: String): Double? {
            val ref = DoubleByReference()
            return if (lib.mpv_get_property(handle, name, MPV_FORMAT_DOUBLE, ref.pointer) >= 0) ref.value else null
        }

        fun getPropLong(lib: LibMpvNative, handle: Pointer, name: String): Long? {
            val ref = LongByReference()
            return if (lib.mpv_get_property(handle, name, MPV_FORMAT_INT64, ref.pointer) >= 0) ref.value else null
        }

        fun getPropFlag(lib: LibMpvNative, handle: Pointer, name: String): Boolean? {
            val ref = IntByReference()
            return if (lib.mpv_get_property(handle, name, MPV_FORMAT_FLAG, ref.pointer) >= 0) ref.value != 0 else null
        }

        fun setPropDouble(lib: LibMpvNative, handle: Pointer, name: String, value: Double): Int {
            val ref = DoubleByReference(value)
            return lib.mpv_set_property(handle, name, MPV_FORMAT_DOUBLE, ref.pointer)
        }

        fun setPropFlag(lib: LibMpvNative, handle: Pointer, name: String, value: Boolean): Int {
            val ref = IntByReference(if (value) 1 else 0)
            return lib.mpv_set_property(handle, name, MPV_FORMAT_FLAG, ref.pointer)
        }
    }
}

@Structure.FieldOrder("get_proc_address", "get_proc_address_ctx")
open class MpvOpenglInitParams : Structure() {
    @JvmField var get_proc_address: LibMpvNative.GetProcAddressFn? = null
    @JvmField var get_proc_address_ctx: Pointer? = null
}

@Structure.FieldOrder("fbo", "w", "h", "internal_format")
open class MpvOpenglFbo : Structure() {
    @JvmField var fbo: Int = 0
    @JvmField var w: Int = 0
    @JvmField var h: Int = 0
    @JvmField var internal_format: Int = 0
}

@Structure.FieldOrder("type", "data")
open class MpvRenderParam : Structure() {
    @JvmField var type: Int = 0
    @JvmField var data: Pointer? = null
}

@Structure.FieldOrder("event_id", "error", "reply_userdata", "data")
open class MpvEvent : Structure {
    @JvmField var event_id: Int = 0
    @JvmField var error: Int = 0
    @JvmField var reply_userdata: Long = 0L
    @JvmField var data: Pointer? = null

    constructor() : super()
    constructor(p: Pointer) : super(p) {
        read()
    }
}

@Structure.FieldOrder("name", "format", "data")
open class MpvEventProperty : Structure {
    @JvmField var name: String? = null
    @JvmField var format: Int = 0
    @JvmField var data: Pointer? = null

    constructor() : super()
    constructor(p: Pointer) : super(p) {
        read()
    }
}
