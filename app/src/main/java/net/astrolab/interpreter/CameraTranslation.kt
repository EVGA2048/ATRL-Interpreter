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
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.ZoomState
import androidx.camera.core.FocusMeteringAction
import android.view.GestureDetector
import android.view.ScaleGestureDetector
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import java.util.concurrent.TimeUnit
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
internal data class PhotoOverlayResult(val overlay:Bitmap,val source:String,val translation:String,val confidence:Int,val translatedCount:Int,val regions:List<PhotoTextRegion>,val pairs:List<RegionTranslation>)

/** Low-resolution fingerprint of the actual displayed camera frame. */
internal fun frameSignature(bitmap:Bitmap):IntArray {
    val small=Bitmap.createScaledBitmap(bitmap,48,64,true)
    val pixels=IntArray(48*64);small.getPixels(pixels,0,48,0,0,48,64)
    if(small!==bitmap)small.recycle()
    return pixels.map{(AndroidColor.red(it)*3+AndroidColor.green(it)*6+AndroidColor.blue(it))/10}.toIntArray()
}
internal fun sameFrame(a:IntArray,b:IntArray):Boolean =
    a.size==b.size&&a.isNotEmpty()&&a.indices.sumOf{abs(a[it]-b[it])}.toDouble()/a.size<8.0

/** Estimate a small planar translation in the preview fingerprint. Reject unrelated scenes. */
internal data class FrameShift(val dx:Int,val dy:Int,val error:Double)
internal fun trackFrame(a:IntArray,b:IntArray,width:Int=48,height:Int=64):FrameShift?{
    if(a.size!=width*height||b.size!=a.size||width<16||height<16)return null
    var best:FrameShift?=null
    for(dy in -4..4)for(dx in -4..4){
        var sum=0L;var count=0
        for(y in 5 until height-5 step 2)for(x in 5 until width-5 step 2){
            // Compare local gradients instead of absolute brightness to tolerate auto exposure.
            val i=y*width+x;val j=(y+dy)*width+x+dx
            sum+=abs((a[i+1]-a[i-1])-(b[j+1]-b[j-1]))
            sum+=abs((a[i+width]-a[i-width])-(b[j+width]-b[j-width]))
            count+=2
        }
        val score=sum.toDouble()/count+(.12*(abs(dx)+abs(dy)))
        if(best==null||score<best.error)best=FrameShift(dx,dy,score)
    }
    val candidate=best?:return null
    return candidate.takeIf{it.error<8.5}
}
internal class RegionTranslator(private val ocr:PhotoOcr,private val engine:Engine){
    private val cache=object:LinkedHashMap<String,String>(128,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,String>?)=size>512
    }
    private fun local(text:String,target:String,live:Boolean=false):String {
        val lang=mixedCode(text,engine.detectText(text))
        return if(lang.isBlank()||lang==target)text else runCatching{engine.offline(text,lang,target,if(live)2L else 12L)}.getOrDefault("")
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
    fun detect(bitmap:Bitmap,source:String,live:Boolean):List<PhotoTextRegion>{
        val longest=max(bitmap.width,bitmap.height)
        val limit=if(live)1280 else 2200
        val scale=min(1f,limit.toFloat()/longest)
        val image=if(scale<1f)Bitmap.createScaledBitmap(bitmap,max(1,(bitmap.width*scale).toInt()),max(1,(bitmap.height*scale).toInt()),true) else bitmap
        val start=android.os.SystemClock.elapsedRealtime()
        try{
            val result=ocr.regions(image,source,live)
            return result.map{r->
                val x=bitmap.width.toFloat()/image.width;val y=bitmap.height.toFloat()/image.height
                r.copy(rect=Rect((r.rect.left*x).toInt(),(r.rect.top*y).toInt(),(r.rect.right*x).toInt(),(r.rect.bottom*y).toInt()))
            }
        }finally{
            if(image!==bitmap)image.recycle()
            android.util.Log.d("InterpreterOCR","detect_ms="+(android.os.SystemClock.elapsedRealtime()-start)+" live="+live)
        }
    }
    fun analyze(bitmap:Bitmap,source:String,target:String,config:ApiConfig,online:Boolean,allowCloud:Boolean,known:List<PhotoTextRegion>?=null,live:Boolean=false):PhotoOverlayResult{
        val all=known?:detect(bitmap,source,live)
        val regions=all.filter{it.confidence>=45f}.take(60)
        val key=prefix(target,config,online)
        val localKey=prefix(target,config,false)
        if(online&&allowCloud)refine(regions.map{it.text},target,config)
        val unavailable=mutableSetOf<String>()
        val deadline=android.os.SystemClock.elapsedRealtime()+if(live)1800 else 15000
        val pairs=regions.map{r->
            val cached=synchronized(cache){cache[key+r.text]?:cache[localKey+r.text]}
            val lang=mixedCode(r.text,engine.detectText(r.text))
            val result=cached?:if(lang in unavailable||android.os.SystemClock.elapsedRealtime()>deadline)"" else local(r.text,target,live).also{
                if(it.isNotBlank())synchronized(cache){cache[localKey+r.text]=it}
                else unavailable.add(lang)
            }
            RegionTranslation(r,result)
        }
        var painted=0
        val overlay=renderPhotoOverlay(bitmap,pairs){painted=it}
        return PhotoOverlayResult(overlay,all.joinToString("\n"){it.text},
            pairs.joinToString("\n"){it.translation.ifBlank{"[未译] "+it.region.text}},
            if(all.isEmpty())-1 else all.map{it.confidence}.average().toInt(),
            painted,regions,pairs)
    }
    fun close(){ocr.releaseRegions();synchronized(cache){cache.clear()}}
}

internal fun smoothMask(distance:Float,feather:Float):Float{
    val t=(1f-distance/feather.coerceAtLeast(1f)).coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}
private fun blendColor(a:Int,b:Int,t:Float):Int{
    fun c(x:Int,y:Int)= (x+(y-x)*t).toInt().coerceIn(0,255)
    return AndroidColor.rgb(c(AndroidColor.red(a),AndroidColor.red(b)),c(AndroidColor.green(a),AndroidColor.green(b)),c(AndroidColor.blue(a),AndroidColor.blue(b)))
}
private fun medianColor(samples:List<Int>):Int{
    if(samples.isEmpty())return AndroidColor.WHITE
    fun median(f:(Int)->Int)=samples.map(f).sorted()[samples.size/2]
    return AndroidColor.rgb(median(AndroidColor::red),median(AndroidColor::green),median(AndroidColor::blue))
}
private fun luminance(c:Int)=(AndroidColor.red(c)*.299f+AndroidColor.green(c)*.587f+AndroidColor.blue(c)*.114f)

/** Reconstruct a softly blurred background from the ink-free strips surrounding the text. */
private fun softTextBackground(source:Bitmap,core:Rect):Pair<Bitmap,Rect>{
    val feather=(core.height()*.16f).coerceIn(3f,12f)
    val pad=kotlin.math.ceil(feather).toInt()
    val area=Rect(core).apply{inset(-pad,-pad);intersect(0,0,source.width,source.height)}
    val w=min(192,max(12,area.width()/2));val h=min(48,max(10,area.height()/2))
    val cols=(core.width()/max(14,core.height())).coerceIn(2,12)
    fun strip(x:Int,above:Boolean):Int?{
        val samples=mutableListOf<Int>()
        val depth=max(3,pad)
        for(d in 1..depth){
            val y=if(above)core.top-d else core.bottom+d-1
            if(y !in 0 until source.height)continue
            for(dx in -max(2,core.height()/5)..max(2,core.height()/5) step 2){
                samples.add(source.getPixel((x+dx).coerceIn(0,source.width-1),y))
            }
        }
        return if(samples.isEmpty())null else medianColor(samples)
    }
    val top=IntArray(cols);val bottom=IntArray(cols)
    for(i in 0 until cols){
        val x=(core.left+(i+.5f)*core.width()/cols).toInt().coerceIn(0,source.width-1)
        val t=strip(x,true);val b=strip(x,false)
        val fallback=source.getPixel(x,(core.top-1).coerceIn(0,source.height-1))
        top[i]=t?:b?:fallback;bottom[i]=b?:t?:fallback
    }
    val crop=Bitmap.createBitmap(source,area.left,area.top,area.width(),area.height())
    val blurred=Bitmap.createScaledBitmap(crop,max(1,area.width()/36),max(1,area.height()/28),true)
    fun rowColor(colors:IntArray,x:Float):Int{
        val f=((x-core.left)/core.width()*cols-.5f).coerceIn(0f,(cols-1).toFloat())
        val lo=f.toInt();val hi=min(cols-1,lo+1)
        return blendColor(colors[lo],colors[hi],f-lo)
    }
    val pixels=IntArray(w*h)
    for(y in 0 until h)for(x in 0 until w){
        val px=area.left+(x+.5f)*area.width()/w
        val py=area.top+(y+.5f)*area.height()/h
        val dx=max(0f,max(core.left-px,px-core.right))
        val dy=max(0f,max(core.top-py,py-core.bottom))
        val alpha=smoothMask(kotlin.math.hypot(dx,dy),feather)
        val clean=blendColor(rowColor(top,px),rowColor(bottom,px),((py-core.top)/core.height()).coerceIn(0f,1f))
        val texture=blurred.getPixel((x*blurred.width/w).coerceAtMost(blurred.width-1),(y*blurred.height/h).coerceAtMost(blurred.height-1))
        val color=blendColor(clean,texture,.10f)
        pixels[y*w+x]=AndroidColor.argb((255*alpha).toInt(),AndroidColor.red(color),AndroidColor.green(color),AndroidColor.blue(color))
    }
    if(blurred!==crop)blurred.recycle()
    if(crop!==source)crop.recycle()
    return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888) to area
}

/** Use the same feathered, locally colored patches in live and archived images. */
internal fun renderPhotoOverlay(source:Bitmap,pairs:List<RegionTranslation>,onPainted:((Int)->Unit)?=null):Bitmap{
    val overlay=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
    val canvas=BitmapCanvas(overlay)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var painted=0
    for((region,translation) in pairs){
        if(translation.isBlank()||translation.trim()==region.text.trim())continue
        val r=Rect(region.rect)
        r.inset(-max(1,r.height()/14),-max(1,r.height()/14))
        if(!r.intersect(0,0,source.width,source.height)||r.width()<5||r.height()<5)continue
        val (background,area)=softTextBackground(source,r)
        val bg=background.getPixel(background.width/2,background.height/2)
        val tp=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=if(luminance(bg)>145f)AndroidColor.rgb(24,27,31) else AndroidColor.rgb(247,247,245)
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
            textSize=max(8f,r.height()*.82f)
        }
        val width=max(1,r.width()-4)
        fun layout()=StaticLayout.Builder.obtain(translation,0,translation.length,tp,width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f,1f).build()
        var text=layout()
        while(text.height>r.height()-2&&tp.textSize>max(8f,r.height()*.28f)){tp.textSize*=.88f;text=layout()}
        if(text.height>r.height()-2){background.recycle();continue}
        canvas.drawBitmap(background,null,area,paint)
        background.recycle()
        canvas.save();canvas.clipRect(r);canvas.translate(r.left+2f,r.top+max(0f,(r.height()-text.height)/2f));text.draw(canvas);canvas.restore();painted++
    }
    onPainted?.invoke(painted)
    return overlay
}
internal fun compositePhoto(source:Bitmap,overlay:Bitmap):Bitmap{
    val result=source.copy(Bitmap.Config.ARGB_8888,true)
    BitmapCanvas(result).drawBitmap(overlay,0f,0f,null)
    return result
}

internal fun cameraZoomPresets(minRatio:Float,maxRatio:Float):List<Float>{
    if(!minRatio.isFinite()||!maxRatio.isFinite()||minRatio<=0f||maxRatio<minRatio)return listOf(1f)
    val result=mutableListOf<Float>()
    if(minRatio<.95f)result.add(minRatio)
    result.addAll(listOf(1f,2f,3f,5f).filter{it>=minRatio&&it<=maxRatio})
    if(result.isEmpty())result.add(minRatio)
    if(maxRatio-result.last()>=.5f&&result.size<5)result.add(maxRatio)
    return result.distinct()
}
internal fun cameraZoomLabel(ratio:Float):String=
    String.format(java.util.Locale.US,"%.1f",ratio).removeSuffix(".0")+"×"
internal fun dragCameraZoom(current:Float,deltaPx:Float,pixelsPerDouble:Float,min:Float,max:Float):Float{
    if(!current.isFinite()||!deltaPx.isFinite()||!pixelsPerDouble.isFinite()||pixelsPerDouble<=0||min<=0||max<min)return current
    return (current*kotlin.math.exp(-deltaPx/pixelsPerDouble*kotlin.math.ln(2f))).coerceIn(min,max)
}
@Composable private fun CameraZoomDial(
    ratio:Float,minRatio:Float,maxRatio:Float,factor:Float,enabled:Boolean,
    onDrag:(Float,Float)->Unit,onSet:(Float)->Unit,modifier:Modifier=Modifier
){
    val density=LocalDensity.current
    val pixelsPerDouble=with(density){120.dp.toPx()}
    val drag=rememberDraggableState{delta->onDrag(delta,pixelsPerDouble)}
    val value=ratio.coerceIn(minRatio,maxRatio)
    val blue=Color(0xFF719BFF)
    Box(modifier.height(64.dp).draggable(drag,Orientation.Horizontal,enabled=enabled)
        .semantics{
            contentDescription="相机变焦 "+cameraZoomLabel(value*factor)
            progressBarRangeInfo=ProgressBarRangeInfo(value,minRatio..maxRatio)
            setProgress{if(enabled){onSet(it.coerceIn(minRatio,maxRatio));true}else false}
        },contentAlignment=Alignment.TopCenter){
        Canvas(Modifier.fillMaxSize()){
            val radius=size.width*.82f
            val middle=size.width/2
            val top=29.dp.toPx()
            val unit=with(density){120.dp.toPx()}/kotlin.math.ln(2f)
            val logValue=kotlin.math.ln(value)
            val step=kotlin.math.ln(2f)/10f
            val first=kotlin.math.ceil(kotlin.math.ln(minRatio)/step).toInt()
            val last=kotlin.math.floor(kotlin.math.ln(maxRatio)/step).toInt()
            for(i in first..last){
                val offset=(i*step-logValue)*unit
                if(kotlin.math.abs(offset)>size.width*.49f)continue
                val angle=offset/radius
                val x=middle+radius*kotlin.math.sin(angle)
                val y=top+radius*(1-kotlin.math.cos(angle))
                val length=if(i%5==0)12.dp.toPx() else 6.dp.toPx()
                val opacity=(1f-kotlin.math.abs(offset)/(size.width*.55f)).coerceIn(.18f,1f)
                drawLine(Color.White.copy(alpha=opacity*.65f),Offset(x,y),Offset(x-length*kotlin.math.sin(angle),y+length*kotlin.math.cos(angle)),1.dp.toPx(),StrokeCap.Round)
            }
            drawLine(blue,Offset(middle,top-3.dp.toPx()),Offset(middle,top+15.dp.toPx()),2.dp.toPx(),StrokeCap.Round)
        }
        Text(cameraZoomLabel(value*factor),fontSize=17.sp,color=blue,fontWeight=androidx.compose.ui.text.font.FontWeight.Medium,
            modifier=Modifier.padding(top=2.dp))
    }
}
private data class FocusMark(val x:Float,val y:Float,val serial:Int,val state:Int=0)
private fun CameraInfo.nativeRatio():Float=intrinsicZoomRatio.takeIf{it.isFinite()&&it>0f}?:1f

@Composable internal fun CameraTranslationPreview(
    activity:ComponentActivity,translator:RegionTranslator,source:String,target:String,config:ApiConfig,online:Boolean,
    enabled:Boolean,onCapture:(Bitmap)->Unit,onError:(String)->Unit,
    modifier:Modifier=Modifier,controls:@Composable (capture:()->Unit,ready:Boolean,lenses:@Composable ()->Unit)->Unit
){
    val view=remember{PreviewView(activity).apply{
        implementationMode=PreviewView.ImplementationMode.COMPATIBLE
        scaleType=PreviewView.ScaleType.FIT_CENTER
    }}
    val overlayView=remember{ImageView(activity).apply{
        scaleType=ImageView.ScaleType.FIT_XY
        isClickable=false;isFocusable=false;importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }}
    val container=remember{FrameLayout(activity).apply{
        clipChildren=true
        addView(view,FrameLayout.LayoutParams(-1,-1))
        addView(overlayView,FrameLayout.LayoutParams(-1,-1))
    }}
    var ready by remember{mutableStateOf(false)}
    var patch by remember{mutableStateOf<Bitmap?>(null)}
    var patchSignature by remember{mutableStateOf<IntArray?>(null)}
    var shift by remember{mutableStateOf<FrameShift?>(null)}
    var patchEpoch by remember{mutableIntStateOf(-1)}
    var patchWidth by remember{mutableIntStateOf(0)}
    var patchHeight by remember{mutableIntStateOf(0)}
    SideEffect{
        if(overlayView.tag!==patch){overlayView.setImageBitmap(patch);overlayView.tag=patch}
        overlayView.translationX=(shift?.dx?:0)*view.width/48f
        overlayView.translationY=(shift?.dy?:0)*view.height/64f
    }
    var cameraError by remember{mutableStateOf(false)}
    var activeCamera by remember{mutableStateOf<Camera?>(null)}
    var availableLenses by remember{mutableStateOf<List<CameraInfo>>(emptyList())}
    var selectedLens by remember{mutableStateOf<CameraInfo?>(null)}
    var zoom by remember{mutableStateOf<ZoomState?>(null)}
    var desiredZoom by remember{mutableFloatStateOf(1f)}
    var lensMenu by remember{mutableStateOf(false)}
    var focus by remember{mutableStateOf<FocusMark?>(null)}
    var focusSerial by remember{mutableIntStateOf(0)}
    var geometryEpoch by remember{mutableIntStateOf(0)}
    fun clearGeometry(){
        geometryEpoch++;patch=null;patchSignature=null;shift=null
    }
    fun setZoom(value:Float){
        val c=activeCamera?:return
        val z=zoom?:return
        if(!ready||!enabled)return
        val next=value.coerceIn(z.minZoomRatio,z.maxZoomRatio)
        if(kotlin.math.abs(next-desiredZoom)<.005f)return
        desiredZoom=next;focus=null;clearGeometry()
        runCatching{
            val result=c.cameraControl.setZoomRatio(next)
            result.addListener({
                if(activeCamera===c&&desiredZoom==next&&runCatching{result.get()}.isFailure){
                    desiredZoom=c.cameraInfo.zoomState.value?.zoomRatio?:1f
                }
            },ContextCompat.getMainExecutor(activity))
        }.onFailure{desiredZoom=c.cameraInfo.zoomState.value?.zoomRatio?:1f}
    }
    val latestError by rememberUpdatedState(onError)
    DisposableEffect(view,selectedLens){
        ready=false;activeCamera=null;zoom=null;cameraError=false;focus=null;clearGeometry()
        val future=ProcessCameraProvider.getInstance(activity)
        var provider:ProcessCameraProvider?=null
        var preview:Preview?=null
        var disposed=false
        val observer=Observer<PreviewView.StreamState>{ready=it==PreviewView.StreamState.STREAMING}
        view.previewStreamState.observe(activity,observer)
        future.addListener({
            if(!disposed)try{
                val p=future.get();provider=p
                val back=p.availableCameraInfos.filter{it.lensFacing==CameraSelector.LENS_FACING_BACK}
                val main=CameraSelector.DEFAULT_BACK_CAMERA.filter(back).firstOrNull()
                availableLenses=listOfNotNull(main)+back.filter{it!=main}
                val use=Preview.Builder().build();preview=use
                use.setSurfaceProvider(view.surfaceProvider)
                activeCamera=p.bindToLifecycle(activity,selectedLens?.cameraSelector?:CameraSelector.DEFAULT_BACK_CAMERA,use)
            }catch(_:Exception){
                if(selectedLens!=null){selectedLens=null;latestError("此镜头不可用，已切回主镜头。")}
                else{cameraError=true;latestError("无法打开相机。")}
            }
        },ContextCompat.getMainExecutor(activity))
        onDispose{disposed=true;view.previewStreamState.removeObserver(observer);preview?.let{provider?.unbind(it)};ready=false;activeCamera=null}
    }
    DisposableEffect(activeCamera){
        val c=activeCamera
        val observer=Observer<ZoomState>{state->zoom=state}
        if(c!=null){
            desiredZoom=c.cameraInfo.zoomState.value?.zoomRatio?:1f
            c.cameraInfo.zoomState.observe(activity,observer)
        }
        onDispose{c?.cameraInfo?.zoomState?.removeObserver(observer)}
    }
    val latestZoom by rememberUpdatedState(zoom)
    val latestSetZoom by rememberUpdatedState<(Float)->Unit>({setZoom(it)})
    DisposableEffect(view,activeCamera,ready,enabled){
        val camera=activeCamera
        var pinching=false
        val scaler=ScaleGestureDetector(activity,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScaleBegin(detector:ScaleGestureDetector):Boolean{
                pinching=true;return ready&&enabled&&latestZoom!=null
            }
            override fun onScale(detector:ScaleGestureDetector):Boolean{
                latestSetZoom(desiredZoom*detector.scaleFactor);return true
            }
        })
        val taps=GestureDetector(activity,object:GestureDetector.SimpleOnGestureListener(){
            override fun onDown(e:MotionEvent)=true
            override fun onSingleTapUp(e:MotionEvent):Boolean{
                if(pinching||!ready||!enabled||camera==null)return false
                clearGeometry()
                val serial=++focusSerial
                focus=FocusMark(e.x,e.y,serial)
                val point=view.meteringPointFactory.createPoint(e.x,e.y,.16f)
                val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4,TimeUnit.SECONDS).build()
                if(!camera.cameraInfo.isFocusMeteringSupported(action)){
                    focus=FocusMark(e.x,e.y,serial,2);return true
                }
                runCatching{
                    val result=camera.cameraControl.startFocusAndMetering(action)
                    val x=e.x;val y=e.y
                    result.addListener({
                        if(activeCamera===camera&&focus?.serial==serial){
                            focus=FocusMark(x,y,serial,if(runCatching{result.get().isFocusSuccessful}.getOrDefault(false))1 else 2)
                        }
                    },ContextCompat.getMainExecutor(activity))
                }.onFailure{focus=FocusMark(e.x,e.y,serial,2)}
                return true
            }
        })
        view.setOnTouchListener{_,event->
            if(event.actionMasked==MotionEvent.ACTION_DOWN)pinching=false
            if(event.pointerCount>1)pinching=true
            scaler.onTouchEvent(event)
            if(!pinching)taps.onTouchEvent(event)
            true
        }
        onDispose{view.setOnTouchListener(null);runCatching{camera?.cameraControl?.cancelFocusAndMetering()}}
    }
    LaunchedEffect(focus?.serial,focus?.state){
        if(focus!=null){delay(if(focus?.state==0)4000 else 1000);focus=null}
    }
    // Preview remains live. OCR boxes and translations are independent of camera rendering.
    LaunchedEffect(ready,source,target,config,online,enabled){
        patch=null;patchSignature=null;shift=null
        if(!ready||!enabled)return@LaunchedEffect
        var detectedSignature:IntArray?=null
        var detectedEpoch=-1
        var detectedWidth=0;var detectedHeight=0
        var detected:List<PhotoTextRegion>?=null
        var lastAttempt=0L
        var lastCloud=0L
        var lastRendered=0L
        var cloudRevision=0
        var renderedRevision=-1
        var cloudJob:Job?=null
        while(true){
            val frame=view.bitmap
            if(frame==null){delay(150);continue}
            val signature=frameSignature(frame)
            val epoch=geometryEpoch
            val now=android.os.SystemClock.elapsedRealtime()
            val base=detectedSignature
            val motion=if(base!=null&&detectedEpoch==epoch&&detectedWidth==frame.width&&detectedHeight==frame.height)trackFrame(base,signature) else null
            val reuse=motion!=null&&detected?.any{it.confidence>=45f}==true&&now-lastAttempt<12000
            if(reuse&&patch!=null&&cloudRevision==renderedRevision&&now-lastRendered<1500){
                frame.recycle();delay(250);continue
            }
            try{
                // Never keep a failed recognition cached for a static scene.
                if(!reuse){
                    detected=withContext(Dispatchers.IO){translator.detect(frame,source,true)}
                    detectedSignature=signature;detectedEpoch=epoch
                    detectedWidth=frame.width;detectedHeight=frame.height;lastAttempt=now
                }
                val originalRegions=detected.orEmpty()
                val dx=if(reuse)motion!!.dx*frame.width/48f else 0f
                val dy=if(reuse)motion!!.dy*frame.height/64f else 0f
                val regions=originalRegions.map{r->r.copy(rect=Rect(r.rect).apply{offset(dx.toInt(),dy.toInt())})}
                val eligible=regions.filter{it.confidence>=45f}
                // Start cloud refinement as soon as OCR is available, before local translation.
                if(online&&now-lastCloud>=2000&&cloudJob?.isActive!=true&&eligible.isNotEmpty()){
                    lastCloud=now
                    val lines=eligible.map{it.text}
                    cloudJob=launch{
                        if(withContext(Dispatchers.IO){translator.refine(lines,target,config)})cloudRevision++
                    }
                }
                val revision=cloudRevision
                val result=withContext(Dispatchers.IO){translator.analyze(frame,source,target,config,online,false,regions,live=true)}
                val current=view.bitmap
                val displacement=current?.let{trackFrame(signature,frameSignature(it))}
                current?.recycle()
                if(displacement!=null&&epoch==geometryEpoch&&result.translatedCount>0){
                    patch=result.overlay;patchSignature=signature;shift=displacement;patchEpoch=epoch;patchWidth=frame.width;patchHeight=frame.height
                    lastRendered=android.os.SystemClock.elapsedRealtime();renderedRevision=revision
                }else{
                    result.overlay.recycle()
                    if(displacement==null||epoch!=geometryEpoch){patch=null;patchSignature=null;shift=null;detected=null;detectedSignature=null}
                }
                android.util.Log.d("InterpreterOCR","preview regions="+regions.size+" translated="+result.translatedCount+" tracked="+(displacement!=null))
            }catch(e:CancellationException){throw e}
            catch(e:Exception){patch=null;patchSignature=null;shift=null;detected=null;android.util.Log.w("InterpreterOCR","Preview failed",e)}
            finally{frame.recycle()}
            delay(if(detected.isNullOrEmpty())450 else 180)
        }
    }
    // Follow small hand movements between recognitions, clear once the scene is no longer matched.
    LaunchedEffect(ready,enabled){
        while(ready&&enabled){
            delay(140)
            val signature=patchSignature?:continue
            val frame=view.bitmap?:continue
            val next=if(frame.width==patchWidth&&frame.height==patchHeight)trackFrame(signature,frameSignature(frame)) else null
            frame.recycle()
            if(next==null||patchEpoch!=geometryEpoch){patch=null;patchSignature=null;shift=null}
            else shift=next
        }
    }
    Column(modifier){
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black),contentAlignment=Alignment.Center){
            AndroidView(factory={container},modifier=Modifier.fillMaxSize())
            focus?.let{mark->
                Canvas(Modifier.fillMaxSize()){
                    val half=29.dp.toPx()
                    val center=Offset(mark.x.coerceIn(half,(size.width-half).coerceAtLeast(half)),mark.y.coerceIn(half,(size.height-half).coerceAtLeast(half)))
                    val ink=if(mark.state==2)Color(0xFFFFB568) else Color(0xFF2859CC)
                    val len=13.dp.toPx()
                    val left=center.x-half;val right=center.x+half;val top=center.y-half;val bottom=center.y+half
                    for((x,y) in listOf(left to top,right to top,left to bottom,right to bottom)){
                        val dx=if(x==left)len else -len;val dy=if(y==top)len else -len
                        drawLine(Color.Black.copy(alpha=.55f),Offset(x+dx,y),Offset(x,y),4.dp.toPx(),StrokeCap.Round)
                        drawLine(Color.Black.copy(alpha=.55f),Offset(x,y),Offset(x,y+dy),4.dp.toPx(),StrokeCap.Round)
                        drawLine(ink,Offset(x+dx,y),Offset(x,y),2.dp.toPx(),StrokeCap.Round)
                        drawLine(ink,Offset(x,y),Offset(x,y+dy),2.dp.toPx(),StrokeCap.Round)
                    }
                }
            }
            if(cameraError)Text("相机不可用",color=Color.White)
        }
        zoom?.let{z->
            val factor=activeCamera?.cameraInfo?.nativeRatio()?:1f
            Box(Modifier.fillMaxWidth().padding(horizontal=16.dp),contentAlignment=Alignment.Center){
                if(z.maxZoomRatio-z.minZoomRatio>.02f)
                    CameraZoomDial(desiredZoom,z.minZoomRatio,z.maxZoomRatio,factor,ready&&enabled,
                        onDrag={delta,pixels->setZoom(dragCameraZoom(desiredZoom,delta,pixels,z.minZoomRatio,z.maxZoomRatio))},
                        onSet={setZoom(it)},modifier=Modifier.fillMaxWidth())
            }
        }
        controls({
            val frame=view.bitmap
            if(frame!=null)onCapture(frame) else latestError("相机尚未就绪。")
        },ready&&enabled){
            if(availableLenses.size>1){
                Box{
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(48.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .background(Color(0xFF24262A)).border(1.dp,Color.White.copy(alpha=.28f),androidx.compose.foundation.shape.CircleShape)
                            .clickable(enabled=enabled&&ready){lensMenu=true}.semantics{contentDescription="切换镜头"},
                        contentAlignment=Alignment.Center){
                        Canvas(Modifier.size(25.dp)){
                            val w=size.width;val h=size.height;val stroke=1.5.dp.toPx()
                            drawCircle(Color.White,w*.28f,Offset(w*.5f,h*.5f),style=Stroke(stroke))
                            drawArc(Color.White,205f,115f,false,topLeft=Offset(w*.06f,h*.06f),size=Size(w*.88f,h*.88f),style=Stroke(stroke,cap=StrokeCap.Round))
                            drawArc(Color.White,25f,115f,false,topLeft=Offset(w*.06f,h*.06f),size=Size(w*.88f,h*.88f),style=Stroke(stroke,cap=StrokeCap.Round))
                            drawLine(Color.White,Offset(w*.84f,h*.15f),Offset(w*.84f,h*.34f),stroke,StrokeCap.Round)
                            drawLine(Color.White,Offset(w*.84f,h*.15f),Offset(w*.65f,h*.15f),stroke,StrokeCap.Round)
                            drawLine(Color.White,Offset(w*.16f,h*.85f),Offset(w*.16f,h*.66f),stroke,StrokeCap.Round)
                            drawLine(Color.White,Offset(w*.16f,h*.85f),Offset(w*.35f,h*.85f),stroke,StrokeCap.Round)
                        }
                    }
                    DropdownMenu(expanded=lensMenu,onDismissRequest={lensMenu=false}){
                        availableLenses.forEachIndexed{index,info->
                            val ratio=info.intrinsicZoomRatio
                            val label=if(ratio.isFinite()&&ratio>0f)cameraZoomLabel(ratio)+" 镜头" else if(index==0)"主镜头" else "后置镜头 "+(index+1)
                            DropdownMenuItem(text={Text(label)},onClick={selectedLens=if(index==0)null else info;lensMenu=false})
                        }
                    }
                }
            }
        }
    }
}
