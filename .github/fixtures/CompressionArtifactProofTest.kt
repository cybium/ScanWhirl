package com.scanwhirl.app.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.ExactKbEncoder
import com.scanwhirl.app.util.Prefs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Random

/** Synthetic one-page codec and transaction proof. API34 TEST package only. */
class CompressionArtifactProofTest {
    private fun sha(file: File) = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun makePage(file: File): File {
        val rand = Random(67271)
        val w = 720; val h = 1000
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(w*h) {
                val x = rand.nextInt(256)
                Color.rgb(x, x, x)
            }
            bmp.setPixels(pixels,0,w,0,0,w,h)
            val c=Canvas(bmp); val p=Paint(Paint.ANTI_ALIAS_FLAG)
            p.color=Color.WHITE; c.drawRect(8f,340f,712f,510f,p)
            p.color=Color.BLACK;p.textSize=48f;c.drawText("SYNTHETIC 4317",24f,418f,p)
            file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.JPEG,97,it)) }
        } finally { bmp.recycle() }
        return file
    }
    @Test fun actualMeasuredCompressionAndRecovery() = runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val repo=ScanRepository(app)
        val folder=File(app.cacheDir,"compress-proof").also{ check(it.mkdirs() || it.isDirectory) }
        val originalPref=Prefs.makeSearchable(app)
        val input=File.createTempFile("compress-proof-input-", ".jpg",app.cacheDir)
        try {
            Prefs.setMakeSearchable(app,false)
            makePage(input)
            val source=repo.saveScan(listOf(Uri.fromFile(input)),null,"Synthetic precision compress")
            val sourceHash=sha(source.pdfFile); val sourcePageHash=sha(source.pageFiles.single())
            fun unchanged(){
                val doc=requireNotNull(repo.getDocument(source.id))
                assertEquals(sourceHash,sha(doc.pdfFile));assertEquals(sourcePageHash,sha(doc.pageFiles.single()))
            }
            fun ids()=repo.listDocuments().map{it.id}.toSet()
            val report=JSONObject().put("fixtureVersion",1).put("scope","invented synthetic test, real Android JPEG/PDF")
            fun artifact(name:String,doc:ScanDocument,target:Long?=null):JSONObject {
                assertEquals(1,doc.pageFiles.size)
                val file=doc.pdfFile.copyTo(File(folder,"$name.pdf"),overwrite=true)
                val page=doc.pageFiles.single()
                val bounds=BitmapFactory.Options().also{it.inJustDecodeBounds=true}
                BitmapFactory.decodeFile(page.path,bounds)
                assertEquals(1000,bounds.outHeight);assertEquals(720,bounds.outWidth)
                val entry=JSONObject().put("pdf",file.name).put("bytes",file.length()).put("sha256",sha(file))
                    .put("JPEG_SHA256",sha(page)).put("jpegBytes",page.length()).put("target",target?:JSONObject.NULL)
                if(target!=null)entry.put("fits",file.length()<=target)
                report.put(name,entry);return entry
            }
            artifact("source",source)
            val before=source.pdfFile.length()
            val floor=requireNotNull(repo.compressScanToTargetForResult(source.id,1L))
            val floorBytes=floor.pdfFile.length()
            assertTrue("positive control: real PDF smaller but impossible",floorBytes in 2 until before)
            artifact("impossible",floor,1L);unchanged()
            val nearTarget=floorBytes-1L
            val near=requireNotNull(repo.compressScanToTargetForResult(source.id,nearTarget))
            assertEquals("Near miss fixture must actually miss by exactly one byte",nearTarget+1L,near.pdfFile.length())
            artifact("nearMiss",near,nearTarget);unchanged()

            val target=(before+floorBytes)/2
            val hit=requireNotNull(repo.compressScanToTargetForResult(source.id,target))
            assertTrue(hit.pdfFile.length() in 1..target && hit.pdfFile.length()<before)
            artifact("hit",hit,target);unchanged()

            val old=ids()
            val floorHash=sha(floor.pdfFile)
            val noShrinkTarget=floorBytes+500_000L
            assertNull("no shrink must not publish",repo.compressScanToTargetForResult(floor.id,noShrinkTarget))
            assertEquals(old,ids());assertEquals(floorHash,sha(requireNotNull(repo.getDocument(floor.id)).pdfFile))
            report.put("notSmaller",JSONObject().put("target",noShrinkTarget).put("sourceBytes",floorBytes)
                .put("unchangedLibraryIDs",true).put("sourceUnchanged",true))
            unchanged()

            val old2=ids()
            val job=Job()
            val attempt=async(Dispatchers.IO+job) {
                repo.compressScanToTargetForResult(source.id,target) { done,total -> if(done==total)job.cancel() }
            }
            assertTrue("cancel on final completed page",runCatching{attempt.await()}.exceptionOrNull() is CancellationException)
            // Await any cooperative cleanup before inspecting.
            attempt.join()
            assertEquals(old2,ids());unchanged()
            report.put("cancel",JSONObject().put("unchangedLibraryIDs",true).put("sourceUnchanged",true))
            val retry=requireNotNull(repo.compressScanToTargetForResult(source.id,target))
            assertTrue(retry.pdfFile.length() in 1..target && retry.pdfFile.length()<before)
            artifact("retry",retry,target);unchanged()

            val solid=Bitmap.createBitmap(140,60,Bitmap.Config.ARGB_8888)
            try {
                solid.eraseColor(Color.WHITE)
                fun form(name:String,min:Long,max:Long):JSONObject {
                    val res=ExactKbEncoder.encode(solid,140,60,200,min,max)
                    val f=File(folder,"$name.jpg").apply{writeBytes(res.bytes)}
                    assertEquals(140,res.width);assertEquals(60,res.height)
                    val measured=f.length()
                    val expect=if(measured>max) "ABOVE_MAX" else if(measured<min) "BELOW_MIN" else "IN_BAND"
                    assertEquals(expect,res.outcome.name)
                    return JSONObject().put("file",f.name).put("sha256",sha(f)).put("bytes",measured)
                        .put("minimum",min).put("maximum",max).put("reported",expect)
                }
                val minMiss=form("formBelow",10240,20000)
                assertEquals("BELOW_MIN",minMiss.getString("reported"))
                report.put("formBelow",minMiss)
                val maxMiss=form("formAbove",1,1)
                assertEquals("ABOVE_MAX",maxMiss.getString("reported"))
                report.put("formAbove",maxMiss)
                val inBand=form("formWithin",1,20000)
                assertEquals("IN_BAND",inBand.getString("reported"))
                report.put("formWithin",inBand)
            } finally { solid.recycle() }
            File(folder,"manifest.json").writeText(report.toString(2))
            Unit
        } finally {
            Prefs.setMakeSearchable(app,originalPref); input.delete()
        }
    }
}
