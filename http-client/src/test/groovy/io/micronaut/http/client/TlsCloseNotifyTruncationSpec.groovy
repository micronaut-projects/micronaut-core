package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpVersion
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.client.exceptions.ResponseClosedException
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.runtime.server.EmbeddedServer
import io.netty.handler.ssl.JdkSslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslProvider
import io.netty.handler.ssl.util.SelfSignedCertificate
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import javax.net.ssl.SSLContext
import java.nio.charset.StandardCharsets

/**
 * An HTTPS response body without Content-Length or chunked framing ends when the connection
 * closes. Only the TLS close_notify tells a complete body apart from one that was cut off by the
 * connection closing. A body that ends without close_notify must fail.
 */
class TlsCloseNotifyTruncationSpec extends Specification {
    private static final String BODY = 'a' * 4000

    @Shared
    SSLContext serverSslContext = createServerSslContext()

    @Shared
    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run([
        'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
        'micronaut.http.client.read-timeout'                       : '10s',
    ])

    @Shared
    HttpClient client = ctx.createBean(HttpClient)

    void "an eof-delimited https body cut without close_notify fails a buffered exchange (split: #split)"() {
        given:
        ServerSocket upstream = startUpstream(true, false, split)

        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("https://127.0.0.1:$upstream.localPort/"), String)

        then:
        def e = thrown(Exception)
        causedByResponseClosed(e)
        response == null

        cleanup:
        upstream.close()

        where:
        split << [false, true]
    }

    void "an eof-delimited https body cut without close_notify fails a streamed body (split: #split)"() {
        given:
        ServerSocket upstream = startUpstream(true, false, split)

        when:
        Flux.from(client.dataStream(HttpRequest.GET("https://127.0.0.1:$upstream.localPort/"))).collectList().block()

        then:
        def e = thrown(Exception)
        causedByResponseClosed(e)

        cleanup:
        upstream.close()

        where:
        split << [false, true]
    }

    void "an eof-delimited https body ended with close_notify is complete"() {
        given:
        ServerSocket upstream = startUpstream(true, true)

        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("https://127.0.0.1:$upstream.localPort/"), String)

        then:
        response.body() == BODY

        cleanup:
        upstream.close()
    }

    void "an eof-delimited plain http body still ends with the connection"() {
        given:
        ServerSocket upstream = startUpstream(false, false)

        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET("http://127.0.0.1:$upstream.localPort/"), String)

        then:
        response.body() == BODY

        cleanup:
        upstream.close()
    }

    void "a relayed eof-delimited https body cut without close_notify does not end as a complete chunked response"() {
        given:
        ServerSocket upstream = startUpstream(true, false)
        EmbeddedServer gateway = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                                                : 'TlsCloseNotifyTruncationSpec',
            'upstream.port'                                            : upstream.localPort,
            'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
        ])

        when:
        Socket downstream = new Socket(gateway.host, gateway.port)
        downstream.soTimeout = 20_000
        downstream.outputStream.write("GET / HTTP/1.1\r\nHost: gateway\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
        String received = new String(downstream.inputStream.readAllBytes(), StandardCharsets.ISO_8859_1)

        then: 'the relay starts a chunked 200 response with part of the body, but does not end it with the terminating zero chunk'
        received.startsWith('HTTP/1.1 200')
        received.toLowerCase(Locale.ROOT).contains('transfer-encoding: chunked')
        received.contains('a' * 100)
        !received.endsWith("\r\n0\r\n\r\n")

        cleanup:
        downstream?.close()
        gateway.close()
        upstream.close()
    }

    void "allow-missing-close-notify of a service accepts an eof-delimited https body cut without close_notify (split: #split)"() {
        given:
        ServerSocket upstream = startUpstream(true, false, split)
        ApplicationContext lenientCtx = ApplicationContext.run([
            'micronaut.http.services.legacy.ssl.insecure-trust-all-certificates': true,
            'micronaut.http.services.legacy.url'                             : "https://127.0.0.1:$upstream.localPort",
            'micronaut.http.services.legacy.ssl.allow-missing-close-notify'  : true,
        ])
        HttpClient lenient = lenientCtx.getBean(HttpClientRegistry).getClient(HttpVersionSelection.forLegacyVersion(HttpVersion.HTTP_1_1), 'legacy', null)

        when:
        HttpResponse<String> response = lenient.toBlocking().exchange(HttpRequest.GET('/'), String)

        then:
        response.body() == BODY

        cleanup:
        lenientCtx.close()
        upstream.close()

        where:
        split << [false, true]
    }

    void "a tls proxy that closes without close_notify #result an eof-delimited body whose server sent close_notify: #serverCloseNotify"() {
        given:
        ServerSocket proxy = startTlsProxy(serverCloseNotify)
        ApplicationContext proxiedCtx = ApplicationContext.run([
            'micronaut.http.client.ssl.insecure-trust-all-certificates'      : true,
            'micronaut.http.client.proxy-type'                               : 'http',
            'micronaut.http.client.proxy-address'                            : "127.0.0.1:$proxy.localPort",
            'micronaut.http.client.proxy-ssl.insecure-trust-all-certificates': true,
        ])
        HttpClient proxied = proxiedCtx.createBean(HttpClient)

        when:
        String body = null
        Exception failure = null
        try {
            body = proxied.toBlocking().retrieve(HttpRequest.GET('https://target.invalid/'))
        } catch (Exception e) {
            failure = e
        }

        then:
        serverCloseNotify ? body == BODY : causedByResponseClosed(failure)

        cleanup:
        proxiedCtx.close()
        proxy.close()

        where:
        serverCloseNotify | result
        true              | 'does not fail'
        false             | 'fails'
    }

    void "a complete #framing body without close_notify is accepted (split: #split, half closure: #halfClosure)"() {
        given:
        ServerSocket upstream = startUpstream(true, false, split, framing)
        ApplicationContext framedCtx = clientContext(halfClosure, false)
        HttpClient framed = framedCtx.createBean(HttpClient)

        when:
        HttpResponse<String> response = framed.toBlocking().exchange(HttpRequest.GET("https://127.0.0.1:$upstream.localPort/"), String)

        then:
        response.body() == BODY

        cleanup:
        framedCtx.close()
        upstream.close()

        where:
        [framing, split, halfClosure] << [['length', 'chunked'], [false, true], [false, true]].combinations()
    }

    void "with half closure, an eof-delimited https body is accepted only with close_notify or the opt-out (close_notify: #closeNotify, opt-out: #allowMissing, split: #split)"() {
        given:
        ServerSocket upstream = startUpstream(true, closeNotify, split)
        ApplicationContext halfClosureCtx = clientContext(true, allowMissing)
        HttpClient halfClosure = halfClosureCtx.createBean(HttpClient)

        when:
        String body = null
        Exception failure = null
        try {
            body = halfClosure.toBlocking().retrieve(HttpRequest.GET("https://127.0.0.1:$upstream.localPort/"))
        } catch (Exception e) {
            failure = e
        }

        then:
        closeNotify || allowMissing ? body == BODY : causedByResponseClosed(failure)

        cleanup:
        halfClosureCtx.close()
        upstream.close()

        where:
        closeNotify | allowMissing | split
        false       | false        | false
        false       | false        | true
        true        | false        | false
        true        | false        | true
        false       | true         | false
        false       | true         | true
    }

    private static ApplicationContext clientContext(boolean halfClosure, boolean allowMissingCloseNotify) {
        Map<String, Object> properties = [
            'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
            'micronaut.http.client.ssl.allow-missing-close-notify'     : allowMissingCloseNotify,
        ]
        if (halfClosure) {
            properties['micronaut.http.client.channel-options'] = [ALLOW_HALF_CLOSURE: true]
        }
        return ApplicationContext.run(properties)
    }

    private static boolean causedByResponseClosed(Throwable e) {
        for (Throwable t = e; t != null; t = t.cause) {
            if (t instanceof ResponseClosedException) {
                return true
            }
        }
        return false
    }

    private ServerSocket startUpstream(boolean tls, boolean closeNotify, boolean split = false, String framing = null) {
        ServerSocket upstream = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        Thread.start {
            Socket plain
            try {
                plain = upstream.accept()
            } catch (IOException ignored) {
                return
            }
            try {
                plain.soTimeout = 20_000
                Socket socket = tls ? serverSslContext.socketFactory.createSocket(plain, null, false) : plain
                readHead(socket.inputStream)
                // by default neither Content-Length nor chunked: the body ends with the connection
                String framingHeader = framing == 'chunked' ? 'Transfer-Encoding: chunked\r\n' : framing == 'length' ? "Content-Length: ${BODY.length()}\r\n" : ''
                socket.outputStream.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n${framingHeader}Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
                if (framing == 'chunked') {
                    socket.outputStream.write("${Integer.toHexString(BODY.length())}\r\n".getBytes(StandardCharsets.ISO_8859_1))
                }
                if (split) {
                    // the body arrives over several reads, after the client devolved to streaming
                    for (int i = 0; i < 4; i++) {
                        socket.outputStream.write(BODY.substring(i * 1000, (i + 1) * 1000).getBytes(StandardCharsets.ISO_8859_1))
                        socket.outputStream.flush()
                        Thread.sleep(100)
                    }
                } else {
                    socket.outputStream.write(BODY.getBytes(StandardCharsets.ISO_8859_1))
                    socket.outputStream.flush()
                }
                if (framing == 'chunked') {
                    socket.outputStream.write("\r\n0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
                    socket.outputStream.flush()
                }
                if (closeNotify) {
                    // sends close_notify, then closes the TCP connection
                    socket.close()
                } else {
                    // TCP FIN without close_notify
                    shutdownWithoutCloseNotify(plain)
                }
            } catch (IOException ignored) {
            } finally {
                plain.close()
            }
        }
        return upstream
    }

    /**
     * A proxy that is also the target server: it answers CONNECT, and then runs the TLS session of
     * the target in the one of the proxy. The proxy session never ends with close_notify.
     */
    private ServerSocket startTlsProxy(boolean serverCloseNotify) {
        ServerSocket proxy = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        Thread.start {
            Socket plain
            try {
                plain = proxy.accept()
            } catch (IOException ignored) {
                return
            }
            try {
                plain.soTimeout = 20_000
                Socket outer = serverSslContext.socketFactory.createSocket(plain, null, false)
                readHead(outer.inputStream)
                outer.outputStream.write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))
                outer.outputStream.flush()
                Socket inner = serverSslContext.socketFactory.createSocket(outer, null, false)
                readHead(inner.inputStream)
                inner.outputStream.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n" + BODY).getBytes(StandardCharsets.ISO_8859_1))
                inner.outputStream.flush()
                if (serverCloseNotify) {
                    inner.close()
                }
                shutdownWithoutCloseNotify(plain)
            } catch (IOException ignored) {
            } finally {
                plain.close()
            }
        }
        return proxy
    }

    private static void shutdownWithoutCloseNotify(Socket plain) {
        plain.shutdownOutput()
        try {
            while (plain.inputStream.read() >= 0) {
            }
        } catch (IOException ignored) {
        }
    }

    private static String readHead(InputStream stream) {
        StringBuilder head = new StringBuilder()
        while (!head.toString().endsWith("\r\n\r\n")) {
            int b = stream.read()
            if (b < 0) {
                throw new EOFException("Connection closed after: " + head)
            }
            head.append((char) b)
        }
        return head.toString()
    }

    private static SSLContext createServerSslContext() {
        SelfSignedCertificate cert = new SelfSignedCertificate()
        return ((JdkSslContext) SslContextBuilder.forServer(cert.certificate(), cert.privateKey())
            .sslProvider(SslProvider.JDK)
            .build()).context()
    }

    @Requires(property = 'spec.name', value = 'TlsCloseNotifyTruncationSpec')
    @Filter('/**')
    static class GatewayFilter implements HttpServerFilter {
        private final ProxyHttpClient client
        private final int port

        GatewayFilter(ProxyHttpClient client, @Value('${upstream.port}') int port) {
            this.client = client
            this.port = port
        }

        @Override
        Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            return client.proxy(request.mutate().uri(uri -> uri.scheme('https').host('127.0.0.1').port(port)))
        }
    }
}
