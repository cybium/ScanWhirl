package com.scanwhirl.app.util

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XlsxNumericIntegrityTest {
    @Test fun workbookPreservesAmbiguousNumbersAndExactSmallValues() {
        val file = File.createTempFile("synthetic-cells", ".xlsx")
        try {
            val cells = listOf("1,23", "₹1,23,456.78", "Value 1,2,345", "₹0.0000004", "₹12345678901234567")
            XlsxWriter.write(file, listOf(XlsxWriter.Sheet("Page 1", cells.map { listOf(it) })))
            ZipFile(file).use { zip ->
                val document = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).use {
                    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it)
                }
                val nodes = document.getElementsByTagName("c")
                assertEquals(5, nodes.length)
                val data = (0 until nodes.length).map { nodes.item(it) as Element }
                assertEquals(listOf("1,23", "123456.78", "Value 1,2,345", "0.0000004", "₹12345678901234567"), data.map { it.textContent })
                assertEquals(listOf("inlineStr", "", "inlineStr", "", "inlineStr"), data.map { it.getAttribute("t") })
                assertEquals((1..5).map { "A$it" }, data.map { it.getAttribute("r") })
            }
        } finally { file.delete() }
    }
}
