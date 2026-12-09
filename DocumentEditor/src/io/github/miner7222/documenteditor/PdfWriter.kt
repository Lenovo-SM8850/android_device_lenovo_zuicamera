// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Streams a PDF 1.4 file of A4 pages that each show one JPEG image. The JPEG data is embedded as
// it is (DCTDecode), so the file is about as large as the images.
internal class PdfWriter(output: OutputStream, private val created: Date = Date()) {
    private val out = CountingStream(BufferedOutputStream(output, BUFFER_SIZE))

    // Byte offset of every object, indexed by object number - 1.
    private val offsets = ArrayList<Long>()
    private val pageObjects = ArrayList<Int>()
    private var finished = false

    init {
        // Objects 1 and 2 are the catalog and the page tree, written last.
        offsets.add(0L)
        offsets.add(0L)
        write("%PDF-1.4\n")
        // A comment of four bytes above 127 marks the file as binary.
        out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(),
            0xD3.toByte(), '\n'.code.toByte()))
    }

    // Adds a page that shows a baseline RGB JPEG of width x height pixels and length bytes, which
    // writeJpeg writes to the stream it is given. The page is A4 in the orientation of the image,
    // and the image is scaled to fit it and centred.
    @Throws(IOException::class)
    fun addPage(width: Int, height: Int, length: Int, writeJpeg: (OutputStream) -> Unit) {
        check(!finished)
        require(width > 0 && height > 0 && length > 0)
        val pageWidth = if (width > height) A4_LONG else A4_SHORT
        val pageHeight = if (width > height) A4_SHORT else A4_LONG
        val scale = minOf(pageWidth.toDouble() / width, pageHeight.toDouble() / height)
        val drawWidth = width * scale
        val drawHeight = height * scale

        val image = beginObject()
        write("<< /Type /XObject /Subtype /Image /Width $width /Height $height " +
            "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length $length >>\n" +
            "stream\n")
        val start = out.count
        writeJpeg(out)
        if (out.count - start != length.toLong()) throw IOException("JPEG length mismatch")
        write("\nendstream\nendobj\n")

        // The image space is the unit square, so the matrix scales it to the drawn size and moves
        // it to the centred position.
        val content = "q ${number(drawWidth)} 0 0 ${number(drawHeight)} " +
            "${number((pageWidth - drawWidth) / 2)} ${number((pageHeight - drawHeight) / 2)} cm " +
            "/Im0 Do Q\n"
        val contents = beginObject()
        write("<< /Length ${content.length} >>\nstream\n${content}endstream\nendobj\n")

        val page = beginObject()
        write("<< /Type /Page /Parent $PAGES 0 R /MediaBox [0 0 $pageWidth $pageHeight] " +
            "/Resources << /ProcSet [/PDF /ImageC] /XObject << /Im0 $image 0 R >> >> " +
            "/Contents $contents 0 R >>\nendobj\n")
        pageObjects.add(page)
    }

    // Writes the page tree, catalog, cross-reference table and trailer, and flushes the stream.
    // The caller closes the stream.
    @Throws(IOException::class)
    fun finish() {
        check(!finished)
        finished = true
        val info = beginObject()
        write("<< /CreationDate (${pdfDate(created)}) >>\nendobj\n")

        offsets[PAGES - 1] = out.count
        write("$PAGES 0 obj\n<< /Type /Pages /Count ${pageObjects.size} /Kids [")
        write(pageObjects.joinToString(" ") { "$it 0 R" })
        write("] >>\nendobj\n")

        offsets[CATALOG - 1] = out.count
        write("$CATALOG 0 obj\n<< /Type /Catalog /Pages $PAGES 0 R >>\nendobj\n")

        val xref = out.count
        val size = offsets.size + 1
        // Every entry is exactly 20 bytes long, including its two-byte line end.
        write("xref\n0 $size\n0000000000 65535 f \n")
        for (offset in offsets) write(String.format(Locale.ROOT, "%010d 00000 n \n", offset))
        write("trailer\n<< /Size $size /Root $CATALOG 0 R /Info $info 0 R >>\n" +
            "startxref\n$xref\n%%EOF\n")
        out.flush()
    }

    // Starts the next object and returns its number.
    private fun beginObject(): Int {
        offsets.add(out.count)
        val number = offsets.size
        write("$number 0 obj\n")
        return number
    }

    private fun write(text: String) = out.write(text.toByteArray(Charsets.US_ASCII))

    private class CountingStream(private val target: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            target.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            target.write(b, off, len)
            count += len
        }

        override fun flush() = target.flush()
    }

    private companion object {
        const val CATALOG = 1
        const val PAGES = 2

        // A4 in points (1/72 inch).
        const val A4_SHORT = 595
        const val A4_LONG = 842
        const val BUFFER_SIZE = 64 * 1024

        // A decimal number without exponent or trailing zeros.
        fun number(value: Double): String {
            val text = String.format(Locale.ROOT, "%.4f", value)
            return text.trimEnd('0').trimEnd('.')
        }

        // D:YYYYMMDDHHmmSS followed by the offset from UTC as +HH'mm'.
        fun pdfDate(date: Date): String {
            val zone = TimeZone.getDefault()
            val format = SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).apply { timeZone = zone }
            val minutes = zone.getOffset(date.time) / 60_000
            val sign = if (minutes < 0) '-' else '+'
            val absolute = Math.abs(minutes)
            return String.format(Locale.ROOT, "D:%s%c%02d'%02d'", format.format(date), sign,
                absolute / 60, absolute % 60)
        }
    }
}
