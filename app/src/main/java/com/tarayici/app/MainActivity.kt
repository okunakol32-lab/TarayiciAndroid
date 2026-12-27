package com.tarayici.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.tarayici.app.camera.CameraController
import com.tarayici.app.camera.FrameAnalyzer
import com.tarayici.app.databinding.ActivityMainBinding
import com.tarayici.app.net.PcAddress
import com.tarayici.app.net.StatusService
import com.tarayici.app.net.UploadQueue
import com.tarayici.app.quality.PhotoProcessor
import com.tarayici.app.sensor.OrientationTracker
import com.tarayici.app.video.VideoFrameExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import java.io.File

enum class CaptureMode(val label: String) {
    MANUAL("Manuel"), SMART("Akıllı (sabitlenince)"), TIMER("Zamanlı (3 sn)"), VIDEO("Video (25 sn)")
}

/** Yalnızca parçaları birbirine bağlar; kamera, ağ, sensör ve kalite ayrı sınıflardadır. */
class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var camera: CameraController
    private lateinit var tracker: OrientationTracker
    private lateinit var queue: UploadQueue
    private val processor = PhotoProcessor()
    private val handler = Handler(Looper.getMainLooper())

    private var mode = CaptureMode.MANUAL
    private var autoRunning = false
    private var busy = false
    private var shots = 0
    private var lastShotTime = 0L

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasCamera()) startCamera() else toast("Kamera izni olmadan çalışamaz.")
    }

    private val qrScanner = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { ui.editAddress.setText(it); connect() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!OpenCVLoader.initLocal()) toast("OpenCV yüklenemedi.")

        queue = UploadQueue(this)
        camera = CameraController(this, this, ui.preview)
        tracker = OrientationTracker(this) { state ->
            ui.overlay.orientation = state
            autoCapture(state)
        }
        keepAspect()
        setupControls()
        ui.editAddress.setText(PcAddress.load(this))

        val needed = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        if (hasCamera()) startCamera() else permissions.launch(needed.toTypedArray())
        observeStatus()
    }

    override fun onResume() {
        super.onResume()
        tracker.start()
        if (queue.pending() > 0) queue.kick(replace = true)
    }

    override fun onPause() {
        stopAuto()
        camera.stopRecording()
        tracker.stop()
        super.onPause()
    }

    private fun hasCamera() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    private fun startCamera() {
        val analyzer = FrameAnalyzer { found -> runOnUiThread { ui.overlay.markerVisible = found } }
        camera.start(analyzer, video = mode == CaptureMode.VIDEO) {
            ui.checkLock.isChecked = false // yeniden bağlanınca kilit düşer
        }
    }

    /** Kamera alanını 3:4 tutar; böylece hayalet görüntü önizlemeyle birebir örtüşür. */
    private fun keepAspect() {
        val parent = ui.cameraBox.parent as View
        parent.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val w = minOf(v.width, v.height * 3 / 4)
            val lp = ui.cameraBox.layoutParams
            if (lp.width != w) v.post {
                lp.width = w
                lp.height = w * 4 / 3
                ui.cameraBox.layoutParams = lp
            }
        }
    }

    private fun setupControls() {
        ui.buttonConnect.setOnClickListener { connect() }
        ui.buttonQr.setOnClickListener {
            qrScanner.launch(
                ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("PC ekranındaki QR kodu okutun").setBeepEnabled(false)
                    .setOrientationLocked(false)
            )
        }
        ui.spinnerMode.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, CaptureMode.values().map { it.label })
        ui.spinnerMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
                val selected = CaptureMode.values()[position]
                if (selected == mode) return
                val rebind = (selected == CaptureMode.VIDEO) != (mode == CaptureMode.VIDEO)
                stopAuto()
                mode = selected
                ui.buttonShutter.text = if (mode == CaptureMode.MANUAL) "ÇEK" else "BAŞLAT"
                if (rebind && hasCamera()) startCamera()
            }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        ui.checkLock.setOnClickListener {
            val lock = ui.checkLock.isChecked
            camera.setLocked(lock) { ok ->
                ui.checkLock.isChecked = ok && lock
                toast(if (!ok) "Kilitlenemedi" else if (lock) "Odak, pozlama, renk kilitlendi" else "Kilit açıldı")
            }
        }
        ui.checkGhost.setOnCheckedChangeListener { _, on ->
            ui.ghost.visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
        ui.buttonReset.setOnClickListener {
            shots = 0
            tracker.reset()
            processor.reset()
            ui.ghost.setImageDrawable(null)
        }
        ui.buttonShutter.setOnClickListener {
            when (mode) {
                CaptureMode.MANUAL -> takePhoto()
                CaptureMode.VIDEO -> toggleVideo()
                else -> if (autoRunning) stopAuto() else {
                    if (!ui.checkLock.isChecked) toast("Öneri: önce Kilit kutusunu işaretleyin")
                    autoRunning = true
                    ui.buttonShutter.text = "DURDUR"
                }
            }
        }
    }

    private fun stopAuto() {
        autoRunning = false
        if (mode != CaptureMode.MANUAL) ui.buttonShutter.text = "BAŞLAT"
    }

    /** Sensör her güncellendiğinde çağrılır. */
    private fun autoCapture(s: OrientationTracker.State) {
        if (!autoRunning || busy) return
        val now = System.currentTimeMillis()
        val due = when (mode) {
            CaptureMode.TIMER -> now - lastShotTime >= 3000
            // Akıllı: telefon durmuş VE yeni bir açıya geçilmiş olmalı
            CaptureMode.SMART -> s.stable && s.newAngle && now - lastShotTime >= 1200
            else -> false
        }
        if (due) takePhoto()
    }

    private fun takePhoto() {
        if (busy) return
        busy = true
        lastShotTime = System.currentTimeMillis()
        val auto = autoRunning
        val shotAngle = tracker.current()
        val raw = File(cacheDir, "raw_$lastShotTime.jpg")
        camera.takePhoto(raw, onError = { busy = false; toast("Çekim hatası: $it") }) {
            lifecycleScope.launch {
                try {
                    val out = File(cacheDir, "img_$lastShotTime.jpg")
                    val f35 = camera.focal35(4.0 / 3.0)
                    val result = withContext(Dispatchers.Default) { processor.process(raw, out, f35) }
                    when {
                        !result.blurry -> accept(out, shotAngle)
                        auto -> { out.delete(); toast("Bulanık kare atlandı") }
                        else -> askBlurry(out, shotAngle)
                    }
                } catch (e: Exception) {
                    toast("Fotoğraf işlenemedi: ${e.message}")
                } finally {
                    raw.delete()
                    busy = false
                }
            }
        }
    }

    private fun askBlurry(file: File, angle: OrientationTracker.Angle?) {
        AlertDialog.Builder(this)
            .setTitle("Bulanık kare")
            .setMessage("Bu fotoğraf bulanık görünüyor.")
            .setPositiveButton("Sil") { _, _ -> file.delete() }
            .setNegativeButton("Yine de gönder") { _, _ -> accept(file, angle) }
            .setCancelable(false)
            .show()
    }

    private fun accept(file: File, angle: OrientationTracker.Angle?) {
        val small = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 })
        ui.ghost.setImageBitmap(small)
        angle?.let { tracker.mark(it) }
        queue.add(file)
        shots++
    }

    private fun toggleVideo() {
        if (camera.isRecording) return camera.stopRecording()
        val video = File(cacheDir, "scan.mp4")
        ui.buttonShutter.text = "DURDUR"
        camera.startRecording(video, seconds = 25) { ok ->
            ui.buttonShutter.text = "BAŞLAT"
            if (!ok) return@startRecording toast("Video kaydedilemedi")
            busy = true
            toast("En net kareler seçiliyor, bekleyin...")
            lifecycleScope.launch {
                try {
                    val f35 = camera.focal35(16.0 / 9.0)
                    val frames = withContext(Dispatchers.Default) {
                        VideoFrameExtractor().extract(video, cacheDir, count = 36, f35 = f35)
                    }
                    frames.forEach { queue.add(it) }
                    shots += frames.size
                    toast("${frames.size} kare kuyruğa alındı")
                } catch (e: Exception) {
                    toast("Video işlenemedi: ${e.message}")
                } finally {
                    video.delete()
                    busy = false
                }
            }
        }
    }

    private fun connect() {
        val url = PcAddress.normalize(ui.editAddress.text.toString())
        if (url == null) return toast("Adres geçersiz. Örnek: 192.168.1.10")
        ui.editAddress.setText(url)
        PcAddress.save(this, url)
        ContextCompat.startForegroundService(this, StatusService.intent(this))
        queue.kick(replace = true)
    }

    private fun observeStatus() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    StatusService.status.collect { s ->
                        ui.textStatus.text = s.text
                        ui.progress.progress = s.percent
                    }
                }
                while (true) {
                    ui.textCounts.text = "Çekilen: $shots   Kuyrukta: ${queue.pending()}"
                    delay(500)
                }
            }
        }
    }

    private fun toast(text: String) {
        handler.post { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }
}
