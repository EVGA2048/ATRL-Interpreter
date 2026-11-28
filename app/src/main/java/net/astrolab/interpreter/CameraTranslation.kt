package net.astrolab.interpreter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.lifecycle.Observer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class PhotoTextRegion(val rect:Rect,val text:String,val confidence:Float)
internal data class RegionTranslation(val region:PhotoTextRegion,val translation:String)
internal data class PhotoOverlayResult(val overlay:Bitmap,val source:String,val translation:String,val confidence:Int,val translatedCount:Int)

/** Low-resolution fingerprint of the actual displayed camera frame. */
internal fun frameSignature(bitmap:Bitmap):IntArray {
    val small=Bitmap.createScaledBitmap(bitmap,48,64,true)
    val pixels=IntArray(48*64);small.getPixels(pixels,0,48,0,0,48,64)
    if(small!==bitmap)small.recycle()
    return pixels.map{(AndroidColor.red(it)*3+AndroidColor.green(it)*6+AndroidColor.blue(it))/10}.toIntArray()
}
internal fun sameFrame(a:IntArray,b:IntArray):Boolean =
    a.size==b.size&&a.isNotEmpty()&&a.indices.sumOf{abs(a[it]-b[it])}.toDouble()/a.size<8.0

internal class RegionTranslator(private val ocr:PhotoOcr,private val engine:Engine){
    private val cache=object:LinkedHashMap<String,String>(128,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,String>?)=size>512
    }
    private fun local(text:String,target:String):String {
        val lang=mixedCode(text,engine.detectText(text))
        return if(lang.isBlank()||lang==target)text else runCatching{engine.offline(text,lang,target)}.getOrDefault("")
    }
    private fun prefix(target:String,config:ApiConfig,online:Boolean)=
        target+"|"+(if(online)config.endpoint+"|"+config.model+"|"+config.key.hashCode() else "local")+"|"
    fun refine(lines:List<String>,target:String,config:ApiConfig):Boolean{
        if(!engine.hasInternetConnection()||config.key.isBlank())return false
        val key=prefix(target,config,true)
        val missing=lines.distinct().filter{line->
            synchronized(cache){!cache.containsKey(key+line)}&&
                mixedCode(line,engine.detectText(line)).let{it.isNotBlank()&&it!=target}
        }.take(20)
        if(missing.isEmpty())return false
        val translated=runCatching{engine.translatePhotoRegions(config,missing,target)}.getOrNull()?:return false
        synchronized(cache){translated.forEachIndexed{i,t->if(t.isNotBlank())cache[key+missing[i]]=t}}
        return translated.any{it.isNotBlank()}
    }
    fun analyze(bitmap:Bitmap,source:String,target:String,config:ApiConfig,online:Boolean,allowCloud:Boolean):PhotoOverlayResult{
        val all=ocr.regions(bitmap,source)
        val regions=all.filter{it.confidence>=35f}.take(60)
        val key=prefix(target,config,online)
        val localKey=prefix(target,config,false)
        if(online&&allowCloud)refine(regions.map{it.text},target,config)
        val unavailable=mutableSetOf<String>()
        val pairs=regions.map{r->
            val cached=synchronized(cache){cache[key+r.text]?:cache[localKey+r.text]}
            val lang=mixedCode(r.text,engine.detectText(r.text))
            val result=cached?:if(lang in unavailable)"" else local(r.text,target).also{
                if(it.isNotBlank())synchronized(cache){cache[localKey+r.text]=it}
                else unavailable.add(lang)
            }
            RegionTranslation(r,result)
        }
        val overlay=renderPhotoOverlay(bitmap,pairs)
        return PhotoOverlayResult(overlay,all.joinToString("\n"){it.text},
            pairs.joinToString("\n"){it.translation.ifBlank{"[未译] "+it.region.text}},
            if(all.isEmpty())-1 else all.map{it.confidence}.average().toInt(),
            pairs.count{it.translation.isNotBlank()&&it.translation!=it.region.text})
    }
    fun close(){ocr.releaseRegions();synchronized(cache){cache.clear()}}
}

/** Same pixel coordinates for preview patches and exported JPEG. */
internal fun renderPhotoOverlay(source:Bitmap,pairs:List<RegionTranslation>):Bitmap{
    val overlay=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
    val canvas=BitmapCanvas(overlay)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    for((region,translation) in pairs){
        if(translation.isBlank()||translation.trim()==region.text.trim())continue
        val r=Rect(region.rect)
        r.inset(-max(2,r.height()/12),-max(2,r.height()/12))
        if(!r.intersect(0,0,source.width,source.height)||r.width()<5||r.height()<5)continue
        val crop=Bitmap.createBitmap(source,r.left,r.top,r.width(),r.height())
        val reduced=Bitmap.createScaledBitmap(crop,max(1,r.width()/32),max(1,r.height()/24),true)
        val colors=IntArray(reduced.width*reduced.height)
        reduced.getPixels(colors,0,reduced.width,0,0,reduced.width,reduced.height)
        val light=colors.map{(AndroidColor.red(it)*3+AndroidColor.green(it)*6+AndroidColor.blue(it))/10}.average()
        // Blur the detected original region, then tint enough to hide glyph remnants.
        canvas.save();canvas.clipRect(r)
        paint.alpha=255
        canvas.drawBitmap(reduced,null,r,paint)
        paint.color=if(light>125)AndroidColor.argb(218,248,248,246) else AndroidColor.argb(225,27,29,31)
        canvas.drawRect(r,paint)
        canvas.restore()
        if(reduced!==crop)reduced.recycle()
        if(crop!==source)crop.recycle()
        val tp=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=if(light>125)AndroidColor.rgb(20,23,26) else AndroidColor.WHITE
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
            textSize=max(8f,r.height()*.82f)
        }
        val width=max(1,r.width()-4)
        fun layout()=StaticLayout.Builder.obtain(translation,0,translation.length,tp,width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f,1f).build()
        var text=layout()
        while(text.height>r.height()-2&&tp.textSize>5f){tp.textSize*=.88f;text=layout()}
        canvas.save();canvas.clipRect(r);canvas.translate(r.left+2f,r.top+max(0f,(r.height()-text.height)/2f));text.draw(canvas);canvas.restore()
    }
    return overlay
}
internal fun compositePhoto(source:Bitmap,overlay:Bitmap):Bitmap{
    val result=source.copy(Bitmap.Config.ARGB_8888,true)
    BitmapCanvas(result).drawBitmap(overlay,0f,0f,null)
    return result
}

@Composable internal fun CameraTranslationPreview(
    activity:ComponentActivity,translator:RegionTranslator,source:String,target:String,config:ApiConfig,online:Boolean,
    enabled:Boolean,onCapture:(Bitmap)->Unit,onError:(String)->Unit,
    modifier:Modifier=Modifier,controls:@Composable (capture:()->Unit,ready:Boolean)->Unit
){
    val view=remember{PreviewView(activity).apply{
        implementationMode=PreviewView.ImplementationMode.COMPATIBLE
        scaleType=PreviewView.ScaleType.FIT_CENTER
    }}
    var ready by remember{mutableStateOf(false)}
    var patch by remember{mutableStateOf<Bitmap?>(null)}
    var patchSignature by remember{mutableStateOf<IntArray?>(null)}
    var cameraError by remember{mutableStateOf(false)}
    val latestError by rememberUpdatedState(onError)
    DisposableEffect(view){
        val future=ProcessCameraProvider.getInstance(activity)
        var provider:ProcessCameraProvider?=null
        var preview:Preview?=null
        var disposed=false
        val observer=Observer<PreviewView.StreamState>{ready=it==PreviewView.StreamState.STREAMING}
        view.previewStreamState.observe(activity,observer)
        future.addListener({
            if(!disposed)try{
                val p=future.get();provider=p
                val use=Preview.Builder().build();preview=use
                use.setSurfaceProvider(view.surfaceProvider)
                p.bindToLifecycle(activity,CameraSelector.DEFAULT_BACK_CAMERA,use)
            }catch(_:Exception){cameraError=true;latestError("无法打开相机。")}
        },ContextCompat.getMainExecutor(activity))
        onDispose{disposed=true;view.previewStreamState.removeObserver(observer);preview?.let{provider?.unbind(it)};ready=false}
    }
    // Recognition is backpressured. The actual camera preview continues at native speed.
    LaunchedEffect(ready,source,target,config,online,enabled){
        patch=null;patchSignature=null
        if(!ready||!enabled)return@LaunchedEffect
        var lastSignature:IntArray?=null
        var lastCloud=0L
        var cloudJob:Job?=null
        while(true){
            val frame=view.bitmap
            if(frame==null){delay(200);continue}
            val signature=frameSignature(frame)
            if(patch!=null&&lastSignature?.let{sameFrame(it,signature)}==true&&(!online||System.currentTimeMillis()-lastCloud<8000)){
                frame.recycle();delay(350);continue
            }
            try{
                val now=System.currentTimeMillis()
                val result=withContext(Dispatchers.IO){translator.analyze(frame,source,target,config,online,false)}
                if(online&&now-lastCloud>=4000&&cloudJob?.isActive!=true&&result.source.isNotBlank()){
                    lastCloud=now
                    val lines=result.source.lines()
                    cloudJob=launch{
                        if(withContext(Dispatchers.IO){translator.refine(lines,target,config)})lastSignature=null
                    }
                }
                lastSignature=signature
                val current=view.bitmap
                val matches=current?.let{sameFrame(signature,frameSignature(it))}==true
                current?.recycle()
                if(matches){patch=result.overlay;patchSignature=signature}else{result.overlay.recycle();patch=null;patchSignature=null;lastSignature=null}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){patch=null;patchSignature=null}
            finally{frame.recycle()}
            delay(300)
        }
    }
    // Invalidate patches immediately when the scene moves, including while OCR is running.
    LaunchedEffect(ready,enabled){
        while(ready&&enabled){
            delay(180)
            val signature=patchSignature?:continue
            val frame=view.bitmap?:continue
            if(!sameFrame(signature,frameSignature(frame))){patch=null;patchSignature=null}
            frame.recycle()
        }
    }
    Column(modifier){
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black),contentAlignment=Alignment.Center){
            AndroidView(factory={view},modifier=Modifier.fillMaxSize())
            patch?.let{Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)}
            if(cameraError)Text("相机不可用",color=Color.White)
        }
        controls({
            val frame=view.bitmap
            if(frame!=null)onCapture(frame) else latestError("相机尚未就绪。")
        },ready&&enabled)
    }
}
