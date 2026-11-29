package com.scanwhirl.app.util

import java.io.File
import java.util.zip.ZipFile

/**
 * The verification gate for an Office export before its final name is published. A ZIP that
 * opened successfully is not proof that the requested package is complete: the writer must have
 * put every required part inside it. Shared by DocxWriter, XlsxWriter and PptxWriter so the three
 * user-visible formats use one check.
 */
internal object OfficeExportVerify {

    fun requirePackage(file: File, vararg requiredEntries: String) {
        require(file.isFile && file.length() > 0L) { "The Office file is empty" }
        ZipFile(file).use { zip ->
            require(zip.getEntry("[Content_Types].xml") != null) {
                "The Office file has no [Content_Types].xml"
            }
            requiredEntries.forEach { name ->
                require(zip.getEntry(name) != null) { "The Office file has no $name" }
            }
        }
    }
}
