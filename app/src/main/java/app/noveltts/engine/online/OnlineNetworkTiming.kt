package app.noveltts.engine.online

import app.noveltts.engine.RequestTiming
import okhttp3.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Unified desensitized network-stage EventListener for all OnlineEngineAdapter backends.
 * Never retains URLs, hosts, headers, credentials, or exception messages.
 */
internal class OnlineNetworkTiming(
    private val timing: RequestTiming,
    private val prefix: String = "online",
) : EventListener() {
    override fun dnsStart(call: Call, domainName: String) = timing.enter("$prefix-dns")
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) = timing.mark("$prefix-dns-done")
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) = timing.enter("$prefix-connect")
    override fun secureConnectStart(call: Call) = timing.enter("$prefix-tls")
    override fun secureConnectEnd(call: Call, handshake: Handshake?) = timing.mark("$prefix-tls-done")
    override fun connectionAcquired(call: Call, connection: Connection) = timing.enter("$prefix-send")
    override fun requestBodyEnd(call: Call, byteCount: Long) = timing.enter("$prefix-wait-headers")
    override fun responseHeadersEnd(call: Call, response: Response) = timing.enter("$prefix-read-body")
    override fun responseBodyStart(call: Call) = timing.mark("$prefix-body-open")
    override fun responseBodyEnd(call: Call, byteCount: Long) = timing.mark("$prefix-body-done")
}
