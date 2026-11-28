package net.astrolab.interpreter

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.media.MediaScannerConnection
import java.io.File

internal fun exportPhoto(context:Context,bitmap:Bitmap){
    val name="Interpreter_"+java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS",java.util.Locale.US).format(java.util.Date())+".jpg"
    if(Build.VERSION.SDK_INT>=29){
        val resolver=context.contentResolver
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,ContentValues().apply{
            put(MediaStore.Images.Media.DISPLAY_NAME,name);put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES+"/Interpreter");put(MediaStore.Images.Media.IS_PENDING,1)
        })?:error("Cannot create image")
        try{
            resolver.openOutputStream(uri)?.use{check(bitmap.compress(Bitmap.CompressFormat.JPEG,96,it))}?:error("Cannot write image")
            resolver.update(uri,ContentValues().apply{put(MediaStore.Images.Media.IS_PENDING,0)},null,null)
        }catch(e:Throwable){resolver.delete(uri,null,null);throw e}
    }else{
        val folder=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),"Interpreter").apply{mkdirs()}
        val file=File(folder,name)
        try{file.outputStream().use{check(bitmap.compress(Bitmap.CompressFormat.JPEG,96,it))}}
        catch(e:Throwable){file.delete();throw e}
        MediaScannerConnection.scanFile(context,arrayOf(file.absolutePath),arrayOf("image/jpeg"),null)
    }
}

/** Only query the newest image the platform currently permits this app to read. */
internal fun latestGalleryThumbnail(context:Context):Bitmap? = runCatching{
    val resolver=context.contentResolver
    val collection=MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val id=resolver.query(collection,arrayOf(MediaStore.Images.Media._ID),null,null,
        MediaStore.Images.Media.DATE_ADDED+" DESC, "+MediaStore.Images.Media._ID+" DESC")?.use{
        if(it.moveToFirst())it.getLong(0) else null
    }?:return@runCatching null
    val uri=android.content.ContentUris.withAppendedId(collection,id)
    if(Build.VERSION.SDK_INT>=29)resolver.loadThumbnail(uri,android.util.Size(128,128),null)
    else MediaStore.Images.Thumbnails.getThumbnail(resolver,id,MediaStore.Images.Thumbnails.MINI_KIND,null)
}.getOrNull()
