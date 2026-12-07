package com.sudhansh6.lumo

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPayQrDecoderTest {
    @Test fun decodesActualQrFromPaddedLuminancePlaneWithoutTouchingTheBufferPosition() {
        val text = "upi://pay?pa=demo@okbank&pn=Test%20Cafe&am=19.00&cu=INR"
        val width = 192
        val stride = 208
        val start = 7
        val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, width)
        // Last-row padding is not necessarily present in CameraX buffers.
        val image = ByteBuffer.allocateDirect(start + (width - 1) * stride + width)
        for (y in 0 until width) for (x in 0 until width) {
            image.put(start + y * stride + x, (if (qr[x, y]) 0 else 255).toByte())
        }
        val input = image.asReadOnlyBuffer().apply { position(start) }
        val result = LocalPayQrDecoder().read(input, width, width, stride, 1)
        assertEquals(text, result)
        assertEquals("19.00", UpiPayRequest.parse(requireNotNull(result))?.amount)
        assertEquals(start, input.position())
    }

    @Test fun blankTruncatedAndUnsupportedPlanesProduceNoResult() {
        val reader = LocalPayQrDecoder()
        val blank = ByteBuffer.allocate(128 * 128)
        assertNull(reader.read(blank, 128, 128, 128, 1))
        assertNull(reader.read(blank, 128, 128, 129, 1))
        assertNull(reader.read(blank, 128, 128, 127, 1))
        assertNull(reader.read(blank, 128, 128, 128, 2))
        assertNull(reader.read(blank, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, 1))
    }
}
