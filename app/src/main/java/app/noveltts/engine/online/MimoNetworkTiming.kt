package app.noveltts.engine.online

import app.noveltts.engine.RequestTiming
import okhttp3.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/** Timing only: never retain addresses, headers, credentials or exception messages. */
internal class MimoNetworkTiming(private val timing: RequestTiming) : EventListener() {
    override fun dnsStart(call: Call, domainName: String) = timing.enter("mimo-dns")
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) = timing.mark("mimo-dns-done")
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) = timing.enter("mimo-connect")
    override fun secureConnectStart(call: Call) = timing.enter("mimo-tls")
    override fun secureConnectEnd(call: Call, handshake: Handshake?) = timing.mark("mimo-tls-done")
    override fun connectionAcquired(call: Call, connection: Connection) = timing.enter("mimo-send")
    override fun requestBodyEnd(call: Call, byteCount: Long) = timing.enter("mimo-wait-headers")
    override fun responseHeadersEnd(call: Call, response: Response) = timing.enter("mimo-read-body")
    override fun responseBodyStart(call: Call) = timing.mark("mimo-body-open")
    override fun responseBodyEnd(call: Call, byteCount: Long) = timing.mark("mimo-body-done")
}
