package net.astrolab.interpreter

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

internal data class FrostFrame(val bitmap:ImageBitmap,val origin:Offset,val sourceSize:IntSize)
internal class FrostBackdrop {
    val dirty=Channel<Unit>(Channel.CONFLATED)
    var recorder:((androidx.compose.ui.graphics.layer.GraphicsLayer,IntSize,Color)->Unit)?=null
    var origin=Offset.Zero
    var frame by mutableStateOf<FrostFrame?>(null)
    fun refresh(){dirty.trySend(Unit)}
}

/** Capture only the in-app content behind the glass, never the display or other apps.
 * The second layer rasterizes at 1/6 resolution. Blur runs off the UI thread and
 * requests are coalesced. No continuous redraw when the source is idle. */
@Composable internal fun Modifier.frostSource(backdrop:FrostBackdrop,enabled:Boolean,base:Color):Modifier {
    if(!enabled)return this
    val source=rememberGraphicsLayer()
    val sample=rememberGraphicsLayer()
    LaunchedEffect(backdrop,source,sample,base){
        var logged=false
        var failures=0
        for(signal in backdrop.dirty){
            if(failures>=3)continue
            delay(100)
            val original=source.size
            if(original.width<=0||original.height<=0||source.isReleased||sample.isReleased)continue
            val low=IntSize((original.width/6).coerceIn(1,256),(original.height/6).coerceIn(1,420))
            val origin=backdrop.origin
            try{
                // toImageBitmap uses the Compose graphics layer, not a screenshot API.
                // It can be unsupported on some hardware; leave the neutral tint fallback in that case.
                // Record using the density and layout direction from the source draw below.
                val draw=backdrop.recorder?:continue
                draw(sample,low,base)
                val bitmap=sample.toImageBitmap().asAndroidBitmap()
                val blurred=withContext(Dispatchers.Default){blurSmallBitmap(bitmap)}
                backdrop.frame=FrostFrame(blurred.asImageBitmap(),origin,original)
                failures=0
                if(!logged){android.util.Log.i("VellumFrost","Backdrop capture active: "+low.width+"x"+low.height);logged=true}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                backdrop.frame=null;failures++
                if(failures==1)android.util.Log.w("VellumFrost","Backdrop unavailable: "+e.javaClass.simpleName)
            }
        }
    }
    DisposableEffect(backdrop){onDispose{backdrop.recorder=null;backdrop.frame=null}}
    return onGloballyPositioned{backdrop.origin=it.positionInRoot();backdrop.refresh()}
        .drawWithContent{
            source.record{this@drawWithContent.drawContent()}
            drawLayer(source)
            val capturedDensity=androidx.compose.ui.unit.Density(density,fontScale)
            val direction=layoutDirection
            backdrop.recorder={layer,low,bg->
                layer.record(capturedDensity,direction,low){
                    drawRect(bg)
                    scale(low.width.toFloat()/source.size.width,low.height.toFloat()/source.size.height,pivot=Offset.Zero){
                        drawLayer(source)
                    }
                }
            }
            backdrop.refresh()
        }
}

/** Three separable box passes approximate a Gaussian. All pixels are opaque,
 * because the sampling layer is composited over the paper color first. */
private fun blurSmallBitmap(bitmap:Bitmap):Bitmap{
    val w=bitmap.width;val h=bitmap.height
    val software=if(bitmap.config==Bitmap.Config.HARDWARE)bitmap.copy(Bitmap.Config.ARGB_8888,false) else bitmap
    val pixels=IntArray(w*h)
    software.getPixels(pixels,0,w,0,0,w,h)
    var src=pixels
    var dst=IntArray(w*h)
    val radius=3
    fun pass(horizontal:Boolean){
        val lines=if(horizontal)h else w
        val length=if(horizontal)w else h
        val stride=if(horizontal)1 else w
        val width=radius*2+1
        for(line in 0 until lines){
            val start=if(horizontal)line*w else line
            var r=0;var g=0;var b=0
            fun color(index:Int)=src[start+index.coerceIn(0,length-1)*stride]
            for(k in -radius..radius){val c=color(k);r+=(c shr 16)and 255;g+=(c shr 8)and 255;b+=c and 255}
            for(i in 0 until length){
                dst[start+i*stride]=(255 shl 24) or ((r/width) shl 16) or ((g/width) shl 8) or (b/width)
                val remove=color(i-radius);val add=color(i+radius+1)
                r+=((add shr 16)and 255)-((remove shr 16)and 255)
                g+=((add shr 8)and 255)-((remove shr 8)and 255)
                b+=(add and 255)-(remove and 255)
            }
        }
        val tmp=src;src=dst;dst=tmp
    }
    repeat(3){pass(true);pass(false)}
    return Bitmap.createBitmap(src,w,h,Bitmap.Config.ARGB_8888)
}

@Composable internal fun Modifier.frostSample(backdrop:FrostBackdrop?):Modifier{
    if(backdrop==null)return this
    var origin by remember(backdrop){mutableStateOf(Offset.Zero)}
    return onGloballyPositioned{origin=it.positionInRoot()}
        .drawWithContent{
            backdrop.frame?.let{f->
                val relative=f.origin-origin
                drawImage(f.bitmap,dstOffset=IntOffset(relative.x.roundToInt(),relative.y.roundToInt()),
                    dstSize=f.sourceSize,filterQuality=FilterQuality.Low)
            }
            drawContent()
        }
}
