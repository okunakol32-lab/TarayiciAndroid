package com.tarayici.app.video

import android.media.MediaMetadataRetriever
import com.tarayici.app.quality.PhotoProcessor
import com.tarayici.app.quality.Sharpness
import java.io.File

/** Videoyu eşit zaman dilimlerine böler, her dilimin en net karesini JPEG yapar. */
class VideoFrameExtractor(private val processor: PhotoProcessor = PhotoProcessor()) {
    fun extract(video: File, dir: File, count: Int, f35: Int?, candidates: Int = 3): List<File> {
        val retriever = MediaMetadataRetriever()
        val result = mutableListOf<File>()
        try {
            retriever.setDataSource(video.path)
            val duration = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            val slot = duration * 1000 / count // mikrosaniye
            val stamp = System.currentTimeMillis()
            for (i in 0 until count) {
                val best = (0 until candidates).mapNotNull { k ->
                    retriever.getFrameAtTime(
                        i * slot + k * slot / candidates, MediaMetadataRetriever.OPTION_CLOSEST)
                }.map { it to Sharpness.of(it) }.maxByOrNull { it.second } ?: continue
                val file = File(dir, "vid_${stamp}_%03d.jpg".format(i))
                processor.save(processor.scaled(best.first), file, f35)
                result += file
            }
        } finally {
            retriever.release()
        }
        return result
    }
}
