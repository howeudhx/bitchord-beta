package com.music.bitchord.ui.update3d

import android.app.ActivityManager
import android.content.Context
import android.opengl.Matrix
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.filament.Engine
import com.google.android.filament.LightManager
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.ModelViewer
import java.nio.ByteBuffer

/**
 * One of the three scenes, as data: the model, the sun and how fast it turns.
 *
 * Kept apart from the view so the gate can pick a scene before a GL context
 * exists, and so the drawn fallback can use the same palette.
 */
internal data class SceneSpec(
    val asset: String,
    /** Where the sun comes from, in scene space. */
    val sunDirection: FloatArray,
    val sunColor: FloatArray,
    val sunIntensity: Float,
    /** A point light at the middle of the model, for the glowing releases. */
    val coreColor: FloatArray? = null,
    val coreIntensity: Float = 0f,
    /** Degrees per second the model turns. */
    val turn: Float = 4f,
    /** How high the camera sits above the model's centre, in radii. */
    val eyeLift: Float = 0.45f,
)

internal object Scenes {
    /** Studio light on matte and glass: the stable channel. */
    val stable = SceneSpec(
        asset = "update3d/stable.glb",
        sunDirection = floatArrayOf(0.35f, -0.85f, -0.4f),
        sunColor = floatArrayOf(1f, 0.94f, 0.88f),
        sunIntensity = 62_000f,
        turn = 3.5f,
    )

    /** Emissive helix over a glowing core: the beta channel. */
    val beta = SceneSpec(
        asset = "update3d/beta.glb",
        sunDirection = floatArrayOf(-0.3f, -0.9f, -0.2f),
        sunColor = floatArrayOf(0.55f, 0.62f, 1f),
        sunIntensity = 38_000f,
        coreColor = floatArrayOf(0.25f, 0.85f, 1f),
        coreIntensity = 26_000f,
        turn = 11f,
        eyeLift = 0.30f,
    )

    /** Moon over water, fog at the horizon: the nightly channel. */
    val nightly = SceneSpec(
        asset = "update3d/nightly.glb",
        sunDirection = floatArrayOf(-0.55f, -0.36f, -0.75f),
        sunColor = floatArrayOf(0.72f, 0.80f, 1f),
        sunIntensity = 46_000f,
        coreColor = floatArrayOf(0.55f, 0.68f, 1f),
        coreIntensity = 6_000f,
        turn = 0.8f,
        eyeLift = 0.10f,
    )
}

/**
 * Whether this device should draw a GL scene at all.
 *
 * A low-RAM phone, a driver older than GLES 3.0 or a system that asked for less
 * motion gets the drawn backdrop instead — the gate stays readable either way.
 */
internal fun sceneSupported(context: Context, reduceMotion: Boolean): Boolean {
    if (reduceMotion) return false
    return try {
        val am = context.getSystemService(ActivityManager::class.java)
        when {
            am == null -> true
            am.isLowRamDevice -> false
            else -> am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
        }
    } catch (t: Throwable) {
        false
    }
}

/**
 * The moving picture on an update screen: a real GLB, lit by a real sun, turning
 * slowly. Falls back to [fallback] when there is no surface or the model cannot
 * be read, so a broken driver can never leave the gate blank.
 */
@Composable
internal fun UpdateSceneBackdrop(
    spec: SceneSpec,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var available by remember(spec.asset) { mutableStateOf(sceneSupported(context, reduceMotion)) }

    if (!available) {
        fallback()
        return
    }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            UpdateSceneView(viewContext).apply {
                listener = object : UpdateSceneView.Listener {
                    override fun onSceneFailed(reason: String) {
                        Log.w("UpdateScene", "drawn backdrop instead: $reason")
                        available = false
                    }
                }
                show(spec)
            }
        },
        update = { it.show(spec) },
    )
}

/**
 * A SurfaceView with a Filament engine behind it.
 *
 * [ModelViewer] owns the swap chain, camera, render loop and touch handling, so
 * this class only hands it a model, a light and the engine's lifetime.
 */
internal class UpdateSceneView(context: Context) : SurfaceView(context) {

    internal interface Listener {
        fun onSceneFailed(reason: String)
    }

    var listener: Listener? = null

    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private var engine: Engine? = null
    private var viewer: ModelViewer? = null
    private var spec: SceneSpec? = null
    private var loaded: String? = null
    private var basedOn: String? = null
    private var turning: Int = 0
    private var coreLight: Int = 0
    private var angle = 0f
    private var lastFrameNanos = 0L
    private val rotation = FloatArray(16)

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val current = viewer ?: return
            val step = if (lastFrameNanos == 0L) 0f else (frameTimeNanos - lastFrameNanos) / 1e9f
            lastFrameNanos = frameTimeNanos
            angle = (angle + step * (spec?.turn ?: 0f)) % 360f
            val transforms = engine?.transformManager
            if (turning != 0 && transforms != null) {
                Matrix.setRotateM(rotation, 0, angle, 0f, 1f, 0f)
                transforms.setTransform(turning, rotation)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun show(next: SceneSpec) {
        spec = next
        val current = viewer ?: return
        applyLighting(current, next)
        if (loaded != next.asset) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            lastFrameNanos = 0L
            if (load(current, next)) Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (engine != null) return
        try {
            val created = Engine.create()
            val modelViewer = ModelViewer(this, created, uiHelper)
            modelViewer.view.toneMapping = View.ToneMapping.ACES
            modelViewer.view.antiAliasing = View.AntiAliasing.FXAA
            engine = created
            viewer = modelViewer
            uiHelper.attachTo(this)
            spec?.let { next ->
                applyLighting(modelViewer, next)
                if (load(modelViewer, next)) {
                    Choreographer.getInstance().postFrameCallback(frameCallback)
                }
            }
        } catch (t: Throwable) {
            Log.w("UpdateScene", "no GL scene here", t)
            listener?.onSceneFailed(t.message ?: "gl")
        }
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        lastFrameNanos = 0L
        uiHelper.detach()
        viewer = null
        engine?.destroy()
        engine = null
        loaded = null
        basedOn = null
        turning = 0
        coreLight = 0
        super.onDetachedFromWindow()
    }

    private fun load(current: ModelViewer, next: SceneSpec): Boolean {
        val bytes = try {
            context.assets.open(next.asset).use { it.readBytes() }
        } catch (t: Throwable) {
            listener?.onSceneFailed("${next.asset}: ${t.message}")
            return false
        }
        return try {
            val buffer = ByteBuffer.allocateDirect(bytes.size).apply {
                put(bytes)
                rewind()
            }
            current.loadModelGlb(buffer)
            val asset = current.asset
                ?: throw IllegalStateException("${next.asset} did not produce a Filament asset")
            val transforms = engine?.transformManager
                ?: throw IllegalStateException("engine is gone")
            turning = transforms.getInstance(asset.root)
            angle = 0f
            Matrix.setRotateM(rotation, 0, 0f, 0f, 1f, 0f)
            transforms.setTransform(turning, rotation)
            if (basedOn != next.asset) {
                placeCamera(current, next)
                basedOn = next.asset
            }
            loaded = next.asset
            true
        } catch (t: Throwable) {
            Log.w("UpdateScene", "cannot load ${next.asset}", t)
            listener?.onSceneFailed(t.message ?: "load")
            false
        }
    }

    /** Frames the model from its own bounds, so no asset can arrive off-screen. */
    private fun placeCamera(current: ModelViewer, next: SceneSpec) {
        val box = current.asset?.boundingBox ?: return
        val centre = box.center
        val half = box.halfExtent
        val radius = maxOf(half[0], half[1], half[2]).coerceAtLeast(0.4f)
        val distance = radius * 3.2f
        current.camera.lookAt(
            (centre[0] + distance * 0.28).toDouble(),
            (centre[1] + radius * next.eyeLift).toDouble(),
            (centre[2] + distance).toDouble(),
            centre[0].toDouble(),
            centre[1].toDouble(),
            centre[2].toDouble(),
            0.0,
            1.0,
            0.0,
        )
    }

    private fun applyLighting(current: ModelViewer, next: SceneSpec) {
        val lights = engine?.lightManager ?: return
        val sun = current.light
        if (sun != 0) {
            val instance = lights.getInstance(sun)
            lights.setDirection(instance, next.sunDirection[0], next.sunDirection[1], next.sunDirection[2])
            lights.setColor(instance, next.sunColor[0], next.sunColor[1], next.sunColor[2])
            lights.setIntensity(instance, next.sunIntensity, 120f)
        }
        val colour = next.coreColor ?: return
        if (coreLight == 0) {
            val created = engine ?: return
            val entity = created.entityManager.create()
            LightManager.Builder(LightManager.Type.POINT)
                .color(colour[0], colour[1], colour[2])
                .intensity(next.coreIntensity, 90f)
                .position(0f, 0.55f, 0f)
                .falloff(8f)
                .build(created, entity)
            current.scene.addEntity(entity)
            coreLight = entity
            return
        }
        val instance = lights.getInstance(coreLight)
        lights.setColor(instance, colour[0], colour[1], colour[2])
        lights.setIntensity(instance, next.coreIntensity, 90f)
    }
}
