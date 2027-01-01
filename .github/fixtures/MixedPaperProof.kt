package com.scanwhirl.app.proof

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.test.platform.app.InstrumentationRegistry
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.ui.DocumentViewerActivity
import com.scanwhirl.app.ui.PageViewerActivity
import com.scanwhirl.app.ui.tools.PhotoCropFlowActivity
import com.scanwhirl.app.ui.stamp.StampEditorActivity
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.*

/** Extra, deterministic, wholly invented paper. Never replace the original paired baseline pages. */
class MixedPaperProof {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val out = File(ctx.cacheDir,"mixed-paper-proof").apply { mkdirs() }

    private fun photo(index: Int): File {
        val b = Bitmap.createBitmap(720,960,Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val rng=java.util.Random(7123L + index)
        val ink=Color.rgb(42,63,95); val dim=Color.rgb(123,127,119)
        fun line(x:Float,y:Float,xx:Float,yy:Float,color:Int,width:Float=2f){
            p.color=color; p.strokeWidth=width; c.drawLine(x,y,xx,yy,p)
        }
        fun label(s:String,x:Float,y:Float,size:Float,color:Int=ink,font:String="sans-serif"){
            p.style=Paint.Style.FILL; p.color=color;p.textSize=size
            p.typeface=Typeface.create(font,Typeface.NORMAL); c.drawText(s,x,y,p)
        }
        c.drawColor(Color.rgb(101,101,91))
        c.rotate(if (index==0) -2.1f else 1.55f,360f,480f)
        p.color=Color.rgb(64,64,58);c.drawRect(35f,28f,691f,936f,p)
        p.color=if(index==0)Color.rgb(241,236,214)else Color.rgb(246,244,234)
        c.drawRect(28f,20f,682f,926f,p)
        // Simulate faint nonuniform page texture, no people, IDs, imported fonts or source photos.
        repeat(3500){val x=32+rng.nextInt(646);val y=24+rng.nextInt(898)
            p.color=Color.argb(17+rng.nextInt(17),105,96,75);c.drawPoint(x.toFloat(),y.toFloat(),p)}
        val edge=Color.argb(38,117,111,92)
        for(j in 0..15)line(30f+j*1.2f,25f,30f+j*1.2f,922f,edge,.7f)
        when(index){
          0->{
            for(j in 0..20) line(32f,122f+j*36,678f,122f+j*36,Color.rgb(177,194,199),1f)
            line(93f,24f,93f,922f,Color.rgb(202,161,157),2f)
            label("Notebook 04  /  गति",110f,100f,33f,ink,"casual")
            label("Rate of change",114f,170f,35f,ink,"cursive")
            label("A tilted page and faint pencil are intentional.",112f,214f,19f,dim)
            // Original hand-drawn X, Y, t, ∆ marks and a damped trace, not font glyphs.
            val strokes=listOf(floatArrayOf(159f,502f,166f,519f,175f,494f),
              floatArrayOf(167f,515f,165f,533f),floatArrayOf(600f,481f,596f,505f),
              floatArrayOf(589f,490f,609f,488f),floatArrayOf(175f,462f,177f,294f),
              floatArrayOf(175f,294f,169f,309f),floatArrayOf(175f,294f,183f,307f),
              floatArrayOf(175f,462f,587f,465f,577f,457f))
            for(v in strokes) for(k in 2 until v.size step 2) line(v[k-2],v[k-1],v[k],v[k+1],ink,3f)
            var ox=176f;var oy=332f
            for(j in 1..133){val x=176f+j*3;val y=(399-66*exp(-j/49.0)*cos(j/8.0)+rng.nextDouble()*3).toFloat()
                line(ox,oy,x,y,ink,3f);ox=x;oy=y}
            label("y(t) = A exp(−t / τ) cos(ωt)",109f,590f,29f,ink,"serif")
            label("समय बढ़ने पर आयाम घटता है।",111f,645f,28f)
            label("check units  →  seconds",128f,718f,30f,ink,"cursive")
            label("01   /   ruled notebook",108f,874f,19f,dim)
          }
          1->{
            label("MEASUREMENT SHEET",70f,96f,31f);label("मापन तालिका",71f,145f,31f)
            label("Class exercise   /   synthetic copy",71f,198f,22f,dim)
            val xs=listOf(69f,188f,411f,635f);val top=270f
            for(x in xs)line(x,top,x,top+400f,ink,2f)
            for(j in 0..5)line(69f,top+j*80,635f,top+j*80,ink,2f)
            val cells=listOf(listOf("Trial","Input  (s)","Output  (cm)"),listOf("01","0.50","12.6"),listOf("02","0.75","9.3"),
              listOf("03","1.00","6.8"),listOf("04","1.25","4.8"))
            for((r,row) in cells.withIndex())for((k,t) in row.withIndex())label(t,xs[k]+10,top+r*80+47,21f,if(r==2) dim else ink)
            label("□  checked        □  repeat",71f,744f,26f);label("विधि और इकाई जाँचें",71f,808f,28f)
          }
          else->{
            label("ASSIGNMENT  /  03",71f,108f,35f);label("समय और इकाइयाँ",70f,163f,32f)
            label("1. Convert a period to a frequency.",71f,244f,25f)
            label("T = 0.40 s         f = 1 / T",86f,308f,32f,ink,"serif")
            line(72f,334f,628f,334f,dim,1f)
            label("2. Explain the change in words.",71f,418f,25f)
            label("पहले अपना अनुमान लिखें।",73f,473f,27f)
            for(j in 0..5)line(75f,543f+j*45,625f,543f+j*45,Color.rgb(185,184,177),1f)
            label("03    /    working copy",75f,859f,19f,dim)
          }
        }
        val f=File(out,"synthetic-page-${index+1}.jpg")
        f.outputStream().use{check(b.compress(Bitmap.CompressFormat.JPEG,89,it))}
        b.recycle();return f
    }
    private fun hash(f:File)=MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it)}
    private fun shot(label:String,intent:Intent,index:Int=-1,files:List<File> = emptyList()){
      val a:Activity=inst.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      try{
        var ready=false
        repeat(24){
          if(!ready){Thread.sleep(150);inst.waitForIdleSync()
            inst.runOnMainSync{ready=a.hasWindowFocus() && a.window.decorView.isLaidOut && !a.isFinishing}}
        }
        check(ready){"No foreground activity for $label"}
        Thread.sleep(600);inst.waitForIdleSync()
        inst.runOnMainSync {
          check(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE==0)
          check(WindowInspector.getGlobalWindowViews().none{it.isShown && ((it.layoutParams as? WindowManager.LayoutParams)?.flags?:0) and WindowManager.LayoutParams.FLAG_SECURE!=0}){"protected content: no image"}
        }
        val snap=if(index<0) checkNotNull(inst.uiAutomation.takeScreenshot()) else {
          // The previous Activity may still be on the compositor after the new view reports focus.
          // Do not move or force the pager, synthesize the screenshot, or relabel a different page.
          val refs=files.map { com.scanwhirl.app.util.ImageTools.decodeSampled(it.readBytes(),2048) }
          var accepted:Bitmap?=null
          var reason="no presented page"
          var lastScores=""
          try {
            for(attempt in 1..30){
              var rect:RectF?=null
              inst.runOnMainSync {
                check(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE==0)
                check(WindowInspector.getGlobalWindowViews().none{it.isShown && ((it.layoutParams as? WindowManager.LayoutParams)?.flags?:0) and WindowManager.LayoutParams.FLAG_SECURE!=0})
                val pager=a.findViewById<androidx.recyclerview.widget.RecyclerView>(com.scanwhirl.app.R.id.pager)
                val title=a.findViewById<android.widget.TextView>(com.scanwhirl.app.R.id.pageIndicator)
                val item=pager.layoutManager?.findViewByPosition(index)
                val image=item?.findViewById<android.widget.ImageView>(com.scanwhirl.app.R.id.pageImage)
                val drawable=image?.drawable as? android.graphics.drawable.BitmapDrawable
                val holder=if(item==null) -1 else pager.getChildAdapterPosition(item)
                val first=IntArray(2);val host=IntArray(2);item?.getLocationOnScreen(first);pager.getLocationOnScreen(host)
                val centered=item!=null && abs((first[0]+item.width/2)-(host[0]+pager.width/2))<=2
                reason="indicator="+title.text+" expected="+(index+1)+" adapter="+holder+" centered="+centered+" idle="+(pager.scrollState==0)
                if(a.hasWindowFocus() && pager.scrollState==0 && holder==index && centered && image!=null && image.isShown &&
                  title.text.toString()==a.getString(com.scanwhirl.app.R.string.page_indicator,index+1,files.size) &&
                  (image.tag as? String)?.substringBefore('|')==files[index].path && drawable!=null &&
                  !drawable.bitmap.isRecycled && drawable.bitmap.sameAs(refs[index])) {
                  val box=RectF(0f,0f,drawable.intrinsicWidth.toFloat(),drawable.intrinsicHeight.toFloat())
                  image.imageMatrix.mapRect(box);val xy=IntArray(2);image.getLocationOnScreen(xy)
                  box.offset((xy[0]+image.paddingLeft).toFloat(),(xy[1]+image.paddingTop).toFloat())
                  if(box.width()>0f && box.height()>0f)rect=box
                }
              }
              val box=rect
              if(box!=null) {
                val actual=checkNotNull(inst.uiAutomation.takeScreenshot())
                fun lum(p:Int)=(Color.red(p)*77+Color.green(p)*150+Color.blue(p)*29)/256
                fun mean(b:Bitmap,x:Int,y:Int):Int {
                  var sum=0
                  for(yy in -1..1)for(xx in -1..1)sum+=lum(b.getPixel((x+xx).coerceIn(0,b.width-1),(y+yy).coerceIn(0,b.height-1)))
                  return sum/9
                }
                val target=refs[index];var correct=true;val scores=mutableListOf<String>()
                for(j in refs.indices)if(j!=index) {
                  val other=refs[j];var n=0;var e=0L;var alt=0L
                  for(y in target.height/10 until target.height*87/100 step 5)
                    for(x in target.width/10 until target.width*9/10 step 5){
                      val wanted=mean(target,x,y);val rival=mean(other,x*other.width/target.width,y*other.height/target.height)
                      if(abs(wanted-rival)<45)continue
                      val sx=(box.left+(x+.5f)*box.width()/target.width).toInt()
                      val sy=(box.top+(y+.5f)*box.height()/target.height).toInt()
                      if(sx !in 1 until actual.width-1 || sy !in 1 until actual.height-1)continue
                      val observed=mean(actual,sx,sy)
                      e+=abs(observed-wanted);alt+=abs(observed-rival);n++
                    }
                  if(n<32 || e+10L*n>=alt || e>42L*n)correct=false
                  scores.add("alt="+(j+1)+",n="+n+",mae="+(if(n>0)e/n else -1)+",altMae="+(if(n>0)alt/n else -1))
                }
                lastScores=scores.joinToString(";")
                if(correct) {accepted=actual;File(out,"report.txt").appendText("PRESENTED_PAGE $label page="+(index+1)+" count="+files.size+" expectedInputSha="+hash(files[index])+" area="+box+" attempts="+attempt+" scores="+lastScores+"\n");break}
                actual.recycle()
              }
              Thread.sleep(200);inst.waitForIdleSync()
            }
            if(accepted==null) {
                var permitted=false
                inst.runOnMainSync {
                    permitted=a.hasWindowFocus() && a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE==0 &&
                        WindowInspector.getGlobalWindowViews().none{it.isShown && ((it.layoutParams as? WindowManager.LayoutParams)?.flags?:0) and WindowManager.LayoutParams.FLAG_SECURE!=0}
                }
                if(permitted)inst.uiAutomation.takeScreenshot()?.let { wrong ->
                    File(out,"unmatched-"+label+".png").outputStream().use{wrong.compress(Bitmap.CompressFormat.PNG,100,it)};wrong.recycle()
                }
                File(out,"report.txt").appendText("NOT_PRESENTED "+label+" "+reason+" scores="+lastScores+"\n")
            }
            checkNotNull(accepted) { "Incorrect or unsettled actual pixels for "+label+": "+reason+" "+lastScores }
          } finally { refs.forEach { it.recycle() } }
        }
        File(out,"$label.png").outputStream().use{check(snap.compress(Bitmap.CompressFormat.PNG,100,it))}
        val conf=a.resources.configuration
        File(out,"report.txt").appendText("FRAME $label ${a.javaClass.simpleName} ${conf.locales[0]} ${conf.fontScale} night=${conf.uiMode and 48} pixels=${snap.width}x${snap.height}\n")
        snap.recycle()
      }finally{inst.runOnMainSync{if(!a.isDestroyed)a.finish()};inst.waitForIdleSync()}
    }
    @Test fun actualAppRendersMixedPaper(){
      val args=InstrumentationRegistry.getArguments()
      val lang=requireNotNull(args.getString("lang"));val mode=requireNotNull(args.getString("mode"))
      check(lang in setOf("en","hi") && mode in setOf("light","dark"))
      inst.runOnMainSync {
          com.scanwhirl.app.util.Prefs.setThemeMode(ctx,mode)
          androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(if(mode=="light") 1 else 2)
          com.scanwhirl.app.util.AppLanguage.apply(ctx,lang)
      }
      Thread.sleep(500);inst.waitForIdleSync()
      val pages=(0..2).map(::photo)
      val hashes=pages.map(::hash)
      File(out,"report.txt").writeText("INVENTED_INPUTS no people; no actual IDs or coursework; no OCR accuracy claim\n")
      val repo=ScanRepository(ctx)
      val doc=runBlocking{repo.saveScan(pages.map{Uri.fromFile(it)},null,"Measurement workbook – समय और इकाइयाँ – worked examples")}
      check(doc.pageCount==3 && doc.pdfFile.isFile && doc.pdfFile.length()>0)
      shot("mixed-document",DocumentViewerActivity.intent(ctx,doc.id))
      val shownFiles=runBlocking{repo.draftPages(doc.id)}
      check(shownFiles.size==3)
      shot("mixed-notebook",PageViewerActivity.intent(ctx,doc.id,0),0,shownFiles)
      shot("mixed-table",PageViewerActivity.intent(ctx,doc.id,1),1,shownFiles)
      shot("mixed-assignment",PageViewerActivity.intent(ctx,doc.id,2),2,shownFiles)
      shot("mixed-stamp",StampEditorActivity.intent(ctx,doc.id))
      // The correction route semantically owns its intake *copies*, not the held source.
      val staging=File(ctx.cacheDir,"mixed-crop-input").apply{mkdirs()}
      val copies=pages.map{it.copyTo(File(staging,it.name),overwrite=true)}
      shot("mixed-crop",PhotoCropFlowActivity.intent(ctx,copies))
      check(pages.map(::hash)==hashes){"Viewing or opening correction changed a source"}
      File(out,"report.txt").appendText("SOURCE_UNCHANGED ${hashes.joinToString(" ")}\n")
    }
}
