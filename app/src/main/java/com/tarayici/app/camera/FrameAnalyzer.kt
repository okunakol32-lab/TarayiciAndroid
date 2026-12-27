package com.tarayici.app.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.Objdetect

/** Canlı önizlemede DICT_4X4_50 işaretleyici arar (saniyede en çok ~5 kez). */
class FrameAnalyzer(private val onResult: (Boolean) -> Unit) : ImageAnalysis.Analyzer {
    private val detector by lazy {
        ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
    }
    private var last = 0L

    override fun analyze(image: ImageProxy) {
        image.use {
            val now = System.currentTimeMillis()
            if (now - last < 200) return
            last = now
            // YUV'nin ilk düzlemi zaten gri görüntüdür
            val plane = it.planes[0]
            val buffer = plane.buffer
            val data = ByteArray(it.width * it.height)
            for (row in 0 until it.height) {
                buffer.position(row * plane.rowStride)
                buffer.get(data, row * it.width, it.width)
            }
            val gray = Mat(it.height, it.width, CvType.CV_8UC1)
            gray.put(0, 0, data)
            val corners = ArrayList<Mat>()
            val ids = Mat()
            detector.detectMarkers(gray, corners, ids)
            onResult(!ids.empty())
            corners.forEach(Mat::release)
            ids.release()
            gray.release()
        }
    }
}
