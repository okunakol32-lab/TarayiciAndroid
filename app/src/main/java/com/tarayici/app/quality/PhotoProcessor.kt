package com.tarayici.app.quality

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** Netlik ölçümü (Laplacian varyansı). */
object Sharpness {
    fun of(bitmap: Bitmap): Double {
        val rgba = Mat()
        val gray = Mat()
        val lap = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        // Ölçüm her zaman aynı boyutta yapılır ki değerler karşılaştırılabilsin
        val scale = 1000.0 / max(gray.cols(), gray.rows())
        Imgproc.resize(gray, gray, Size(), scale, scale, Imgproc.INTER_AREA)
        Imgproc.Laplacian(gray, lap, CvType.CV_64F)
        val mean = MatOfDouble()
        val std = MatOfDouble()
        Core.meanStdDev(lap, mean, std)
        val value = std.toArray()[0].let { it * it }
        listOf(rgba, gray, lap, mean, std).forEach(Mat::release)
        return value
    }
}

/** Yönü piksellere uygular, küçültür, JPEG %92 yazar ve odak bilgisini EXIF'e ekler. */
class PhotoProcessor(private val maxSide: Int = 2048, private val quality: Int = 92) {
    data class Result(val sharpness: Double, val blurry: Boolean)

    private val history = mutableListOf<Double>()

    fun reset() = synchronized(history) { history.clear() }

    fun process(input: File, output: File, f35: Int?): Result {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(input.path, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val source = BitmapFactory.decodeFile(
            input.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("JPEG okunamadı")

        val matrix = Matrix()
        val scale = minOf(1f, maxSide.toFloat() / max(source.width, source.height))
        matrix.postScale(scale, scale)
        matrix.postRotate(ExifInterface(input).rotationDegrees.toFloat())
        val bitmap = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        save(bitmap, output, f35)

        val value = Sharpness.of(bitmap)
        val blurry = synchronized(history) {
            // Eşik dokuya bağlıdır: mutlak alt sınır + oturum ortancasının yarısı
            val median = history.sorted().getOrNull(history.size / 2) ?: 0.0
            val bad = value < max(25.0, median * 0.5)
            if (!bad) history.add(value)
            bad
        }
        return Result(value, blurry)
    }

    fun save(bitmap: Bitmap, output: File, f35: Int?) {
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (f35 != null) {
            ExifInterface(output).apply {
                setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, f35.toString())
                saveAttributes()
            }
        }
    }

    fun scaled(bitmap: Bitmap): Bitmap {
        val s = minOf(1f, maxSide.toFloat() / max(bitmap.width, bitmap.height))
        return Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * s).roundToInt(), (bitmap.height * s).roundToInt(), true)
    }
}
