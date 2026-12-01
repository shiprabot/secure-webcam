package com.securecam.sender.camera

import androidx.camera.core.ImageProxy
import org.webrtc.JavaI420Buffer
import java.nio.ByteBuffer
import kotlin.math.min

/** Converts CameraX YUV_420_888 (planar or semi-planar) into a WebRTC I420 buffer. */
object YuvConverter {
    fun toI420(img: ImageProxy): JavaI420Buffer {
        val w = img.width
        val h = img.height
        val out = JavaI420Buffer.allocate(w, h)
        val planes = img.planes
        copyPlane(planes[0], out.dataY, out.strideY, w, h)
        copyPlane(planes[1], out.dataU, out.strideU, (w + 1) / 2, (h + 1) / 2)
        copyPlane(planes[2], out.dataV, out.strideV, (w + 1) / 2, (h + 1) / 2)
        return out
    }

    private fun copyPlane(plane: ImageProxy.PlaneProxy, dst: ByteBuffer, dstStride: Int, w: Int, h: Int) {
        val src = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val px = plane.pixelStride
        val rowLen = (w - 1) * px + 1
        val tmp = ByteArray(rowLen)
        for (y in 0 until h) {
            src.position(y * rowStride)
            src.get(tmp, 0, min(rowLen, src.remaining()))
            val o = y * dstStride
            if (px == 1) {
                dst.position(o)
                dst.put(tmp, 0, w)
            } else {
                for (x in 0 until w) dst.put(o + x, tmp[x * px])
            }
        }
    }
}
