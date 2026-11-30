package net.astrolab.interpreter

import android.util.Size
import android.view.MotionEvent
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as DrawSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// Reuse the luma buffer and copy contiguous rows rather than reading each pixel individually.
private class PairQrDecoder {
    private var bytes=ByteArray(0)
    private val reader=QRCodeReader()
    private val hints=mapOf(DecodeHintType.TRY_HARDER to true,DecodeHintType.CHARACTER_SET to "UTF-8")
    private var frame=0
    fun decode(image:ImageProxy):InputPairing? {
        val plane=image.planes[0]
        val buffer=plane.buffer.duplicate()
        val w=image.width;val h=image.height
        if(w<=0||h<=0||w.toLong()*h>4_000_000)return null
        if(bytes.size!=w*h)bytes=ByteArray(w*h)
        val base=buffer.position()
        val row=plane.rowStride;val step=plane.pixelStride
        if(step==1){
            for(y in 0 until h){
                val start=base+y*row
                if(start<0||start+w>buffer.limit())return null
                buffer.position(start);buffer.get(bytes,y*w,w)
            }
        }else{
            for(y in 0 until h)for(x in 0 until w){
                val index=base+y*row+x*step
                if(index !in 0 until buffer.limit())return null
                bytes[y*w+x]=buffer.get(index)
            }
        }
        val source=PlanarYUVLuminanceSource(bytes,w,h,0,0,w,h,false)
        fun attempt(luma:LuminanceSource,global:Boolean=false):InputPairing? {
            return try {
                val bitmap=BinaryBitmap(if(global)GlobalHistogramBinarizer(luma) else HybridBinarizer(luma))
                InputPairing.parse(reader.decode(bitmap,hints).text)
            }catch(_:ReaderException){null}catch(_:IllegalArgumentException){null}catch(_:org.json.JSONException){null}
            finally{reader.reset()}
        }
        // Search the full image and a center crop; alternate threshold methods/inversion
        // to improve decoding bright screens, glare and low-contrast codes.
        attempt(source)?.let{return it}
        val side=(minOf(w,h)*.86f).toInt().coerceAtLeast(1)
        val crop=source.crop((w-side)/2,(h-side)/2,side,side)
        attempt(crop)?.let{return it}
        return if(frame++%2==0)attempt(crop,true)?:attempt(source,true)
        else attempt(crop.invert())?:attempt(source.invert())
    }
}

private data class ScanFocus(val x:Float,val y:Float,val serial:Long,val state:Int=0)

@Composable internal fun PairingScanner(owner:LifecycleOwner,onResult:(InputPairing)->Unit,onClose:()->Unit){
    val context=LocalContext.current
    val view=remember{PreviewView(context).apply{
        implementationMode=PreviewView.ImplementationMode.COMPATIBLE
        scaleType=PreviewView.ScaleType.FILL_CENTER
    }}
    val result by rememberUpdatedState(onResult)
    var error by remember{mutableStateOf("")}
    var camera by remember{mutableStateOf<Camera?>(null)}
    var focus by remember{mutableStateOf<ScanFocus?>(null)}
    var serial by remember{mutableStateOf(0L)}
    val main=remember{ContextCompat.getMainExecutor(context)}
    LaunchedEffect(focus?.serial,focus?.state){if(focus!=null){delay(if(focus?.state==0)2200 else 700);focus=null}}
    DisposableEffect(view,camera){
        val c=camera
        view.setOnTouchListener{_,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->true
                MotionEvent.ACTION_UP->{
                    if(c!=null){
                        val x=event.x;val y=event.y;val id=++serial
                        focus=ScanFocus(x,y,id)
                        val point=view.meteringPointFactory.createPoint(x,y,.18f)
                        val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(3,TimeUnit.SECONDS).build()
                        if(!c.cameraInfo.isFocusMeteringSupported(action))focus=ScanFocus(x,y,id,2)
                        else runCatching{
                            val future=c.cameraControl.startFocusAndMetering(action)
                            future.addListener({
                                if(camera===c&&focus?.serial==id)focus=ScanFocus(x,y,id,if(runCatching{future.get().isFocusSuccessful}.getOrDefault(false))1 else 2)
                            },main)
                        }.onFailure{focus=ScanFocus(x,y,id,2)}
                    }
                    true
                }
                else->true
            }
        }
        onDispose{view.setOnTouchListener(null);runCatching{c?.cameraControl?.cancelFocusAndMetering()}}
    }
    DisposableEffect(view){
        val active=AtomicBoolean(true)
        val worker=Executors.newSingleThreadExecutor()
        val provider=ProcessCameraProvider.getInstance(context)
        val decoder=PairQrDecoder()
        var preview:Preview?=null
        var analysis:ImageAnalysis?=null
        provider.addListener({
            if(active.get()){
                runCatching{
                    val p=Preview.Builder().build().also{it.setSurfaceProvider(view.surfaceProvider)}
                    val selector=ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1280,960),ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                    val a=ImageAnalysis.Builder().setResolutionSelector(selector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    preview=p;analysis=a
                    a.setAnalyzer(worker){image->
                        try{
                            if(!active.get())return@setAnalyzer
                            decoder.decode(image)?.let{pair->main.execute{if(active.compareAndSet(true,false))result(pair)}}
                        }catch(_:Exception){}finally{image.close()}
                    }
                    camera=provider.get().bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,p,a)
                }.onFailure{error="相机初始化失败"}
            }
        },main)
        onDispose{
            active.set(false);analysis?.clearAnalyzer()
            if(provider.isDone)runCatching{listOfNotNull(preview,analysis).forEach{provider.get().unbind(it)}}
            worker.shutdownNow()
        }
    }
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().padding(14.dp)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("扫码配对",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                    TextButton(onClick=onClose){Text("取消")}
                }
                Box(Modifier.fillMaxWidth().height(400.dp).background(Color.Black)){
                    AndroidView(factory={view},modifier=Modifier.fillMaxSize())
                    Canvas(Modifier.fillMaxSize()){
                        val side=minOf(size.width,size.height)*.77f
                        val x=(size.width-side)/2;val y=(size.height-side)/2
                        val length=24.dp.toPx();val stroke=2.dp.toPx()
                        for((px,py,sx,sy) in listOf(floatArrayOf(x,y,1f,1f),floatArrayOf(x+side,y,-1f,1f),floatArrayOf(x,y+side,1f,-1f),floatArrayOf(x+side,y+side,-1f,-1f))){
                            drawLine(Color.White,Offset(px,py),Offset(px+sx*length,py),stroke)
                            drawLine(Color.White,Offset(px,py),Offset(px,py+sy*length),stroke)
                        }
                        focus?.let{
                            val width=44.dp.toPx()
                            val color=when(it.state){1->Color(0xFF6BB9E9);2->Color(0xFFFFC578);else->Color.White}
                            drawRect(color,Offset(it.x-width/2,it.y-width/2),DrawSize(width,width),style=Stroke(2.dp.toPx()))
                        }
                    }
                }
                Text(error.ifBlank{"将二维码置于取景框内。轻触画面调整焦点。"},style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
