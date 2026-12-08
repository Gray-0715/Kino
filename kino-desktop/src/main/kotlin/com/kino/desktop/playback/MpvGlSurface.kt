package com.kino.desktop.playback

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Function as JnaFunction
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.CompletableDeferred
import org.jetbrains.skia.*
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.util.concurrent.atomic.AtomicBoolean

private interface OpenGL32Lib : Library {
    fun wglGetCurrentContext(): Pointer?
    fun wglGetProcAddress(name: String): Pointer?
    fun glGenTextures(n: Int, textures: IntByReference)
    fun glDeleteTextures(n: Int, textures: IntByReference)
    fun glBindTexture(target: Int, texture: Int)
    fun glTexImage2D(
        target: Int, level: Int, internalFormat: Int,
        width: Int, height: Int, border: Int,
        format: Int, type: Int, pixels: Pointer?
    )
    fun glTexParameteri(target: Int, pname: Int, param: Int)
    fun glGetIntegerv(pname: Int, params: IntByReference)
}

private interface Kernel32Gl : Library {
    fun GetModuleHandleA(moduleName: String): Pointer?
    fun GetProcAddress(hModule: Pointer, procName: String): Pointer?
}

data class SkikoGlHandles(val contextHandler: Any, val directContext: DirectContext?)

object SkikoGlBridge {
    private fun findSkiaLayer(c: Component): SkiaLayer? {
        if (c is SkiaLayer) return c
        if (c is Container) {
            for (child in c.components) {
                findSkiaLayer(child)?.let { return it }
            }
        }
        return null
    }

    fun extractHandles(window: ComposeWindow): SkikoGlHandles? {
        val skiaLayer = findSkiaLayer(window) ?: return null
        return runCatching {
            val rmField = SkiaLayer::class.java.getDeclaredField("redrawerManager").apply { isAccessible = true }
            val rm = rmField.get(skiaLayer) ?: return null
            val redrawer = rm.javaClass.getMethod("getRedrawer").invoke(rm) ?: return null
            val chField = redrawer.javaClass.getDeclaredField("contextHandler").apply { isAccessible = true }
            val ch = chField.get(redrawer) ?: return null
            var cls: Class<*>? = ch.javaClass
            var dc: DirectContext? = null
            while (cls != null) {
                val f = runCatching { cls.getDeclaredField("context") }.getOrNull()
                if (f != null) {
                    f.isAccessible = true
                    dc = f.get(ch) as? DirectContext
                    break
                }
                cls = cls.superclass
            }
            SkikoGlHandles(ch, dc)
        }.getOrNull()
    }

    fun extractSurface(contextHandler: Any): Surface? {
        var cls: Class<*>? = contextHandler.javaClass
        while (cls != null) {
            val f = runCatching { cls.getDeclaredField("surface") }.getOrNull()
            if (f != null) {
                f.isAccessible = true
                return f.get(contextHandler) as? Surface
            }
            cls = cls.superclass
        }
        return null
    }
}

/**
 * Production zero-airspace libmpv video renderer inside Compose Desktop / Skiko.
 * Primary path: OpenGL FBO texture adopted directly into Skiko DirectContext (100% GPU).
 * Fallback path: MPV_RENDER_API_TYPE_SW into Skia Bitmap if WGL OpenGL is unavailable.
 */
class MpvVideoRenderer(
    private val lib: LibMpvNative,
    private val mpvHandle: Pointer,
    private val onReady: () -> Unit,
    private val onNewFrame: () -> Unit,
    private val forceSoftwareRender: Boolean = false
) {
    private val gl32: OpenGL32Lib? = if (forceSoftwareRender) null else runCatching { Native.load("opengl32", OpenGL32Lib::class.java) }.getOrNull()
    private val k32: Kernel32Gl? = if (forceSoftwareRender) null else runCatching { Native.load("kernel32", Kernel32Gl::class.java) }.getOrNull()
    private val glModule: Pointer? = k32?.GetModuleHandleA("opengl32.dll")

    private var renderCtx: Pointer? = null
    private var usingSoftwareRender: Boolean = forceSoftwareRender
    private var consecutiveFboFailures: Int = 0

    // OpenGL FBO resources
    private var fboId: Int = 0
    private var texId: Int = 0
    private var texOwnedBySkia: Boolean = false
    private var fboW: Int = 0
    private var fboH: Int = 0
    private var skiaImage: Image? = null

    private var fnGenFramebuffers: JnaFunction? = null
    private var fnDeleteFramebuffers: JnaFunction? = null
    private var fnBindFramebuffer: JnaFunction? = null
    private var fnFramebufferTexture2D: JnaFunction? = null
    private var fnCheckFramebufferStatus: JnaFunction? = null

    // SW fallback resources
    private var swBuffer: Memory? = null
    private var swW: Int = 0
    private var swH: Int = 0
    private var swBitmap: Bitmap? = null

    private var apiTypeMem: Memory? = null
    private var initParamsStruct: MpvOpenglInitParams? = null
    private var fboStruct = MpvOpenglFbo()
    private val flipYRef = IntByReference(0)

    private val renderLock = Any()
    private val disposeStarted = AtomicBoolean(false)
    private val disposedDeferred = CompletableDeferred<Unit>()
    val disposeRequested = AtomicBoolean(false)
    val isDisposed: Boolean
        get() = disposedDeferred.isCompleted
    @Volatile var renderedFrames: Long = 0L
        private set
    @Volatile var isGlMode: Boolean = false
        private set

    fun requestDispose() {
        disposeRequested.set(true)
    }

    /**
     * If no mpv render context was ever created (e.g. headless test or player never rendered),
     * claims disposal immediately under [renderLock] so shutdown does not wait for a render frame.
     */
    fun disposeIfNeverInitialized(): Boolean = synchronized(renderLock) {
        if (disposeStarted.get()) return true
        if (renderCtx == null) {
            if (disposeStarted.compareAndSet(false, true)) {
                swBitmap?.close()
                swBitmap = null
                swBuffer = null
                disposedDeferred.complete(Unit)
            }
            return true
        }
        false
    }

    /**
     * Software render contexts are not bound to a thread-local WGL context, so if the UI canvas
     * is already unmounted, SW teardown may run safely under [renderLock].
     */
    fun disposeSwOffThreadIfNeeded(): Boolean = synchronized(renderLock) {
        if (isGlMode) return false
        if (disposeStarted.get()) return true
        disposeOnRenderThreadLocked()
        true
    }

    suspend fun awaitDisposed() {
        disposedDeferred.await()
    }

    private val getProcAddressCb = object : LibMpvNative.GetProcAddressFn {
        override fun invoke(ctx: Pointer?, name: String): Pointer? {
            val g = gl32 ?: return null
            val p = g.wglGetProcAddress(name)
            if (p != null) {
                val addr = Pointer.nativeValue(p)
                if (addr != 0L && addr != 1L && addr != 2L && addr != 3L && addr != -1L) return p
            }
            return glModule?.let { k32?.GetProcAddress(it, name) }
        }
    }

    private val updateCb = object : LibMpvNative.MpvRenderUpdateFn {
        override fun invoke(cbCtx: Pointer?) {
            if (!disposeRequested.get() && !disposeStarted.get()) {
                onNewFrame()
            }
        }
    }

    private fun ensureInitialized(directContext: DirectContext?): Boolean {
        if (renderCtx != null) return true
        if (disposeRequested.get() || disposeStarted.get()) return false

        val g = gl32
        if (!forceSoftwareRender && !usingSoftwareRender && directContext != null && g != null && g.wglGetCurrentContext() != null) {
            if (initOpenGl()) {
                isGlMode = true
                usingSoftwareRender = false
                consecutiveFboFailures = 0
                onReady()
                return true
            }
        }

        // Automatic software render fallback (zero airspace even without WGL or after persistent FBO failure)
        if (initSoftware()) {
            isGlMode = false
            usingSoftwareRender = true
            onReady()
            return true
        }
        return false
    }

    private fun switchFromGlToSoftwareLocked(): Boolean {
        releaseGlFboLocked()
        val oldCtx = renderCtx
        renderCtx = null
        if (oldCtx != null) {
            runCatching { lib.mpv_render_context_set_update_callback(oldCtx, null, null) }
            runCatching { lib.mpv_render_context_free(oldCtx) }
        }
        isGlMode = false
        usingSoftwareRender = true
        consecutiveFboFailures = 0
        return initSoftware()
    }

    private fun initOpenGl(): Boolean {
        val genPtr = getProcAddressCb.invoke(null, "glGenFramebuffers") ?: return false
        val delPtr = getProcAddressCb.invoke(null, "glDeleteFramebuffers") ?: return false
        val bindPtr = getProcAddressCb.invoke(null, "glBindFramebuffer") ?: return false
        val tex2dPtr = getProcAddressCb.invoke(null, "glFramebufferTexture2D") ?: return false
        val checkPtr = getProcAddressCb.invoke(null, "glCheckFramebufferStatus") ?: return false

        fnGenFramebuffers = JnaFunction.getFunction(genPtr)
        fnDeleteFramebuffers = JnaFunction.getFunction(delPtr)
        fnBindFramebuffer = JnaFunction.getFunction(bindPtr)
        fnFramebufferTexture2D = JnaFunction.getFunction(tex2dPtr)
        fnCheckFramebufferStatus = JnaFunction.getFunction(checkPtr)

        apiTypeMem = Memory(7).apply { setString(0, "opengl") }
        initParamsStruct = MpvOpenglInitParams().apply {
            get_proc_address = getProcAddressCb
            get_proc_address_ctx = null
            write()
        }

        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(3) as Array<MpvRenderParam>
        params[0].type = LibMpvNative.MPV_RENDER_PARAM_API_TYPE
        params[0].data = apiTypeMem
        params[1].type = LibMpvNative.MPV_RENDER_PARAM_OPENGL_INIT_PARAMS
        params[1].data = initParamsStruct!!.pointer
        params[2].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
        params[2].data = null
        params.forEach { it.write() }

        val outPtr = PointerByReference()
        val rc = lib.mpv_render_context_create(outPtr, mpvHandle, params[0].pointer)
        if (rc < 0 || outPtr.value == null) return false

        renderCtx = outPtr.value
        lib.mpv_render_context_set_update_callback(renderCtx!!, updateCb, null)
        return true
    }

    private fun initSoftware(): Boolean {
        apiTypeMem = Memory(3).apply { setString(0, "sw") }
        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
        params[0].type = LibMpvNative.MPV_RENDER_PARAM_API_TYPE
        params[0].data = apiTypeMem
        params[1].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
        params[1].data = null
        params.forEach { it.write() }

        val outPtr = PointerByReference()
        val rc = lib.mpv_render_context_create(outPtr, mpvHandle, params[0].pointer)
        if (rc < 0 || outPtr.value == null) return false

        renderCtx = outPtr.value
        lib.mpv_render_context_set_update_callback(renderCtx!!, updateCb, null)
        return true
    }

    private fun releaseGlFboLocked() {
        if (fboId != 0) {
            runCatching { fnDeleteFramebuffers?.invokeVoid(arrayOf(1, IntByReference(fboId).pointer)) }
            fboId = 0
        }
        val img = skiaImage
        skiaImage = null
        if (img != null) {
            // Skia owns adopted textures and frees the GL texture once deferred GPU work finishes.
            runCatching { img.close() }
        }
        if (texId != 0 && !texOwnedBySkia) {
            runCatching { gl32?.glDeleteTextures(1, IntByReference(texId)) }
        }
        texId = 0
        texOwnedBySkia = false
        fboW = 0
        fboH = 0
    }

    private fun ensureFbo(directContext: DirectContext, w: Int, h: Int): Boolean {
        val g = gl32 ?: return false
        if (w <= 0 || h <= 0) return false
        if (fboId != 0 && texId != 0 && fboW == w && fboH == h && skiaImage != null) return true

        releaseGlFboLocked()

        val prevFbo = IntByReference()
        g.glGetIntegerv(GL_FRAMEBUFFER_BINDING, prevFbo)

        val tRef = IntByReference()
        g.glGenTextures(1, tRef)
        texId = tRef.value
        texOwnedBySkia = false
        if (texId == 0) return false
        g.glBindTexture(GL_TEXTURE_2D, texId)
        g.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        g.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        g.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        g.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        g.glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        g.glBindTexture(GL_TEXTURE_2D, 0)

        val fRef = IntByReference()
        fnGenFramebuffers?.invokeVoid(arrayOf(1, fRef.pointer))
        fboId = fRef.value
        if (fboId == 0) {
            releaseGlFboLocked()
            return false
        }
        fnBindFramebuffer?.invokeVoid(arrayOf(GL_FRAMEBUFFER, fboId))
        fnFramebufferTexture2D?.invokeVoid(arrayOf(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texId, 0))
        val status = fnCheckFramebufferStatus?.invokeInt(arrayOf(GL_FRAMEBUFFER)) ?: 0
        fnBindFramebuffer?.invokeVoid(arrayOf(GL_FRAMEBUFFER, prevFbo.value))
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            releaseGlFboLocked()
            return false
        }

        val backendTex = BackendTexture.makeGL(w, h, false, texId, GL_TEXTURE_2D, GL_RGBA8)
        // mpv with flipY=0 writes top-of-video to GL row 0; Skia SurfaceOrigin.TOP_LEFT maps row 0 to y=0 -> right-side-up.
        val adopted = runCatching {
            Image.adoptTextureFrom(directContext, backendTex, SurfaceOrigin.TOP_LEFT, ColorType.RGBA_8888)
        }.getOrNull()
        if (adopted == null) {
            releaseGlFboLocked()
            return false
        }
        skiaImage = adopted
        texOwnedBySkia = true
        fboW = w
        fboH = h
        return true
    }

    fun render(nativeCanvas: Canvas, directContext: DirectContext?, w: Int, h: Int): Unit = synchronized(renderLock) {
        if (disposeRequested.get()) {
            disposeOnRenderThreadLocked()
            return
        }
        if (disposeStarted.get()) return
        if (w <= 1 || h <= 1) return
        if (!ensureInitialized(directContext)) return
        val ctx = renderCtx ?: return

        if (!usingSoftwareRender && directContext != null && gl32 != null) {
            directContext.flush()
            if (!ensureFbo(directContext, w, h)) {
                consecutiveFboFailures++
                if (consecutiveFboFailures >= MAX_FBO_FAILURES) {
                    if (switchFromGlToSoftwareLocked()) {
                        val swCtx = renderCtx ?: return
                        renderSoftware(nativeCanvas, swCtx, w, h)
                    }
                }
                return
            }
            consecutiveFboFailures = 0

            val prevFbo = IntByReference()
            gl32.glGetIntegerv(GL_FRAMEBUFFER_BINDING, prevFbo)

            fboStruct.fbo = fboId
            fboStruct.w = w
            fboStruct.h = h
            fboStruct.internal_format = GL_RGBA8
            fboStruct.write()
            flipYRef.value = 0

            @Suppress("UNCHECKED_CAST")
            val params = MpvRenderParam().toArray(3) as Array<MpvRenderParam>
            params[0].type = LibMpvNative.MPV_RENDER_PARAM_OPENGL_FBO
            params[0].data = fboStruct.pointer
            params[1].type = LibMpvNative.MPV_RENDER_PARAM_FLIP_Y
            params[1].data = flipYRef.pointer
            params[2].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
            params[2].data = null
            params.forEach { it.write() }

            lib.mpv_render_context_update(ctx)
            val rc = lib.mpv_render_context_render(ctx, params[0].pointer)
            if (rc == 0) {
                renderedFrames++
                lib.mpv_render_context_report_swap(ctx)
            }

            fnBindFramebuffer?.invokeVoid(arrayOf(GL_FRAMEBUFFER, prevFbo.value))
            directContext.resetGLAll()

            skiaImage?.let { img ->
                nativeCanvas.drawImageRect(
                    img,
                    Rect.makeWH(w.toFloat(), h.toFloat()),
                    Rect.makeWH(w.toFloat(), h.toFloat())
                )
            }
        } else {
            renderSoftware(nativeCanvas, ctx, w, h)
        }
    }

    private fun renderSoftware(nativeCanvas: Canvas, ctx: Pointer, w: Int, h: Int) {
        val swStride = w * 4
        if (swBuffer == null || swW != w || swH != h) {
            swBuffer = Memory(swStride.toLong() * h.toLong())
            swBitmap?.close()
            swBitmap = Bitmap().apply {
                allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
            }
            swW = w
            swH = h
        }
        val buf = swBuffer ?: return
        val bmp = swBitmap ?: return

        val sizeMem = Memory(8).apply { setInt(0, w); setInt(4, h) }
        val fmtMem = Memory(5).apply { setString(0, "bgr0") }
        val strideMem = Memory(8).apply { setLong(0, swStride.toLong()) }

        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(5) as Array<MpvRenderParam>
        params[0].type = LibMpvNative.MPV_RENDER_PARAM_SW_SIZE
        params[0].data = sizeMem
        params[1].type = LibMpvNative.MPV_RENDER_PARAM_SW_FORMAT
        params[1].data = fmtMem
        params[2].type = LibMpvNative.MPV_RENDER_PARAM_SW_STRIDE
        params[2].data = strideMem
        params[3].type = LibMpvNative.MPV_RENDER_PARAM_SW_POINTER
        params[3].data = buf
        params[4].type = LibMpvNative.MPV_RENDER_PARAM_INVALID
        params[4].data = null
        params.forEach { it.write() }

        lib.mpv_render_context_update(ctx)
        if (lib.mpv_render_context_render(ctx, params[0].pointer) == 0) {
            renderedFrames++
            bmp.installPixels(buf.getByteArray(0, swStride * h))
            Image.makeFromBitmap(bmp).use { img ->
                nativeCanvas.drawImageRect(
                    img,
                    Rect.makeWH(w.toFloat(), h.toFloat()),
                    Rect.makeWH(w.toFloat(), h.toFloat())
                )
            }
        }
    }

    fun disposeOnRenderThread() = synchronized(renderLock) {
        disposeOnRenderThreadLocked()
    }

    private fun disposeOnRenderThreadLocked() {
        if (!disposeStarted.compareAndSet(false, true)) return
        try {
            releaseGlFboLocked()
            swBitmap?.close()
            swBitmap = null
            swBuffer = null
            val ctx = renderCtx
            renderCtx = null
            if (ctx != null) {
                runCatching { lib.mpv_render_context_set_update_callback(ctx, null, null) }
                runCatching { lib.mpv_render_context_free(ctx) }
            }
        } finally {
            disposedDeferred.complete(Unit)
        }
    }

    companion object {
        private const val MAX_FBO_FAILURES = 3
        private const val GL_TEXTURE_2D = 0x0DE1
        private const val GL_RGBA8 = 0x8058
        private const val GL_RGBA = 0x1908
        private const val GL_UNSIGNED_BYTE = 0x1401
        private const val GL_TEXTURE_MIN_FILTER = 0x2801
        private const val GL_TEXTURE_MAG_FILTER = 0x2800
        private const val GL_TEXTURE_WRAP_S = 0x2802
        private const val GL_TEXTURE_WRAP_T = 0x2803
        private const val GL_LINEAR = 0x2601
        private const val GL_CLAMP_TO_EDGE = 0x812F
        private const val GL_FRAMEBUFFER = 0x8D40
        private const val GL_COLOR_ATTACHMENT0 = 0x8CE0
        private const val GL_FRAMEBUFFER_COMPLETE = 0x8CD5
        private const val GL_FRAMEBUFFER_BINDING = 0x8CA6
    }
}
