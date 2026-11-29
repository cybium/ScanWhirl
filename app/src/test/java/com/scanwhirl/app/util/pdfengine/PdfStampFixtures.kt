package com.scanwhirl.app.util.pdfengine

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Hand-built fictional PDFs. The raw builder is deliberate: the Type3 font, the shared Form
 * XObject and the raw image stream must be exactly what the test says they are, not whatever
 * a fixture helper silently rewrites.
 */
internal class RawPdfFile {
    private val out = ByteArrayOutputStream()
    private val offsets = HashMap<Int, Int>()

    init {
        out.write("%PDF-1.7\n".toByteArray(Charsets.ISO_8859_1))
    }

    fun objectAt(number: Int, body: String) {
        offsets[number] = out.size()
        out.write("$number 0 obj\n$body\nendobj\n".toByteArray(LATIN))
    }

    fun streamAt(number: Int, dictionary: String, data: ByteArray) {
        offsets[number] = out.size()
        out.write("$number 0 obj\n<< $dictionary /Length ${data.size} >>\nstream\n".toByteArray(LATIN))
        out.write(data)
        out.write("\nendstream\nendobj\n".toByteArray(LATIN))
    }

    fun streamAt(number: Int, dictionary: String, text: String) =
        streamAt(number, dictionary, text.toByteArray(LATIN))

    fun finish(maxObject: Int, root: Int = 1, info: Int? = null): ByteArray {
        val xref = out.size()
        val builder = StringBuilder()
        builder.append("xref\n0 ${maxObject + 1}\n")
        builder.append("0000000000 65535 f \n")
        for (number in 1..maxObject) {
            val offset = offsets[number]
            if (offset == null) builder.append("0000000000 00001 f \n")
            else builder.append("%010d 00000 n \n".format(offset))
        }
        builder.append("trailer\n<< /Size ${maxObject + 1} /Root $root 0 R")
        if (info != null) builder.append(" /Info $info 0 R")
        builder.append(" >>\nstartxref\n$xref\n%%EOF\n")
        out.write(builder.toString().toByteArray(LATIN))
        return out.toByteArray()
    }

    private companion object {
        val LATIN: Charset = Charset.forName("ISO-8859-1")
    }
}

internal object PdfStampFixtures {

    const val TEXT_SECRET = "TOP_SECRET_ALPHA_4821"
    const val SHARED_SECRET = "SHARED_XOBJECT_SECRET"
    const val IMAGE_SECRET = "IMG_SECRET_9933"
    const val FIELD_SECRET = "FIELD_SECRET_7788"
    const val ANNOT_SECRET = "ANNOT_SECRET_9911"
    const val METADATA_SECRET = "METADATA_SECRET_5566"
    const val INFO_SECRET = "INFO_SECRET_3344"
    const val OUTLINE_SECRET = "OUTLINE_SECRET_2211"
    const val TYPE3_SECRET = "TOPSECRET"

    val allSecrets = listOf(
        TEXT_SECRET, SHARED_SECRET, IMAGE_SECRET, FIELD_SECRET, ANNOT_SECRET,
        METADATA_SECRET, INFO_SECRET, OUTLINE_SECRET, TYPE3_SECRET
    )

    private val latin: Charset = Charset.forName("ISO-8859-1")

    /** Page 1's top region: every secret carrier is inside this display box. */
    val topBox = StampBox(
        left = 50f / 612f,
        top = (792f - 740f) / 792f,
        right = 560f / 612f,
        bottom = (792f - 500f) / 792f
    )

    fun rich(): ByteArray {
        val pdf = RawPdfFile()
        pdf.objectAt(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 16 0 R /AcroForm 18 0 R /Metadata 21 0 R >>")
        pdf.objectAt(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>")
        pdf.objectAt(
            3,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 9 0 R /T3 10 0 R >> " +
                "/XObject << /Shared 13 0 R /Img 14 0 R >> >> " +
                "/Contents 6 0 R /Annots [19 0 R 20 0 R] >>"
        )
        pdf.objectAt(
            4,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 9 0 R >> " +
                "/XObject << /UnusedShared 13 0 R >> >> /Contents 7 0 R >>"
        )
        pdf.objectAt(
            5,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/CropBox [50 50 562 742] /Rotate 90 " +
                "/Resources << /Font << /F1 9 0 R >> >> /Contents 8 0 R >>"
        )
        pdf.streamAt(
            6, "",
            "BT /F1 14 Tf 72 720 Td (PUBLIC PAGE ONE) Tj ET\n" +
                "BT /F1 12 Tf 72 700 Td ($TEXT_SECRET) Tj ET\n" +
                "q 1 0 0 1 72 540 cm /Shared Do Q\n" +
                "BT /T3 14 Tf 72 580 Td ($TYPE3_SECRET) Tj ET\n" +
                "q 200 0 0 50 72 620 cm /Img Do Q\n"
        )
        pdf.streamAt(7, "", "BT /F1 14 Tf 72 720 Td (PUBLIC_KEEP_TWO) Tj ET\n")
        pdf.streamAt(8, "", "BT /F1 14 Tf 72 550 Td (PUBLIC_ROTATED_THREE) Tj ET\n")
        pdf.objectAt(9, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        val widths = (67..84).joinToString(" ") { "500" }
        pdf.objectAt(
            10,
            "<< /Type /Font /Subtype /Type3 /Name /FictionalType3 " +
                "/FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] " +
                "/CharProcs << /C 11 0 R /E 11 0 R /O 11 0 R /P 11 0 R /R 11 0 R " +
                "/S 11 0 R /T 11 0 R >> " +
                "/Encoding << /Type /Encoding /Differences " +
                "[67 /C 69 /E 79 /O 80 /P 82 /R 83 /S 84 /T] >> " +
                "/FirstChar 67 /LastChar 84 /Widths [$widths] " +
                "/Resources << >> /ToUnicode 12 0 R >>"
        )
        pdf.streamAt(11, "/Resources << >>", "500 0 0 0 500 700 d1\n0 0 500 700 re f\n")
        pdf.streamAt(
            12, "",
            "/CIDInit /ProcSet findresource begin\n" +
                "12 dict begin\n" +
                "begincmap\n" +
                "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n" +
                "/CMapName /Fictional-UCS def\n" +
                "/CMapType 2 def\n" +
                "1 begincodespacerange\n" +
                "<00> <FF>\n" +
                "endcodespacerange\n" +
                "7 beginbfchar\n" +
                "<43> <0043>\n" +
                "<45> <0045>\n" +
                "<4F> <004F>\n" +
                "<50> <0050>\n" +
                "<52> <0052>\n" +
                "<53> <0053>\n" +
                "<54> <0054>\n" +
                "endbfchar\n" +
                "endcmap\n" +
                "CMapName currentdict /CMap defineresource pop\n" +
                "end\n" +
                "end\n"
        )
        pdf.streamAt(
            13,
            "/Type /XObject /Subtype /Form /BBox [0 0 300 50] " +
                "/Resources << /Font << /F1 9 0 R >> >>",
            "BT /F1 12 Tf 0 10 Td ($SHARED_SECRET) Tj ET\n"
        )
        val image = ByteArray(16 * 8 * 3) { 0x33 }
        val marker = IMAGE_SECRET.toByteArray(latin)
        var at = 0
        while (at + marker.size <= image.size) {
            marker.copyInto(image, at)
            at += 30
        }
        pdf.streamAt(
            14,
            "/Type /XObject /Subtype /Image /Width 16 /Height 8 " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8",
            image
        )
        pdf.objectAt(16, "<< /Type /Outlines /First 17 0 R /Last 17 0 R /Count 1 >>")
        pdf.objectAt(
            17,
            "<< /Title ($OUTLINE_SECRET) /Parent 16 0 R /Dest [3 0 R /Fit] >>"
        )
        pdf.objectAt(
            18,
            "<< /Fields [19 0 R] /DA (/Helv 0 Tf 0 g) " +
                "/DR << /Font << /Helv 9 0 R >> >> >>"
        )
        pdf.objectAt(
            19,
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (SecretField) " +
                "/V ($FIELD_SECRET) /Rect [300 600 550 620] /P 3 0 R /F 4 >>"
        )
        pdf.objectAt(
            20,
            "<< /Type /Annot /Subtype /Link /Rect [72 650 400 670] " +
                "/A << /S /URI /URI (https://example.invalid/$ANNOT_SECRET) >> /P 3 0 R >>"
        )
        pdf.streamAt(
            21, "/Type /Metadata /Subtype /XML",
            "<?xpacket begin='' id='W5M0MpCehiHzreSzNTczkc9d'?>\n" +
                "<x:xmpmeta xmlns:x='adobe:ns:meta/'>\n" +
                "<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'>\n" +
                "<rdf:Description rdf:about='' xmlns:dc='http://purl.org/dc/elements/1.1/'>\n" +
                "<dc:title>$METADATA_SECRET</dc:title>\n" +
                "</rdf:Description>\n</rdf:RDF>\n</x:xmpmeta>\n<?xpacket end='w'?>\n"
        )
        pdf.objectAt(22, "<< /Title ($INFO_SECRET) /Producer (Fictional fixture) >>")
        return pdf.finish(22, info = 22)
    }

    /** One rotated, cropped, UserUnit 2 page with original selectable text. */
    fun overlay(): ByteArray {
        val pdf = RawPdfFile()
        pdf.objectAt(1, "<< /Type /Catalog /Pages 2 0 R >>")
        pdf.objectAt(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        pdf.objectAt(
            3,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/CropBox [50 50 562 742] /Rotate 90 /UserUnit 2 " +
                "/Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
        )
        pdf.streamAt(4, "", "BT /F1 14 Tf 72 550 Td (ORIGINAL OVERLAY BASE) Tj ET\n")
        pdf.objectAt(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        return pdf.finish(5)
    }
}
