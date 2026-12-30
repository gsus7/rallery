package com.winegrower.rallery.faces

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.tasks.await

/** Where the faces of a photo are, in its pixels. More thorough than indexing, as nobody should be missed. */
suspend fun findFaceBoxes(photo: Bitmap): List<RectF> {
    val options = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setMinFaceSize(0.02f)
        .build()
    val detector = FaceDetection.getClient(options)
    try {
        return detector.process(InputImage.fromBitmap(photo, 0)).await().map { RectF(it.boundingBox) }
    } finally {
        detector.close()
    }
}
