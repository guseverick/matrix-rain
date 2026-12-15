// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Half
import android.util.Log
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max

private const val TAG = "MatrixRenderer"

private fun checkGl(where: String) {
    var err = GLES30.glGetError()
    while (err != GLES30.GL_NO_ERROR) {
        Log.e(TAG, "GL error at $where: 0x${Integer.toHexString(err)}")
        err = GLES30.glGetError()
    }
}

private const val PYRAMID_HEIGHT = 5
private const val BLOOM_SIZE = 0.4f
private const val HIGH_PASS_THRESHOLD = 0.1f
// Direction, speed, cell size, palette, bloom strength are user-configurable —
// see Settings.kt (SharedPreferences) and SettingsActivity, loaded below.

/** Direct port of matrixrain/renderer/buffers.py: PassFBO/PingPong, using raw GLES30 calls
 * instead of moderngl. No text layer in this v1 (see the project plan) — hasText stays false,
 * a small zero texture is still bound every frame so the shader's declared sampler stays valid. */
private class PassFBO(val width: Int, val height: Int, halfFloat: Boolean, linear: Boolean) {
    val texture: Int
    val fbo: Int

    init {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        texture = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        val filter = if (linear) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (halfFloat) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        }

        val fb = IntArray(1)
        GLES30.glGenFramebuffers(1, fb, 0)
        fbo = fb[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texture, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "framebuffer incomplete: 0x${Integer.toHexString(status)} ($width x $height, halfFloat=$halfFloat)")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun clear() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    fun release() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
    }
}

private class PingPong(width: Int, height: Int) {
    private val pairs = arrayOf(
        PassFBO(width, height, halfFloat = true, linear = false),
        PassFBO(width, height, halfFloat = true, linear = false),
    )
    private var front = 0

    init {
        pairs[0].clear()
        pairs[1].clear()
    }

    val frontFbo get() = pairs[front].fbo
    val frontTexture get() = pairs[front].texture
    val backTexture get() = pairs[1 - front].texture
    fun swap() { front = 1 - front }
    fun release() { pairs.forEach { it.release() } }
}

/** Compiled program + cached uniform locations, mirroring engine.py's `_set()` pattern
 * (set a uniform only if the shader actually declared it — GLES drops unused ones too). */
private class Program(vertSrc: String, fragSrc: String) {
    val id: Int
    private val locations = HashMap<String, Int>()

    init {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, vs)
        GLES30.glAttachShader(id, fs)
        GLES30.glLinkProgram(id)
        val status = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(id)
            Log.e(TAG, "program link failed: $log")
        } else {
            Log.i(TAG, "program linked ok, id=$id")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
    }

    private fun compile(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "shader compile failed (type=$type): ${GLES30.glGetShaderInfoLog(shader)}\n--- source ---\n$src")
        } else {
            Log.i(TAG, "shader compiled ok (type=$type, ${src.length} chars)")
        }
        return shader
    }

    private fun loc(name: String): Int = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    fun setFloat(name: String, v: Float) { val l = loc(name); if (l >= 0) GLES30.glUniform1f(l, v) }
    fun setInt(name: String, v: Int) { val l = loc(name); if (l >= 0) GLES30.glUniform1i(l, v) }
    fun setBool(name: String, v: Boolean) = setInt(name, if (v) 1 else 0)
    fun setVec2(name: String, x: Float, y: Float) { val l = loc(name); if (l >= 0) GLES30.glUniform2f(l, x, y) }
    fun setVec3(name: String, x: Float, y: Float, z: Float) { val l = loc(name); if (l >= 0) GLES30.glUniform3f(l, x, y, z) }
}

private const val PALETTE_SIZE = 2048

class MatrixRenderer(private val context: Context) : GLSurfaceView.Renderer {
    private var settings = MatrixSettings.load(context)

    private lateinit var introProg: Program
    private lateinit var raindropProg: Program
    private lateinit var symbolProg: Program
    private lateinit var effectProg: Program
    private lateinit var rainProg: Program
    private lateinit var highpassProg: Program
    private lateinit var blurProg: Program
    private lateinit var combineProg: Program
    private lateinit var paletteProg: Program

    private lateinit var introBuf: PingPong
    private lateinit var raindropBuf: PingPong
    private lateinit var symbolBuf: PingPong
    private lateinit var effectBuf: PingPong
    private lateinit var primary: PassFBO
    private var highpassPyramid = arrayOf<PassFBO>()
    private var hblurPyramid = arrayOf<PassFBO>()
    private var vblurPyramid = arrayOf<PassFBO>()
    private lateinit var bloomOut: PassFBO
    private var bloomEnabled = true

    private var atlasTexture = 0
    private var atlasGrid = floatArrayOf(8f, 18f)
    private var atlasSize = floatArrayOf(512f, 1152f)
    private var glyphSequenceLength = 57f
    private var charMap: Map<Char, Int> = emptyMap()
    private var textTexture = 0
    private var textLayer: TextLayer? = null
    private var hasTextEver = false

    private var paletteTexture = 0
    private var vao = IntArray(1)

    private var width = 0
    private var height = 0
    private var gridW = 1
    private var gridH = 1
    private var simColumns = 1
    private var simRows = 1
    private var uvOffset = floatArrayOf(0f, 0f)
    private var uvScale = floatArrayOf(1f, 1f)

    private var tick = 0f
    private var startTime = System.nanoTime()
    private var lastFrameT = 0f

    // --- setup ---

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i(TAG, "onSurfaceCreated: GL_VERSION=${GLES30.glGetString(GLES30.GL_VERSION)} GL_RENDERER=${GLES30.glGetString(GLES30.GL_RENDERER)}")
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        val vert = readAsset("shaders/fullscreen.vert.glsl")
        introProg = Program(vert, readAsset("shaders/intro.frag.glsl"))
        raindropProg = Program(vert, readAsset("shaders/raindrop.frag.glsl"))
        symbolProg = Program(vert, readAsset("shaders/symbol.frag.glsl"))
        effectProg = Program(vert, readAsset("shaders/effect.frag.glsl"))
        rainProg = Program(vert, readAsset("shaders/rain.frag.glsl"))
        highpassProg = Program(vert, readAsset("shaders/highpass.frag.glsl"))
        blurProg = Program(vert, readAsset("shaders/blur.frag.glsl"))
        combineProg = Program(vert, readAsset("shaders/combine.frag.glsl"))
        paletteProg = Program(vert, readAsset("shaders/palette.frag.glsl"))
        checkGl("after program setup")

        GLES30.glGenVertexArrays(1, vao, 0)
        Log.i(TAG, "vao=${vao[0]}")

        loadAtlas()
        checkGl("after atlas load")

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        textTexture = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTexture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        // Sized properly (to the world grid) in allocate() once gridW/gridH are known.
        checkGl("after text texture setup")
        Log.i(TAG, "onSurfaceCreated done")
    }

    private fun readAsset(path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun loadAtlas() {
        val json = JSONObject(context.assets.open("atlas.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
        val grid = json.getJSONArray("grid")
        atlasGrid = floatArrayOf(grid.getInt(0).toFloat(), grid.getInt(1).toFloat())

        val charMapJson = json.getJSONObject("char_map")
        val cm = HashMap<Char, Int>()
        val keys = charMapJson.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k.length == 1) cm[k[0]] = charMapJson.getInt(k)
        }
        charMap = cm
        Log.i(TAG, "charMap loaded: ${charMap.size} glyphs")

        val bitmap = BitmapFactory.decodeStream(context.assets.open("atlas_combined.png"))
        atlasSize = floatArrayOf(bitmap.width.toFloat(), bitmap.height.toFloat())
        // regl (and our desktop port) load with flipY: true — flip vertically to match.
        val matrix = android.graphics.Matrix().apply { postScale(1f, -1f) }
        val flipped = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        atlasTexture = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, flipped, 0)
        flipped.recycle()
        bitmap.recycle()
    }

    private fun buildPalette() {
        val stops = stopsForPalette(settings.paletteName, settings.rainCustomColor).sortedBy { it[0] }
        val buf = ByteBuffer.allocateDirect(PALETTE_SIZE * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until PALETTE_SIZE) {
            val x = i.toFloat() / (PALETTE_SIZE - 1)
            var lo = stops[0]
            var hi = stops[stops.size - 1]
            for (j in 0 until stops.size - 1) {
                if (x >= stops[j][0] && x <= stops[j + 1][0]) {
                    lo = stops[j]; hi = stops[j + 1]; break
                }
            }
            val span = (hi[0] - lo[0]).let { if (it <= 0f) 1f else it }
            val t = ((x - lo[0]) / span).coerceIn(0f, 1f)
            for (c in 0..2) {
                val v = (lo[c + 1] + (hi[c + 1] - lo[c + 1]) * t)
                buf.put((v.coerceIn(0f, 1f) * 255).toInt().toByte())
            }
            buf.put(255.toByte())
        }
        buf.flip()

        if (paletteTexture == 0) {
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            paletteTexture = tex[0]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, PALETTE_SIZE, 1, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
    }

    // --- resize / allocate ---

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        Log.i(TAG, "onSurfaceChanged: ${w}x$h")
        width = w
        height = h
        allocate()
        checkGl("after allocate")
        Log.i(TAG, "allocate done: gridW=$gridW gridH=$gridH simColumns=$simColumns simRows=$simRows")
    }

    /** Called from MainActivity via glView.queueEvent() on every onResume()
     * (including the very first one, before onSurfaceCreated may have run yet
     * — GLSurfaceView's GL thread is async, so guard against that with the
     * ::introProg check) — must run on the GL thread. Re-reads
     * SharedPreferences and re-does everything size/palette-dependent; cheap
     * enough to just always run the full allocate() rather than diffing what
     * changed. On first launch this is a safe no-op: onSurfaceCreated ->
     * onSurfaceChanged will run afterwards and already uses the settings
     * loaded at construction time. */
    fun refreshSettings() {
        if (!::introProg.isInitialized) return
        settings = MatrixSettings.load(context)
        allocate()
    }

    private fun allocate() {
        buildPalette()
        if (::introBuf.isInitialized) {
            introBuf.release(); raindropBuf.release(); symbolBuf.release(); effectBuf.release()
            primary.release()
            highpassPyramid.forEach { it.release() }
            hblurPyramid.forEach { it.release() }
            vblurPyramid.forEach { it.release() }
            bloomOut.release()
            tick = 0f
        }

        gridW = max(1, Math.round(width / settings.cellSize))
        gridH = max(1, Math.round(height / settings.cellSize))
        // horizontal mode transposes: sim columns = world rows, sim rows = world columns.
        if (settings.horizontal) {
            simColumns = gridH
            simRows = gridW
        } else {
            simColumns = gridW
            simRows = gridH
        }
        uvOffset = floatArrayOf(0f, 0f)
        uvScale = floatArrayOf(1f, 1f)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTexture)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, gridW, gridH, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT,
            ByteBuffer.allocateDirect(gridW * gridH * 4 * 2).order(ByteOrder.nativeOrder()))
        hasTextEver = false
        textLayer = TextLayer(
            gridW = gridW, gridH = gridH, charMap = charMap,
            rainSequenceLength = glyphSequenceLength.toInt(),
            quotes = settings.quotes + HeadlineFetcher.cachedHeadlines(context),
            horizontal = settings.horizontal, fallSpeed = 0.3f, animationSpeed = settings.animationSpeed,
        )

        introBuf = PingPong(simColumns, 1)
        raindropBuf = PingPong(simColumns, simRows)
        symbolBuf = PingPong(simColumns, simRows)
        effectBuf = PingPong(simColumns, simRows)

        primary = PassFBO(width, height, halfFloat = true, linear = true)

        bloomEnabled = BLOOM_SIZE > 0f && settings.bloomStrength > 0f
        if (bloomEnabled) {
            highpassPyramid = Array(PYRAMID_HEIGHT) { i ->
                val pw = max(1, (width * BLOOM_SIZE / (1 shl i)).toInt())
                val ph = max(1, (height * BLOOM_SIZE / (1 shl i)).toInt())
                PassFBO(pw, ph, halfFloat = true, linear = true)
            }
            hblurPyramid = Array(PYRAMID_HEIGHT) { i ->
                PassFBO(highpassPyramid[i].width, highpassPyramid[i].height, halfFloat = true, linear = true)
            }
            vblurPyramid = Array(PYRAMID_HEIGHT) { i ->
                PassFBO(highpassPyramid[i].width, highpassPyramid[i].height, halfFloat = true, linear = true)
            }
        } else {
            // Otherwise these three arrays keep pointing at the PassFBOs just
            // released a few lines up (or nothing, on first allocate) — the
            // NEXT allocate() would call release() on them a second time,
            // potentially deleting GL texture/FBO ids that primary/bloomOut
            // below have since recycled.
            highpassPyramid = emptyArray()
            hblurPyramid = emptyArray()
            vblurPyramid = emptyArray()
        }
        bloomOut = PassFBO(width, height, halfFloat = true, linear = true)
        bloomOut.clear()

        setStaticUniforms()
    }

    private fun setStaticUniforms() {
        // glUniform* only affects whichever program is currently active via
        // glUseProgram — must bind each program before setting its uniforms
        // (glGetUniformLocation doesn't need this, but glUniform* does).
        val common = listOf(introProg, raindropProg, symbolProg, effectProg)
        for (p in common) {
            GLES30.glUseProgram(p.id)
            p.setFloat("numColumns", simColumns.toFloat())
            p.setFloat("numRows", simRows.toFloat())
            p.setFloat("animationSpeed", settings.animationSpeed)
            p.setFloat("fallSpeed", 0.3f)
            p.setFloat("raindropLength", 0.75f)
            p.setFloat("brightnessDecay", 1.0f)
            p.setFloat("cycleSpeed", 0.03f)
            p.setFloat("cycleFrameSkip", 1f)
            p.setBool("loops", false)
            p.setBool("skipIntro", false)
            p.setFloat("glyphSequenceLength", glyphSequenceLength)
        }
        GLES30.glUseProgram(effectProg.id)
        effectProg.setBool("hasThunder", false)
        effectProg.setInt("rippleType", -1)
        effectProg.setFloat("rippleScale", 30f)
        effectProg.setFloat("rippleSpeed", 0.2f)
        effectProg.setFloat("rippleThickness", 0.2f)
        effectProg.setFloat("glyphHeightToWidth", 1.0f)

        val p = rainProg
        GLES30.glUseProgram(p.id)
        p.setFloat("numColumns", simColumns.toFloat())
        p.setFloat("numRows", simRows.toFloat())
        p.setFloat("animationSpeed", settings.animationSpeed)
        p.setFloat("baseContrast", 1.1f)
        p.setFloat("baseBrightness", -0.5f)
        p.setVec2("glyphTextureGridSize", atlasGrid[0], atlasGrid[1])
        p.setBool("isolateCursor", true)
        p.setFloat("msdfPxRange", 4.0f)
        p.setVec2("glyphMSDFSize", atlasSize[0], atlasSize[1])
        p.setVec2("worldGrid", gridW.toFloat(), gridH.toFloat())
        p.setVec2("uvOffset", uvOffset[0], uvOffset[1])
        p.setVec2("uvScale", uvScale[0], uvScale[1])
        p.setBool("horizontal", settings.horizontal)
        p.setFloat("textBrightness", 0.9f)
        p.setFloat("scrambleBrightness", 0.55f)
        p.setFloat("fadeBrightness", 0.3f)

        GLES30.glUseProgram(highpassProg.id)
        highpassProg.setFloat("highPassThreshold", HIGH_PASS_THRESHOLD)
        GLES30.glUseProgram(combineProg.id)
        combineProg.setFloat("bloomStrength", settings.bloomStrength)

        val pal = paletteProg
        GLES30.glUseProgram(pal.id)
        pal.setFloat("ditherMagnitude", 0.05f)
        pal.setVec3("backgroundColor", 0f, 0f, 0f)
        pal.setVec3("cursorColor", 0.756f, 1.0f, 0.46f)
        pal.setFloat("cursorIntensity", 2.0f)
        when (settings.textColorMode) {
            TEXT_COLOR_MODE_AUTO -> {
                val hero = paletteHeroColor(settings.paletteName, settings.rainCustomColor)
                pal.setVec3("textColor", hero[0], hero[1], hero[2])
            }
            TEXT_COLOR_MODE_CUSTOM -> {
                val tc = settings.textColor
                pal.setVec3("textColor", android.graphics.Color.red(tc) / 255f,
                            android.graphics.Color.green(tc) / 255f, android.graphics.Color.blue(tc) / 255f)
            }
            else -> {
                // A specific preset name, independent of the rain's own palette.
                val hero = paletteHeroColor(settings.textColorMode, settings.rainCustomColor)
                pal.setVec3("textColor", hero[0], hero[1], hero[2])
            }
        }
        pal.setFloat("textIntensity", 1.0f)
    }

    // --- render ---

    private fun runPass(prog: Program, fbo: Int, fboW: Int, fboH: Int, samplers: Map<String, Int>, t: Float, extra: (() -> Unit)? = null) {
        GLES30.glUseProgram(prog.id)
        var unit = 0
        for ((name, tex) in samplers) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            prog.setInt(name, unit)
            unit++
        }
        prog.setFloat("time", t)
        prog.setFloat("tick", tick)
        extra?.invoke()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, fboW, fboH)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    override fun onDrawFrame(gl: GL10?) {
        val t = (System.nanoTime() - startTime) / 1_000_000_000f
        val dt = (t - lastFrameT).coerceIn(0f, 0.25f) // clamp huge gaps (app backgrounded, etc.)
        lastFrameT = t
        tick += 1f
        if (tick <= 3f) Log.i(TAG, "onDrawFrame tick=$tick t=$t width=$width height=$height")

        val textArray = textLayer?.tick(t, dt)
        if (textArray != null) {
            hasTextEver = true
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTexture)
            val buf = ByteBuffer.allocateDirect(textArray.size * 2).order(ByteOrder.nativeOrder())
            for (v in textArray) buf.putShort(Half.toHalf(v))
            buf.flip()
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, gridW, gridH,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, buf)
        }

        runPass(introProg, introBuf.frontFbo, simColumns, 1,
            mapOf("previousIntroState" to introBuf.backTexture), t)
        runPass(raindropProg, raindropBuf.frontFbo, simColumns, simRows,
            mapOf("previousRaindropState" to raindropBuf.backTexture, "introState" to introBuf.frontTexture), t)
        runPass(symbolProg, symbolBuf.frontFbo, simColumns, simRows,
            mapOf("previousSymbolState" to symbolBuf.backTexture, "raindropState" to raindropBuf.frontTexture), t)
        runPass(effectProg, effectBuf.frontFbo, simColumns, simRows,
            mapOf("previousEffectState" to effectBuf.backTexture, "raindropState" to raindropBuf.frontTexture), t)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, primary.fbo)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        runPass(rainProg, primary.fbo, width, height, mapOf(
            "raindropState" to raindropBuf.frontTexture,
            "symbolState" to symbolBuf.frontTexture,
            "effectState" to effectBuf.frontTexture,
            "glyphMSDF" to atlasTexture,
            "textState" to textTexture,
        ), t, extra = { rainProg.setBool("hasText", hasTextEver) })

        if (bloomEnabled) {
            for (i in 0 until PYRAMID_HEIGHT) {
                val src = if (i == 0) primary.texture else highpassPyramid[i - 1].texture
                runPass(highpassProg, highpassPyramid[i].fbo, highpassPyramid[i].width, highpassPyramid[i].height,
                    mapOf("tex" to src), t)
                val vw = highpassPyramid[i].width.toFloat()
                val vh = highpassPyramid[i].height.toFloat()
                runPass(blurProg, hblurPyramid[i].fbo, hblurPyramid[i].width, hblurPyramid[i].height,
                    mapOf("tex" to highpassPyramid[i].texture), t, extra = {
                        blurProg.setFloat("width", vh); blurProg.setFloat("height", vw)
                        blurProg.setVec2("direction", 1f, 0f)
                    })
                runPass(blurProg, vblurPyramid[i].fbo, vblurPyramid[i].width, vblurPyramid[i].height,
                    mapOf("tex" to hblurPyramid[i].texture), t, extra = {
                        blurProg.setFloat("width", vh); blurProg.setFloat("height", vw)
                        blurProg.setVec2("direction", 0f, 1f)
                    })
            }
            runPass(combineProg, bloomOut.fbo, bloomOut.width, bloomOut.height, mapOf(
                "pyr_0" to vblurPyramid[0].texture, "pyr_1" to vblurPyramid[1].texture,
                "pyr_2" to vblurPyramid[2].texture, "pyr_3" to vblurPyramid[3].texture,
                "pyr_4" to vblurPyramid[4].texture,
            ), t)
        }

        GLES30.glUseProgram(paletteProg.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, primary.texture)
        paletteProg.setInt("tex", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomOut.texture)
        paletteProg.setInt("bloomTex", 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, paletteTexture)
        paletteProg.setInt("paletteTex", 2)
        paletteProg.setFloat("time", t)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        introBuf.swap(); raindropBuf.swap(); symbolBuf.swap(); effectBuf.swap()
        if (tick <= 3f) checkGl("end of onDrawFrame tick=$tick")
    }
}
