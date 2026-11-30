package net.astrolab.interpreter
import org.junit.Assert.*
import org.junit.Test
class RemoteInputTest{
    @Test fun acceptsPrivateIPv4(){
        listOf("10.0.0.1","172.16.0.1","172.31.255.254","192.168.1.1","169.254.2.1").forEach{assertTrue(it,isPrivateInputHost(it))}
    }
    @Test fun rejectsPublicAndAmbiguousAddresses(){
        listOf("8.8.8.8","172.15.0.1","172.32.0.1","127.0.0.1","::1","localhost","192.168.01.1","192.168.1.256","192.168.1.-1","10.1.2","10.1.2.3.","10.1.2.+3","").forEach{assertFalse(it,isPrivateInputHost(it))}
    }
    @Test fun unpairedSenderCannotPushOrCheck(){
        val pair=InputPairing(listOf("192.168.0.1"),10001,"0".repeat(64),"1".repeat(64))
        for(action in listOf<()->Any>({RemoteInputClient.push(pair,"192.168.0.1","Привет")},{RemoteInputClient.status(pair,"192.168.0.1")})){
            try{action();fail("Unpaired request accepted")}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun debugRepresentationDoesNotRevealKey(){
        val key="a".repeat(64)
        val pair=InputPairing(listOf("192.168.0.1"),10001,"0".repeat(64),key)
        assertFalse(pair.toString().contains(key))
    }
}
