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
    var ready by remember{mutableStateOf(false)}
    var patch by remember{mutableStateOf<Bitmap?>(null)}
    var patchSignature by remember{mutableStateOf<IntArray?>(null)}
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
        geometryEpoch++;patch=null;patchSignature=null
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
            val epoch=geometryEpoch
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
                if(matches&&epoch==geometryEpoch){patch=result.overlay;patchSignature=signature}else{result.overlay.recycle();patch=null;patchSignature=null;lastSignature=null}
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
