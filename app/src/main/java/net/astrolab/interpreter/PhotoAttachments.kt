package net.astrolab.interpreter
import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID

internal class PhotoAttachments(private val context:Context){
    private val stored=File(context.filesDir,"photo-attachments")
    private val staged=File(context.cacheDir,"photo-staging")
    fun stage(uri:Uri):File {
        staged.mkdirs()
        val file=File(staged,UUID.randomUUID().toString().replace("-","")+".img")
        try{
            context.contentResolver.openInputStream(uri)?.use{input->
                file.outputStream().use{out->
                    val buf=ByteArray(65536);var total=0L
                    while(true){val n=input.read(buf);if(n<0)break;total+=n;require(total<=50L*1024*1024);out.write(buf,0,n)}
                }
            }?:error("Cannot read image")
            require(file.length()>0)
            return file
        }catch(e:Throwable){file.delete();throw e}
    }
    fun saveBitmap(bitmap:android.graphics.Bitmap):String{
        staged.mkdirs()
        val temp=File(staged,UUID.randomUUID().toString().replace("-","")+".img")
        try{
            temp.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,94,it))}
            return commit(temp)
        }catch(e:Throwable){temp.delete();throw e}
    }
    fun commit(file:File):String{
        require(file.parentFile==staged&&validPhotoAttachment(file.name)&&file.isFile)
        stored.mkdirs()
        val dest=File(stored,file.name)
        // Cache and files normally share a filesystem; keep source until copy succeeds.
        if(!file.renameTo(dest)){try{file.copyTo(dest);file.delete()}catch(e:Throwable){dest.delete();throw e}}
        return dest.name
    }
    fun file(name:String):File?=if(validPhotoAttachment(name))File(stored,name).takeIf{it.isFile} else null
    fun removeUnused(removed:Set<String>,remaining:Set<String>){(removed-remaining).forEach{file(it)?.delete()}}
    fun cleanStaging(){staged.listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}}
}
