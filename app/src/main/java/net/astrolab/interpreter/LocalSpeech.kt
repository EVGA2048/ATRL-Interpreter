package net.astrolab.interpreter

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Optional private voice packs; synthesis and playback are entirely on-device. */
internal class LocalSpeech(private val context:Context){
    private val worker=Executors.newSingleThreadExecutor()
    private val generation=AtomicInteger()
    @Volatile private var track:AudioTrack?=null
    private var loaded=""
    private var model:OfflineTts?=null
    private fun folder(code:String)=File(context.filesDir,"voices/"+if(code=="ru")"ru" else "zh-en")
    fun available(code:String):Boolean{
        if(code !in setOf("ru","zh","en"))return false
        val dir=folder(code)
        val files=if(code=="ru")listOf("model.onnx","tokens.txt") else listOf("model.onnx","tokens.txt","lexicon.txt","date.fst","number.fst","phone.fst","new_heteronym.fst")
        return File(dir,"ready").length()>0&&files.all{File(dir,it).isFile&&File(dir,it).length()>0}&&File(dir,"model.onnx").length()>1_000_000
    }
    private fun load(code:String):OfflineTts{
        val dir=folder(code);val key=dir.absolutePath
        if(loaded==key&&model!=null)return model!!
        model?.release();model=null;loaded=""
        check(available(code)){"Voice pack missing"}
        val vits=OfflineTtsVitsModelConfig(model=File(dir,"model.onnx").path,tokens=File(dir,"tokens.txt").path,
            lexicon=if(code=="ru")"" else File(dir,"lexicon.txt").path)
        val rules=if(code=="ru")"" else listOf("date.fst","number.fst","phone.fst","new_heteronym.fst").joinToString(","){File(dir,it).path}
        val t=OfflineTts(config=OfflineTtsConfig(model=OfflineTtsModelConfig(vits=vits,numThreads=2,provider="cpu"),ruleFsts=rules,maxNumSentences=1))
        model=t;loaded=key
        return t
    }
    fun speak(text:String,code:String,onError:()->Unit){
        val ticket=generation.get()
        worker.execute{
            if(generation.get()!=ticket)return@execute
            runCatching{
                val t=load(code)
                for(part in text.trim().chunked(220)){
                    if(generation.get()!=ticket)break
                    val started=SystemClock.elapsedRealtime()
                    val audio=t.generate(part,0,1f)
                    val samples=audio.samples
                    check(samples.isNotEmpty()&&audio.sampleRate>0){"No synthesized audio"}
                    val pcm=ShortArray(samples.size){i->(samples[i].coerceIn(-1f,1f)*32767).toInt().toShort()}
                    if(generation.get()!=ticket)break
                    val minimum=AudioTrack.getMinBufferSize(audio.sampleRate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
                    check(minimum>0)
                    val out=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(audio.sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(minimum*2).build()
                    track=out
                    try{
                        check(out.state==AudioTrack.STATE_INITIALIZED)
                        out.play()
                        var offset=0
                        while(offset<pcm.size&&generation.get()==ticket){
                            val written=out.write(pcm,offset,minOf(2048,pcm.size-offset),AudioTrack.WRITE_BLOCKING)
                            check(written>0);offset+=written
                        }
                        val deadline=SystemClock.elapsedRealtime()+2000+pcm.size*1000L/audio.sampleRate
                        while(generation.get()==ticket&&out.playbackHeadPosition<offset&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(20)
                        android.util.Log.d("InterpreterTTS","local language="+code+" samples="+pcm.size+" elapsed="+(SystemClock.elapsedRealtime()-started))
                    }finally{
                        track=null;runCatching{out.stop()};out.release()
                    }
                }
            }.onFailure{e->if(generation.get()==ticket){android.util.Log.w("InterpreterTTS","Local synthesis failed",e);onError()}}
        }
    }
    fun stop(){generation.incrementAndGet();runCatching{track?.pause();track?.flush()}}
}
