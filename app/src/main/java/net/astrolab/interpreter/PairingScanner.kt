package net.astrolab.interpreter

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable internal fun PairingScanner(owner:LifecycleOwner,onResult:(InputPairing)->Unit,onClose:()->Unit){
    val context=LocalContext.current
    val view=remember{PreviewView(context).apply{implementationMode=PreviewView.ImplementationMode.COMPATIBLE}}
    val result by rememberUpdatedState(onResult)
    var error by remember{mutableStateOf("")}
    DisposableEffect(view){
        val active=AtomicBoolean(true)
        val worker=Executors.newSingleThreadExecutor()
        val main=ContextCompat.getMainExecutor(context)
        val provider=ProcessCameraProvider.getInstance(context)
        var preview:Preview?=null
        var analysis:ImageAnalysis?=null
        provider.addListener({
            if(active.get()){
                runCatching{
                    val p=Preview.Builder().build().also{it.setSurfaceProvider(view.surfaceProvider)}
                    val a=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    preview=p;analysis=a
                    a.setAnalyzer(worker){image->
                        try{
                            if(!active.get())return@setAnalyzer
                            val plane=image.planes[0];val buffer=plane.buffer
                            val w=image.width;val h=image.height
                            val bytes=ByteArray(w*h)
                            val stride=plane.rowStride;val step=plane.pixelStride
                            for(y in 0 until h)for(x in 0 until w){
                                val i=y*stride+x*step
                                if(i<buffer.limit())bytes[y*w+x]=buffer.get(i)
                            }
                            val reader=MultiFormatReader().apply{setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),DecodeHintType.TRY_HARDER to true))}
                            val source=PlanarYUVLuminanceSource(bytes,w,h,0,0,w,h,false)
                            val decoded=reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
                            val pair=InputPairing.parse(decoded)
                            main.execute{if(active.compareAndSet(true,false))result(pair)}
                        }catch(_:Exception){}finally{image.close()}
                    }
                    provider.get().bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,p,a)
                }.onFailure{error="无法启动扫码相机"}
            }
        },main)
        onDispose{
            active.set(false);analysis?.clearAnalyzer()
            if(provider.isDone)runCatching{listOfNotNull(preview,analysis).forEach{provider.get().unbind(it)}}
            worker.shutdownNow()
        }
    }
    Dialog(onDismissRequest=onClose){
        Surface(shape=MaterialTheme.shapes.medium){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("扫描电脑上的配对二维码",style=MaterialTheme.typography.titleMedium)
                AndroidView(factory={view},modifier=Modifier.fillMaxWidth().height(300.dp))
                if(error.isNotEmpty())Text(error)
                TextButton(onClick=onClose,modifier=Modifier.fillMaxWidth()){Text("取消")}
            }
        }
    }
}
