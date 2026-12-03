package top.wkbin.taixu.harness

/** PNG IHDR / JPEG SOF 图像头部解析器（自 [VirtualScreenHostActions] 拆出以保持文件尺寸合规）。 */
internal object ScreenImageHeaders {
    private const val PNG_SIGNATURE_0 = 0x89.toByte()
    private const val PNG_WIDTH_OFFSET = 16
    private const val PNG_HEIGHT_OFFSET = 20
    private const val PNG_IHDR_END = 24

    fun imageMimeType(bytes: ByteArray): String = when {
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() ->
            "image/jpeg"
        bytes.size >= 4 &&
            bytes[0] == PNG_SIGNATURE_0 &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte() ->
            "image/png"
        else -> "application/octet-stream"
    }

    fun imageDimensions(bytes: ByteArray): Pair<Int, Int> = when (imageMimeType(bytes)) {
        "image/jpeg" -> jpegDimensions(bytes)
        "image/png" -> pngDimensions(bytes)
        else -> 0 to 0
    }

    fun pngDimensions(png: ByteArray): Pair<Int, Int> {
        if (png.size < PNG_IHDR_END) return 0 to 0
        if (imageMimeType(png) != "image/png") return 0 to 0
        return readBe32(png, PNG_WIDTH_OFFSET) to readBe32(png, PNG_HEIGHT_OFFSET)
    }

    fun jpegDimensions(jpeg: ByteArray): Pair<Int, Int> {
        if (imageMimeType(jpeg) != "image/jpeg") return 0 to 0
        var i = 2
        while (i + 8 < jpeg.size) {
            if (jpeg[i] != 0xFF.toByte()) {
                i++
                continue
            }
            val marker = jpeg[i + 1].toInt() and 0xff
            if (marker == 0xD8 || marker == 0xD9) {
                i += 2
                continue
            }
            if (i + 3 >= jpeg.size) break
            val segLen = ((jpeg[i + 2].toInt() and 0xff) shl 8) or (jpeg[i + 3].toInt() and 0xff)
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof) {
                if (i + 8 >= jpeg.size) return 0 to 0
                val height = ((jpeg[i + 5].toInt() and 0xff) shl 8) or (jpeg[i + 6].toInt() and 0xff)
                val width = ((jpeg[i + 7].toInt() and 0xff) shl 8) or (jpeg[i + 8].toInt() and 0xff)
                return width to height
            }
            if (segLen < 2) break
            i += 2 + segLen
        }
        return 0 to 0
    }

    private fun readBe32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)
}
