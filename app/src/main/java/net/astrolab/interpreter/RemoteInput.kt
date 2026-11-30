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

internal data class InputPairing(val hosts:List<String>,val port:Int,val pin:String,val key:String,val authenticated:Boolean=false){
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
            require(hosts.all{h->
                val p=h.split('.').map{it.toIntOrNull()?:-1}
                p.size==4&&p.all{it in 0..255}&&(p[0]==10||p[0]==172&&p[1] in 16..31||p[0]==192&&p[1]==168||p[0]==169&&p[1]==254)
            })
            val port=json.getInt("port");require(port in 1..65535)
            val pin=json.getString("pin");val key=json.getString("key")
            require(pin.matches(Regex("[0-9a-f]{64}"))&&key.matches(Regex("[0-9a-f]{64}")))
            return InputPairing(hosts,port,pin,key)
        }
    }
}

internal object RemoteInputClient{
    fun pair(bootstrap:InputPairing,host:String):InputPairing{
        require(!bootstrap.authenticated)
        val reply=exchange(bootstrap,host,"pair",null)
        check(reply.getBoolean("ok"))
        val key=reply.getString("key")
        require(key.matches(Regex("[0-9a-f]{64}"))&&key!=bootstrap.key)
        return bootstrap.copy(key=key,authenticated=true)
    }
    fun push(pair:InputPairing,host:String,text:String):Boolean{
        require(pair.authenticated)
        require(text.isNotBlank()&&text.toByteArray(Charsets.UTF_8).size<=4096&&text.none{it.code<32||it.code in 127..159||it=='\u2028'||it=='\u2029'})
        return exchange(pair,host,"input",text).getBoolean("ok")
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
        val context=SSLContext.getInstance("TLSv1.3").apply{init(null,arrayOf(trust),null)}
        val id=UUID.randomUUID().toString()
        val request=JSONObject().put("v",1).put("id",id).put("key",pair.key).put("op",op)
        if(text!=null)request.put("text",text)
        val body=request.toString().toByteArray(Charsets.UTF_8)
        require(body.size in 1..8192)
        Socket().use{raw->
            raw.connect(InetSocketAddress(host,pair.port),4000)
            raw.soTimeout=8000
            (context.socketFactory.createSocket(raw,host,pair.port,true) as SSLSocket).use{s->
                s.enabledProtocols=arrayOf("TLSv1.3")
                s.sslParameters=s.sslParameters.apply{applicationProtocols=arrayOf("interpreter-input/1")}
                s.startHandshake()
                check(s.applicationProtocol=="interpreter-input/1")
                val out=DataOutputStream(s.outputStream);out.writeInt(body.size);out.write(body);out.flush()
                val input=DataInputStream(s.inputStream);val n=input.readInt()
                check(n in 1..8192)
                val response=ByteArray(n);input.readFully(response)
                val reply=JSONObject(String(response,Charsets.UTF_8))
                check(reply.getString("id")==id)
                return reply
            }
        }
    }
}
