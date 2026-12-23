package app.noveltts.engine.online

import app.noveltts.data.voicepack.*
import app.noveltts.engine.PackVoiceCheck
import app.noveltts.engine.VoiceCheckResult
import app.noveltts.engine.api.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger

class BaiduPackCheckTest {
    private val voice=VoiceDescriptor("noveltts:p:bdotts:a","p","p","bdotts","a","0","度小美","zh",0,true,24000,
        1f,1f,1f,"",false,true,null,contentRevision="rev",connection=OnlinePack.baidu,accountStamp="session")
    private val inert=object:SynthesisHandle { override fun cancel() {} }

    @Test fun limitsAndUnicodeRoundTrip() {
        val gbk=Charset.forName("GBK")
        val text="春".repeat(510)+"。"+"🙂+ & "+ "abc".repeat(700)
        val parts=BaiduSpeech.chunks(text)
        assertEquals(text,parts.joinToString(""))
        assertEquals("春".repeat(510)+"。",parts.first())
        assertTrue(parts.all { it.toByteArray(gbk).size < 1024 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
        assertEquals(1,BaiduSpeech.chunks("A".repeat(1023)).size)
        assertEquals(2,BaiduSpeech.chunks("A".repeat(1024)).size)
    }

    @Test fun providerErrorsAreScoped() {
        for(code in listOf(110,111)) assertEquals(401,BaiduSpeech.serviceFailure(JSONObject().put("error_code",code)).status)
        for(code in listOf(15,16,17,18)) assertEquals(429,BaiduSpeech.serviceFailure(JSONObject().put("err_no",code)).status)
        for(code in listOf(502,6)) assertEquals(SynthesisError.SERVICE_ACCESS,BaiduSpeech.serviceFailure(JSONObject().put("err_no",code)).status)
        assertEquals(400,BaiduSpeech.serviceFailure(JSONObject().put("err_no",501)).status)
        assertNotEquals(400,BaiduSpeech.serviceFailure(JSONObject().put("err_no",503)).status)
        for(code in listOf(401,429,SynthesisError.NETWORK_FAILED,SynthesisError.SERVICE_ACCESS,SynthesisError.UNSUPPORTED_AUDIO,503))
            assertTrue(PackVoiceCheck.failure(code,null).pause)
    }

    @Test fun successfulProbeRequiresNonSilentPcm() = runBlocking {
        suspend fun run(data:ByteArray) = PackVoiceCheck.test(500) { cb ->
            cb.onStart(24_000,2,1); cb.onAudio(data,2,2); cb.onComplete(); inert
        }
        assertTrue(run(byteArrayOf(0,0,1,0)).passed)
        assertEquals(OnlineVoiceAccess.PROBE_FAILED,run(byteArrayOf(1,0,0,0)).status)
        assertFalse(PackVoiceCheck.eligible(voice.copy(userEnabled=false)))
        assertFalse(PackVoiceCheck.eligible(voice.copy(accountStamp=null)))
        assertTrue(PackVoiceCheck.eligible(voice.copy(usable=false, onlineStatus=OnlineVoiceAccess.PROBE_FAILED)))
    }

    @Test fun serialGapAndPauseLeaveRemainingUntested() = runBlocking {
        val events=mutableListOf<String>()
        var completed=0L
        PackVoiceCheck.run(List(4){voice.copy(voiceCode=it.toString())},25,check={ v ->
            if(v.voiceCode=="2") PackVoiceCheck.failure(429,null)
            else if(v.voiceCode=="0") PackVoiceCheck.failure(400,null) else VoiceCheckResult(200,"ok")
        },onStart={ v ->
            if(completed!=0L) assertTrue((System.nanoTime()-completed)/1_000_000 >= 23)
            events += "start"+v.voiceCode
        },onResult={ v,_ -> completed=System.nanoTime();events += "end"+v.voiceCode })
        assertEquals(listOf("start0","end0","start1","end1","start2","end2"),events)
    }

    @Test fun stopCancelsInflightProbeAndPreventsNextRequest() = runBlocking {
        val started=CompletableDeferred<Unit>(); val cancelled=AtomicInteger(); var count=0
        val job=launch {
            PackVoiceCheck.run(listOf(voice,voice),1,check={
                PackVoiceCheck.test(5_000) { started.complete(Unit)
                    object:SynthesisHandle { override fun cancel(){cancelled.incrementAndGet()} }
                }
            },onStart={count++},onResult={_,_->fail("cancelled probe should not produce a row")})
        }
        started.await();job.cancelAndJoin()
        assertEquals(1,cancelled.get());assertEquals(1,count)
    }

    @Test fun timeoutIsRetryableAndVoiceFailureIsRevisionAndAccountScoped() = runBlocking {
        val result=PackVoiceCheck.test(25){inert}
        assertTrue(result.pause)
        val pack=VoicePack(id="p",name="p",contentRevision="rev")
        OnlineVoiceAccess.clear("p")
        try {
            assertTrue(OnlineVoiceAccess.record(voice,OnlineVoiceAccess.PROBE_FAILED))
            assertFalse(OnlineVoiceAccess.record(voice,422))
            assertEquals(OnlineVoiceAccess.PROBE_FAILED,OnlineVoiceAccess.status(pack,"session",voice.engineCode,"a"))
            assertNull(OnlineVoiceAccess.status(pack,"other",voice.engineCode,"a"))
            assertNull(OnlineVoiceAccess.status(pack,"session",voice.engineCode,"b"))
            assertNull(OnlineVoiceAccess.status(pack.copy(contentRevision="v2"),"session",voice.engineCode,"a"))
            OnlineVoiceAccess.record(voice,200)
            assertEquals(200,OnlineVoiceAccess.status(pack,"session",voice.engineCode,"a"))
        } finally {OnlineVoiceAccess.clear("p")}
    }

    @Test fun probeEvidenceIsScopedByEngineEvenWhenVoiceCodesMatch() {
        val pack=VoicePack(id="p",name="p",contentRevision="rev")
        val edge=voice.copy(systemName="noveltts:p:edgetts:a",engineCode="edgetts",connection=null,accountStamp=null)
        val clipchamp=voice.copy(systemName="noveltts:p:clipchamp:a",engineCode="clipchamp",connection=null,accountStamp=null)
        OnlineVoiceAccess.clear("p")
        try {
            assertTrue(OnlineVoiceAccess.record(clipchamp,403))
            assertEquals(403,OnlineVoiceAccess.status(pack,null,clipchamp.engineCode,clipchamp.voiceCode))
            assertNull(OnlineVoiceAccess.status(pack,null,edge.engineCode,edge.voiceCode))

            assertTrue(OnlineVoiceAccess.record(clipchamp,401))
            assertEquals(401,OnlineVoiceAccess.status(pack,null,clipchamp.engineCode,clipchamp.voiceCode))
            assertNull(OnlineVoiceAccess.status(pack,null,edge.engineCode,edge.voiceCode))
        } finally {OnlineVoiceAccess.clear("p")}
    }
}
