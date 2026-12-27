package com.tarayici.app.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt

/** CameraX: arka ana kamera, 1.0x zoom, AE/AF/AWB kilidi, fotoğraf ve video. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraController(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val view: PreviewView,
) {
    private val main = ContextCompat.getMainExecutor(context)
    private val analysisThread = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    val isRecording get() = recording != null

    /** Video modunda analiz yerine video bağlanır (her telefon dördünü birden desteklemez). */
    fun start(analyzer: ImageAnalysis.Analyzer, video: Boolean, onBound: () -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val ratio43 = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            val preview = Preview.Builder().setResolutionSelector(ratio43.build())
                .setTargetRotation(Surface.ROTATION_0).build()
            preview.setSurfaceProvider(view.surfaceProvider)
            view.scaleType = PreviewView.ScaleType.FIT_CENTER

            val useCases = mutableListOf<androidx.camera.core.UseCase>(preview)
            imageCapture = null
            videoCapture = null
            if (video) {
                val recorder = Recorder.Builder()
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                    .setQualitySelector(QualitySelector.from(Quality.FHD)).build()
                videoCapture = VideoCapture.withOutput(recorder).also { useCases += it }
            } else {
                imageCapture = ImageCapture.Builder()
                    .setResolutionSelector(ratio43.build())
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .setTargetRotation(Surface.ROTATION_0) // CameraX JPEG kaydeder (HEIC değil)
                    .build().also { useCases += it }
                val small = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                useCases += ImageAnalysis.Builder().setResolutionSelector(small)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build().also { it.setAnalyzer(analysisThread, analyzer) }
            }
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    owner, CameraSelector.DEFAULT_BACK_CAMERA, *useCases.toTypedArray())
                camera?.cameraControl?.setZoomRatio(1.0f) // zoom arayüzü yok: hep 1.0x
                onBound()
            } catch (e: Exception) {
                android.util.Log.e("Tarayici", "Kamera açılamadı", e)
                android.widget.Toast.makeText(context, "Kamera açılamadı: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }, main)
    }

    /** Kilit: önce merkeze bir kez odaklan (otomatik iptal kapalı), sonra AE ve AWB'yi dondur. */
    fun setLocked(lock: Boolean, done: (Boolean) -> Unit) {
        val cam = camera ?: return done(false)
        val control = Camera2CameraControl.from(cam.cameraControl)
        if (!lock) {
            control.clearCaptureRequestOptions()
            cam.cameraControl.cancelFocusAndMetering()
            return done(true)
        }
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
            .disableAutoCancel().build()
        val future = cam.cameraControl.startFocusAndMetering(action)
        future.addListener({
            val focused = runCatching { future.get().isFocusSuccessful }.getOrDefault(false)
            if (!focused) return@addListener done(false)
            control.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build()
            )
            done(true)
        }, main)
    }

    /** 35 mm eşdeğeri odak. PC tarafı ölçüm doğruluğu için EXIF'ten okur. */
    fun focal35(aspect: Double): Int? {
        val info = Camera2CameraInfo.from(camera?.cameraInfo ?: return null)
        val focal = info.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val sensor = info.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        // Sensörün kullanılan bölümü (kırpma en-boy oranına göre)
        var w = sensor.width.toDouble()
        var h = sensor.height.toDouble()
        if (w / h > aspect) w = h * aspect else h = w / aspect
        return (focal * 43.27 / hypot(w, h)).roundToInt()
    }

    fun takePhoto(file: File, onError: (String) -> Unit, onSaved: () -> Unit) {
        val capture = imageCapture ?: return onError("Kamera hazır değil")
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(), main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) = onSaved()
                override fun onError(e: ImageCaptureException) = onError(e.message ?: "bilinmiyor")
            })
    }

    fun startRecording(file: File, seconds: Int, done: (Boolean) -> Unit) {
        val capture = videoCapture ?: return done(false)
        val options = FileOutputOptions.Builder(file).build()
        recording = capture.output.prepareRecording(context, options).start(main) { event ->
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                handler.removeCallbacksAndMessages(null)
                done(!event.hasError())
            }
        }
        handler.postDelayed({ stopRecording() }, seconds * 1000L)
    }

    fun stopRecording() {
        recording?.stop()
    }
}
