package net.astrolab.interpreter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

internal data class PhotoRecognition(val bitmap:Bitmap,val text:String,val confidence:Int)
internal class PhotoOcr(private val context:Context){
    private val root=File(context.filesDir,"ocr-lstm-4.1.0")
    private fun prepare(languages:List<String>){
        val dir=File(root,"tessdata").apply{mkdirs()}
        for(lang in languages){
            val model=File(dir,"$lang.traineddata")
            if(!model.isFile||model.length()==0L){
                val part=File(dir,"$lang.tmp")
                context.assets.open("ocr/$lang.traineddata").use{input->part.outputStream().use{input.copyTo(it)}}
                check(part.renameTo(model)){"无法准备识别模型"}
            }
        }
    }
    fun decode(uri:Uri,maxSize:Int=2600):Bitmap {
        val resolver=context.contentResolver
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        resolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,options)}
        require(options.outWidth>0&&options.outHeight>0){"无法读取照片"}
        val scale=BitmapFactory.Options().apply{
            inSampleSize=1
            while(maxOf(options.outWidth,options.outHeight)/inSampleSize>maxSize)inSampleSize*=2
            inPreferredConfig=Bitmap.Config.ARGB_8888
        }
        val image=resolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,scale)}?:error("无法读取照片")
        val orientation=runCatching{resolver.openInputStream(uri)?.use{
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL)
        }}.getOrNull()?:ExifInterface.ORIENTATION_NORMAL
        val matrix=Matrix()
        when(orientation){
            2->matrix.setScale(-1f,1f)
            3->matrix.setRotate(180f)
            4->matrix.setScale(1f,-1f)
            5->{matrix.setRotate(90f);matrix.postScale(-1f,1f)}
            6->matrix.setRotate(90f)
            7->{matrix.setRotate(270f);matrix.postScale(-1f,1f)}
            8->matrix.setRotate(270f)
        }
        if(matrix.isIdentity)return image
        return Bitmap.createBitmap(image,0,0,image.width,image.height,matrix,true).also{if(it!==image)image.recycle()}
    }
    private var regionApi:TessBaseAPI?=null
    private var regionLanguages=""
    private fun languages(language:String)=when(language){"zh"->listOf("chi_sim","eng");"ru"->listOf("rus","eng");"en"->listOf("eng");else->listOf("rus","eng","chi_sim")}
    @Synchronized fun releaseRegions(){regionApi?.recycle();regionApi=null;regionLanguages=""}
    @Synchronized fun regions(image:Bitmap,language:String,live:Boolean=false):List<PhotoTextRegion>{
        val langs=languages(language)
        val key=langs.joinToString("+")
        if(regionApi==null||regionLanguages!=key){
            releaseRegions()
            prepare(langs)
            val api=TessBaseAPI()
            try{check(api.init(root.absolutePath,key,TessBaseAPI.OEM_LSTM_ONLY))}catch(e:Throwable){api.recycle();throw e}
            regionApi=api;regionLanguages=key
            File(context.filesDir,"ocr-3.04").deleteRecursively()
        }
        val api=regionApi!!
        fun read(mode:Int):List<PhotoTextRegion>{
            api.pageSegMode=mode
            api.setVariable("user_defined_dpi","160")
            api.setVariable("preserve_interword_spaces","1")
            api.setImage(image)
            try{
                api.utF8Text
                val iterator=api.resultIterator?:return emptyList()
                val level=TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                try{
                    val results=mutableListOf<PhotoTextRegion>()
                    iterator.begin()
                    do{
                        val text=iterator.getUTF8Text(level)?.trim().orEmpty()
                        val box=iterator.getBoundingRect(level)
                        if(box!=null&&box.width()>3&&box.height()>3&&text.any{it.isLetterOrDigit()}){
                            results.add(PhotoTextRegion(android.graphics.Rect(box),text,iterator.confidence(level)))
                        }
                    }while(results.size<120&&iterator.next(level))
                    return results
                }finally{iterator.delete()}
            }finally{api.clear()}
        }
        val first=read(if(live)TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT else TessBaseAPI.PageSegMode.PSM_AUTO)
        return if(first.none{it.confidence>=45f})read(if(live)TessBaseAPI.PageSegMode.PSM_AUTO else TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT).ifEmpty{first} else first
    }
    @Synchronized fun recognize(uri:Uri,language:String):PhotoRecognition{
        val langs=languages(language)
        prepare(langs)
        val image=decode(uri)
        val api=TessBaseAPI()
        try{
            check(api.init(root.absolutePath,langs.joinToString("+"),TessBaseAPI.OEM_LSTM_ONLY)){"无法载入文字识别模型"}
            api.pageSegMode=TessBaseAPI.PageSegMode.PSM_AUTO
            api.setImage(image)
            val text=api.utF8Text.orEmpty().trim()
            return PhotoRecognition(image,text,api.meanConfidence())
        }catch(e:Throwable){image.recycle();throw e}
        finally{api.recycle()}
    }
}
