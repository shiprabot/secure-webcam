package com.securecam.sender.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.securecam.sender.Preset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** CameraX: Preview (for the UI) + ImageAnalysis (frames that feed WebRTC). Bound to the service lifecycle. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraController(
    private val ctx: Context,
    private val owner: LifecycleOwner,
    private val onFrame: (ImageProxy) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null

    fun bind(back: Boolean, preset: Preset, onBound: (hasTorch: Boolean) -> Unit = {}) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val selector = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                val range = pickFpsRange(p, selector, preset.fps)

                val previewRes = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build()
                val analysisRes = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(preset.width, preset.height), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build()

                val previewBuilder = Preview.Builder().setResolutionSelector(previewRes)
                val analysisBuilder = ImageAnalysis.Builder()
                    .setResolutionSelector(analysisRes)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                if (range != null) {
                    Camera2Interop.Extender(previewBuilder)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                    Camera2Interop.Extender(analysisBuilder)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                }

                val pv = previewBuilder.build()
                pv.setSurfaceProvider(surfaceProvider)
                val analysis = analysisBuilder.build()
                analysis.setAnalyzer(executor) { img ->
                    try { onFrame(img) } finally { img.close() }
                }

                p.unbindAll()
                val cam = p.bindToLifecycle(owner, selector, pv, analysis)
                camera = cam
                preview = pv
                onBound(cam.cameraInfo.hasFlashUnit())
            } catch (e: Exception) {
                onError("Camera error: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    private fun pickFpsRange(p: ProcessCameraProvider, selector: CameraSelector, target: Int): Range<Int>? {
        return try {
            val info = selector.filter(p.availableCameraInfos).firstOrNull() ?: return null
            val ranges = Camera2CameraInfo.from(info)
                .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.toList() ?: return null
            ranges.filter { it.upper >= target }
                .minWithOrNull(compareBy<Range<Int>>({ it.upper - target }, { target - it.lower }))
                ?: ranges.maxByOrNull { it.upper }
        } catch (e: Exception) {
            null
        }
    }

    fun attachPreview(sp: Preview.SurfaceProvider) {
        surfaceProvider = sp
        preview?.setSurfaceProvider(sp)
    }

    fun detachPreview() {
        surfaceProvider = null
        preview?.setSurfaceProvider(null)
    }

    fun setTorch(on: Boolean) {
        camera?.cameraControl?.enableTorch(on)
    }

    fun focus(point: MeteringPoint) {
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        camera?.cameraControl?.startFocusAndMetering(action)
    }

    fun release() {
        runCatching { provider?.unbindAll() }
        executor.shutdown()
    }
}
