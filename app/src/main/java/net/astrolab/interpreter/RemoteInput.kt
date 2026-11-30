package net.astrolab.interpreter

import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal fun isPrivateInputHost(host:String):Boolean{
    val parts=host.split('.')
    if(parts.size!=4||parts.any{it.isEmpty()||it.length>3||it.any{c->c !in '0'..'9'}||it.length>1&&it[0]=='0'})return false
    val p=parts.map{it.toInt()}
    return p.all{it in 0..255}&&(p[0]==10||p[0]==172&&p[1] in 16..31||p[0]==192&&p[1]==168||p[0]==169&&p[1]==254)
}
internal data class InputPairing(val hosts:List<String>,val port:Int,val pin:String,val key:String,val authenticated:Boolean=false,val service:String="",val deviceNames:Boolean=false,val deviceName:String="",val localAddress:String=""){
    override fun toString()="InputPairing(redacted)"
    companion object{
        fun parse(value:String):InputPairing{
            val input=value.trim()
            require(input.startsWith("IT1:")&&input.length<=4096)
            val json=JSONObject(String(Base64.decode(input.substring(4),Base64.DEFAULT),Charsets.UTF_8))
            require(json.getInt("v")==1)
            val addresses=json.getJSONArray("hosts")
            require(addresses.length() in 1..16)
            val hosts=(0 until addresses.length()).map{addresses.getString(it)}.distinct()
            require(hosts.all(::isPrivateInputHost))
            val port=json.getInt("port");require(port in 1..65535)
            val pin=json.getString("pin");val key=json.getString("key")
            require(pin.matches(Regex("[0-9a-f]{64}"))&&key.matches(Regex("[0-9a-f]{64}")))
            val service=json.optString("service")
            require(service.isEmpty()||service=="IT-"+pin.take(20))
            return InputPairing(hosts,port,pin,key,service=service,deviceNames=json.optBoolean("deviceNames"))
        }
    }
}

internal fun safeInputDeviceName(value:String)=value.filterNot{it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'}.trim().take(48)
internal fun inputDeviceName()=safeInputDeviceName(Build.MODEL).ifBlank{"Android"}
internal data class InputStatus(val pair:InputPairing,val armed:Boolean)
internal data class InputResult(val pair:InputPairing,val accepted:Boolean,val error:String="")
internal fun inputErrorMessage(code:String):String=when(code){
    "AX_PERMISSION"->"电脑辅助功能权限未生效"
    "SECURE_INPUT"->"电脑安全输入已启用"
    "NO_FOCUS"->"目标文本框未获得焦点"
    "UNSUPPORTED_FIELD"->"目标控件不支持文本插入"
    "AX_WRITE_FAILED"->"系统文本插入失败"
    else->"输入未授权或请求已被拒绝"
}
internal enum class InputFailureStage { TCP, TLS, RESPONSE }
internal class InputConnectionFailure(val stage:InputFailureStage,val address:String,val port:Int,cause:Exception):java.io.IOException("Remote input connection failed",cause)
internal fun inputConnectionMessage(error:Throwable):String{
    if(error !is InputConnectionFailure)return "配对或连接处理失败"
    val address=error.address+":"+error.port
    return when(error.stage){
        InputFailureStage.TCP -> "TCP 连接失败（"+address+"）"+when(error.cause){
            is java.net.SocketTimeoutException -> "：连接超时"
            is java.net.ConnectException -> "：端口不可达或连接被拒绝"
            else -> "：网络不可达"
        }
        InputFailureStage.TLS -> "TLS 认证失败（"+address+"）：检查证书、系统时间及接收端 TLS 支持"
        InputFailureStage.RESPONSE -> "接收端未返回有效响应（"+address+"）"
    }
}
internal object RemoteInputClient{
    private fun named(pair:InputPairing,reply:JSONObject):InputPairing {
        val name=safeInputDeviceName(reply.optString("device"))
        return pair.copy(deviceName=name.ifBlank{pair.deviceName},deviceNames=pair.deviceNames||name.isNotEmpty(),
            localAddress=reply.optString("_localAddress").takeIf(::isPrivateInputHost).orEmpty())
    }
    fun pair(bootstrap:InputPairing,host:String):InputPairing{
        require(!bootstrap.authenticated)
        val reply=exchange(bootstrap,host,"pair",null)
        check(reply.getBoolean("ok"))
        val key=reply.getString("key")
        require(key.matches(Regex("[0-9a-f]{64}"))&&key!=bootstrap.key)
        return named(bootstrap.copy(key=key,authenticated=true),reply)
    }
    fun status(pair:InputPairing,host:String):Boolean=statusInfo(pair,host).armed
    fun statusInfo(pair:InputPairing,host:String):InputStatus{
        require(pair.authenticated)
        val response=exchange(pair,host,"status",null)
        check(response.getBoolean("ok"))
        return InputStatus(named(pair,response),response.getBoolean("armed"))
    }
    fun push(pair:InputPairing,host:String,text:String):Boolean=pushInfo(pair,host,text).accepted
    fun pushInfo(pair:InputPairing,host:String,text:String):InputResult{
        require(pair.authenticated)
        require(text.isNotBlank()&&text.toByteArray(Charsets.UTF_8).size<=4096&&text.none{it.code<32||it.code in 127..159||it=='\u2028'||it=='\u2029'})
        val reply=exchange(pair,host,"input",text)
        return InputResult(named(pair,reply),reply.getBoolean("ok"),reply.optString("error"))
    }
    private fun exchange(pair:InputPairing,host:String,op:String,text:String?):JSONObject{
        check(Build.VERSION.SDK_INT>=29){"Android 10 or newer is required"}
        require(host in pair.hosts)
        val expected=pair.pin.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<X509Certificate>,authType:String){throw java.security.cert.CertificateException("Unexpected client certificate")}
            override fun checkServerTrusted(chain:Array<X509Certificate>,authType:String){
                if(chain.size!=1)throw java.security.cert.CertificateException("Unexpected certificate chain")
                chain[0].checkValidity()
                val actual=MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                if(!MessageDigest.isEqual(expected,actual))throw java.security.cert.CertificateException("Pairing fingerprint mismatch")
            }
        }
        val context=SSLContext.getInstance("TLS").apply{init(null,arrayOf(trust),null)}
        val id=UUID.randomUUID().toString()
        val request=JSONObject().put("v",1).put("id",id).put("key",pair.key).put("op",op)
        if(text!=null)request.put("text",text)
        if(pair.deviceNames)request.put("device",inputDeviceName())
        val body=request.toString().toByteArray(Charsets.UTF_8)
        require(body.size in 1..8192)
        var stage=InputFailureStage.TCP
        try { Socket().use{raw->
            raw.connect(InetSocketAddress(host,pair.port),4000)
            stage=InputFailureStage.TLS
            raw.soTimeout=8000
            (context.socketFactory.createSocket(raw,host,pair.port,true) as SSLSocket).use{s->
                s.enabledProtocols=arrayOf("TLSv1.3","TLSv1.2")
                s.sslParameters=s.sslParameters.apply{applicationProtocols=arrayOf("interpreter-input/1")}
                s.startHandshake()
                check(s.session.protocol in setOf("TLSv1.3","TLSv1.2") && s.applicationProtocol=="interpreter-input/1")
                stage=InputFailureStage.RESPONSE
                val out=DataOutputStream(s.outputStream);out.writeInt(body.size);out.write(body);out.flush()
                val input=DataInputStream(s.inputStream);val n=input.readInt()
                check(n in 1..8192)
                val response=ByteArray(n);input.readFully(response)
                val reply=JSONObject(String(response,Charsets.UTF_8))
                check(reply.getString("id")==id)
                reply.put("_localAddress",s.localAddress.hostAddress.orEmpty())
                return reply
            }
        } }catch(e:Exception){throw InputConnectionFailure(stage,host,pair.port,e)}
    }
}

/** Pairing credentials never leave encrypted local storage; bootstrap QR is not saved. */
internal class InputPairStore(context:android.content.Context){
    private val prefs=context.getSharedPreferences("remote_input",android.content.Context.MODE_PRIVATE)
    private val alias="interpreter_remote_input_v1"
    private fun store()=java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun key():javax.crypto.SecretKey{
        (store().getKey(alias,null) as? javax.crypto.SecretKey)?.let{return it}
        return javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore").apply{
            init(android.security.keystore.KeyGenParameterSpec.Builder(alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    fun save(pair:InputPairing,host:String){
        require(pair.authenticated&&host in pair.hosts)
        val data=JSONObject().put("v",1).put("hosts",org.json.JSONArray(pair.hosts))
            .put("port",pair.port).put("pin",pair.pin).put("key",pair.key)
            .put("service",pair.service).put("deviceNames",pair.deviceNames).put("deviceName",pair.deviceName).put("host",host).toString().toByteArray(Charsets.UTF_8)
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,key())
        val encoded=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(data),Base64.NO_WRAP)
        check(!prefs.getBoolean("forget_pending",false))
        check(prefs.edit().putString("paired",encoded).commit())
    }
    fun load():Pair<InputPairing,String>?{
        check(!prefs.getBoolean("forget_pending",false)){"Pairing revocation pending"}
        val raw=prefs.getString("paired",null)?:return null
        val parts=raw.split(":");require(parts.size==2)
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,key(),javax.crypto.spec.GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        val plain=cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP))
        val json=JSONObject(String(plain,Charsets.UTF_8))
        val pair=InputPairing.parse("IT1:"+Base64.encodeToString(plain,Base64.NO_WRAP)).copy(authenticated=true,deviceName=safeInputDeviceName(json.optString("deviceName")))
        return pair to json.optString("host").takeIf{it in pair.hosts}.orEmpty().ifBlank{pair.hosts.first()}
    }
    fun forget(){
        // Remove the encryption key as well as the ciphertext, independently of peer availability.
        check(prefs.edit().putBoolean("forget_pending",true).commit())
        val keys=store()
        if(keys.containsAlias(alias))keys.deleteEntry(alias)
        check(prefs.edit().remove("paired").remove("forget_pending").commit())
    }
}

/** Discovery is untrusted routing metadata. Every connection still checks its paired certificate pin. */
internal object InputDiscovery{
    @Suppress("DEPRECATION")
    fun resolve(context:android.content.Context,pair:InputPairing):Pair<InputPairing,String>?{
        if(pair.service.isBlank())return null
        val nsd=context.getSystemService(android.content.Context.NSD_SERVICE) as? android.net.nsd.NsdManager?:return null
        val done=java.util.concurrent.CountDownLatch(1)
        val resolving=java.util.concurrent.atomic.AtomicBoolean(false)
        val active=java.util.concurrent.atomic.AtomicBoolean(true)
        val result=java.util.concurrent.atomic.AtomicReference<Pair<InputPairing,String>?>(null)
        val listener=object:android.net.nsd.NsdManager.DiscoveryListener{
            override fun onDiscoveryStarted(type:String){}
            override fun onDiscoveryStopped(type:String){done.countDown()}
            override fun onStartDiscoveryFailed(type:String,code:Int){done.countDown()}
            override fun onStopDiscoveryFailed(type:String,code:Int){done.countDown()}
            override fun onServiceLost(service:android.net.nsd.NsdServiceInfo){}
            override fun onServiceFound(service:android.net.nsd.NsdServiceInfo){
                if(!active.get()||service.serviceName!=pair.service||!resolving.compareAndSet(false,true))return
                runCatching{nsd.resolveService(service,object:android.net.nsd.NsdManager.ResolveListener{
                    override fun onResolveFailed(service:android.net.nsd.NsdServiceInfo,error:Int){resolving.set(false)}
                    override fun onServiceResolved(service:android.net.nsd.NsdServiceInfo){
                        if(!active.get())return
                        val host=service.host?.hostAddress
                        val port=service.port
                        if(host!=null&&isPrivateInputHost(host)&&port in 1..65535){
                            result.set(pair.copy(hosts=(listOf(host)+pair.hosts).distinct().take(16),port=port) to host)
                        }
                        done.countDown()
                    }
                })}.onFailure{resolving.set(false)}
            }
        }
        return try{
            nsd.discoverServices("_it-input._tcp.",android.net.nsd.NsdManager.PROTOCOL_DNS_SD,listener)
            done.await(4,java.util.concurrent.TimeUnit.SECONDS);result.get()
        }catch(_:Exception){null}finally{
            active.set(false);runCatching{nsd.stopServiceDiscovery(listener)}
        }
    }
}
