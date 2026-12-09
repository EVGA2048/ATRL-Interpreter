package net.astrolab.interpreter

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.random.Random

internal val LocalVellum = staticCompositionLocalOf { false }
internal val LocalVellumDark = staticCompositionLocalOf { false }

/** Deterministic, tiny monochrome grain tile. No image downloads, screen captures,
 * per-frame random numbers, or offscreen blurring of the live transcript. */
private object PaperGrain {
    private val light by lazy { make(false) }
    private val dark by lazy { make(true) }
    fun tile(darkMode:Boolean)=if(darkMode)dark else light
    private fun make(dark:Boolean):Bitmap {
        val n=256
        val random=Random(2719)
        val pixels=IntArray(n*n)
        val base=if(dark) intArrayOf(25,27,30) else intArrayOf(245,246,243)

        for(y in 0 until n)for(x in 0 until n){
            val grain=random.nextInt(-3,4)
            val fiber=if(random.nextInt(100)<2)-2 else 0
            val v=grain+fiber
            val r=(base[0]+v).coerceIn(0,255)
            val g=(base[1]+v).coerceIn(0,255)
            val b=(base[2]+v).coerceIn(0,255)
            pixels[y*n+x]=(255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels,n,n,Bitmap.Config.ARGB_8888)
    }
}

internal fun Modifier.vellumPaper(enabled:Boolean,dark:Boolean):Modifier {
    if(!enabled)return this
    return drawWithCache {
        val tile=PaperGrain.tile(dark)
        val shader=BitmapShader(tile,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT)
        shader.setLocalMatrix(Matrix().apply{setScale(1f,1f)})
        val paint=Paint(Paint.FILTER_BITMAP_FLAG).apply{this.shader=shader}
        onDrawBehind{drawIntoCanvas{it.nativeCanvas.drawRect(0f,0f,size.width,size.height,paint)}}
    }
}

/** Low-cost frosted material: translucent tint over the paper, smooth lighting,
 * hairline rim. Does not claim to blur live content. */
@Composable internal fun Modifier.vellumGlass(
    shape:Shape=RoundedCornerShape(18.dp),
    plain:Color=MaterialTheme.colorScheme.surfaceVariant,
    rim:Boolean=true,
    backdrop:FrostBackdrop?=null
):Modifier {
    if(!LocalVellum.current)return clip(shape).background(plain)
    val dark=LocalVellumDark.current
    val fallback=if(backdrop==null)false else remember(backdrop){derivedStateOf{backdrop.frame==null}}.value
    val tint=if(fallback) listOf(if(dark)Color(0xFF292D32) else Color(0xFFF7F8F6),
        if(dark)Color(0xFF24272B) else Color(0xFFF0F2F1))
    else if(dark) listOf(Color(0xFF2E3237).copy(alpha=.60f),Color(0xFF25292E).copy(alpha=.66f))
        else listOf(Color(0xFFF8F9F7).copy(alpha=.58f),Color(0xFFF1F3F2).copy(alpha=.68f))
    val edge=if(dark)listOf(Color.White.copy(alpha=.17f),Color.Black.copy(alpha=.24f))
        else listOf(Color.White.copy(alpha=.84f),Color(0xFFA1A9AF).copy(alpha=.19f))
    val layer=clip(shape).frostSample(backdrop).background(Brush.verticalGradient(if(!rim&&backdrop==null)listOf(tint.first(),tint.first()) else tint),shape)
    return if(rim)layer.border(.75.dp,Brush.verticalGradient(edge),shape) else layer
}

@Composable internal fun vellumPanelColor():Color =
    if(LocalVellum.current)Color.Transparent else MaterialTheme.colorScheme.surfaceVariant
