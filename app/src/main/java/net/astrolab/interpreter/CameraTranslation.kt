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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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

/** Same pixel coordinates for preview patches and exported JPEG. */
internal fun renderPhotoOverlay(source:Bitmap,pairs:List<RegionTranslation>,onPainted:((Int)->Unit)?=null):Bitmap{
    val overlay=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
    val canvas=BitmapCanvas(overlay)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var painted=0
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
        val tp=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=if(light>125)AndroidColor.rgb(20,23,26) else AndroidColor.WHITE
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
            textSize=max(8f,r.height()*.82f)
        }
        val width=max(1,r.width()-4)
        fun layout()=StaticLayout.Builder.obtain(translation,0,translation.length,tp,width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f,1f).build()
        var text=layout()
        while(text.height>r.height()-2&&tp.textSize>max(8f,r.height()*.28f)){tp.textSize*=.88f;text=layout()}
        if(text.height>r.height()-2){if(reduced!==crop)reduced.recycle();if(crop!==source)crop.recycle();continue}
        canvas.save();canvas.clipRect(r)
        paint.alpha=255
        canvas.drawBitmap(reduced,null,r,paint)
        paint.color=if(light>125)AndroidColor.argb(218,248,248,246) else AndroidColor.argb(225,27,29,31)
        canvas.drawRect(r,paint)
        canvas.restore()
        if(reduced!==crop)reduced.recycle()
        if(crop!==source)crop.recycle()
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
private data class FocusMark(val x:Float,val y:Float,val serial:Int,val state:Int=0)
private fun CameraInfo.nativeRatio():Float=intrinsicZoomRatio.takeIf{it.isFinite()&&it>0f}?:1f

@Composable internal fun CameraTranslationPreview(
    activity:ComponentActivity,translator:RegionTranslator,source:String,target:String,config:ApiConfig,online:Boolean,
    enabled:Boolean,onCapture:(Bitmap)->Unit,onError:(String)->Unit,
    modifier:Modifier=Modifier,controls:@Composable (capture:()->Unit,ready:Boolean)->Unit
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
            val presets=cameraZoomPresets(z.minZoomRatio,z.maxZoomRatio)
            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=3.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
                if(availableLenses.size>1){
                    Box{
                        TextButton(onClick={lensMenu=true},enabled=enabled){Text("镜头",color=Color.White,fontSize=12.sp)}
                        DropdownMenu(expanded=lensMenu,onDismissRequest={lensMenu=false}){
                            availableLenses.forEachIndexed{index,info->
                                val ratio=info.intrinsicZoomRatio
                                val label=if(ratio.isFinite()&&ratio>0f)cameraZoomLabel(ratio)+" 镜头" else if(index==0)"主镜头" else "后置镜头 "+(index+1)
                                DropdownMenuItem(text={Text(label)},onClick={selectedLens=if(index==0)null else info;lensMenu=false})
                            }
                        }
                    }
                }
                if(z.maxZoomRatio-z.minZoomRatio>.02f){
                    presets.forEach{ratio->
                        val selected=kotlin.math.abs(z.zoomRatio-ratio)<.045f
                        TextButton(onClick={setZoom(ratio)},enabled=ready&&enabled,contentPadding=PaddingValues(horizontal=9.dp,vertical=4.dp)){
                            Text(cameraZoomLabel(ratio*factor),color=if(selected)Color(0xFF719BFF) else Color.White,fontSize=13.sp)
                        }
                    }
                    if(presets.none{kotlin.math.abs(it-z.zoomRatio)<.045f})
                        Text(cameraZoomLabel(z.zoomRatio*factor),color=Color(0xFF719BFF),fontSize=12.sp,modifier=Modifier.padding(start=4.dp))
                }
            }
            }
        }
        controls({
            val frame=view.bitmap
            if(frame!=null)onCapture(frame) else latestError("相机尚未就绪。")
        },ready&&enabled)
    }
}
