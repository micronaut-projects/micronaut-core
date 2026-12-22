package io.micronaut.http.client.proxy

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.HttpProxyMode
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.http.client.RawHttpClient
import io.micronaut.http.client.RawRequestOptions
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.exceptions.WebSocketSessionException
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * In the forward proxy mode, the client sends the requests to an {@code http} target to the
 * HTTP proxy with the absolute URI as the request target, instead of tunnelling them with
 * {@code CONNECT}.
 */
class ForwardProxySpec extends Specification {

    void 'client forwards a request to #uri as #expectedTarget'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        HttpClient client = HttpClient.create((URL) null, forwardConfiguration(proxy))

        when:
        HttpResponse<String> response = client.toBlocking().exchange(HttpRequest.GET(uri), String)

        then:
        response.body() == 'hello'
        proxy.requests.size() == 1
        proxy.requests[0].requestLine == "GET $expectedTarget HTTP/1.1".toString()
        proxy.requests[0].headers['host'] == expectedHost
        !proxy.requests[0].headers.containsKey('proxy-authorization')

        cleanup:
        client?.close()
        proxy?.close()

        where:
        uri                                      | expectedTarget                        | expectedHost
        'http://example.com/path'                | 'http://example.com/path'             | 'example.com'
        'http://example.com'                     | 'http://example.com/'                 | 'example.com'
        'http://example.com/a%20b?q=1&r=%2F'     | 'http://example.com/a%20b?q=1&r=%2F'  | 'example.com'
        'http://example.com:8080/path'           | 'http://example.com:8080/path'        | 'example.com:8080'
        'http://user:secret@example.com/path'    | 'http://example.com/path'             | 'example.com'
        'http://[::1]:8080/path'                 | 'http://[::1]:8080/path'              | '[::1]:8080'
    }

    void 'client forwards requests from the configuration, with the proxy credentials'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        ApplicationContext ctx = ApplicationContext.run([
                'micronaut.http.client.proxy-type'    : 'http',
                'micronaut.http.client.proxy-address' : "127.0.0.1:${proxy.port}",
                'micronaut.http.client.proxy-mode'    : 'forward',
                'micronaut.http.client.proxy-username': 'user',
                'micronaut.http.client.proxy-password': 'p@ss:word',
                // the second request waits for the connection of the first, instead of racing its release
                'micronaut.http.client.pool.max-concurrent-http1-connections': 1,
        ])
        HttpClient client = ctx.createBean(HttpClient, new URL('http://example.com'))
        MutableHttpRequest<String> request = HttpRequest.POST('/submit', 'payload')
                .contentType('text/plain')

        when: 'the same request is sent twice'
        String first = client.toBlocking().retrieve(request)
        String second = client.toBlocking().retrieve(request)

        then:
        first == 'hello'
        second == 'hello'
        proxy.requests.size() == 2
        proxy.requests.every {
            it.requestLine == 'POST http://example.com/submit HTTP/1.1' &&
                    it.headers['proxy-authorization'] == 'Basic ' + Base64.encoder.encodeToString('user:p@ss:word'.getBytes(StandardCharsets.UTF_8)) &&
                    it.body == 'payload'
        }

        and: 'the connection to the proxy is reused'
        proxy.connections == 1

        and: 'the proxy credentials are not added to the caller request'
        !request.headers.contains('Proxy-Authorization')

        cleanup:
        client?.close()
        ctx?.close()
        proxy?.close()
    }

    void 'the tunnel mode is the default'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.proxyMode = HttpProxyMode.TUNNEL
        HttpClient client = HttpClient.create((URL) null, configuration)

        expect:
        new DefaultHttpClientConfiguration().proxyMode == HttpProxyMode.TUNNEL

        when:
        client.toBlocking().retrieve(HttpRequest.GET('http://example.com/path'))

        then:
        thrown(HttpClientException)
        proxy.requests[0].requestLine == 'CONNECT example.com:80 HTTP/1.1'

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'a request to an https target fails in the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        HttpClient client = HttpClient.create((URL) null, forwardConfiguration(proxy))

        when:
        client.toBlocking().retrieve(HttpRequest.GET('https://example.com/path'))

        then:
        HttpClientException e = thrown()
        e.message.contains('Cannot send an https request through an HTTP proxy in the forward proxy mode')
        proxy.connections == 0

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'a request with the plaintext mode #mode fails in the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.plaintextMode = mode
        HttpClient client = HttpClient.create((URL) null, configuration)

        when:
        client.toBlocking().retrieve(HttpRequest.GET('http://example.com/path'))

        then:
        HttpClientException e = thrown()
        e.message.contains("Cannot send an http request over HTTP/2 without TLS ($mode) through an HTTP proxy in the forward proxy mode")
        proxy.connections == 0

        cleanup:
        client?.close()
        proxy?.close()

        where:
        mode << [HttpVersionSelection.PlaintextMode.H2C, HttpVersionSelection.PlaintextMode.H2C_PRIOR_KNOWLEDGE]
    }

    void 'a #scheme websocket fails in the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        ApplicationContext ctx = ApplicationContext.run([
                'spec.name'                           : 'ForwardProxySpec',
                'micronaut.http.client.proxy-type'    : 'http',
                'micronaut.http.client.proxy-address' : "127.0.0.1:${proxy.port}",
                'micronaut.http.client.proxy-mode'    : 'forward',
        ])
        WebSocketClient client = ctx.createBean(WebSocketClient, new URI("$scheme://example.com"))

        when:
        Mono.from(client.connect(NoopWebSocket, '/ws')).block()

        then: 'a local failure, not a connect failure of the target'
        WebSocketSessionException e = thrown()
        e.message.contains("Cannot open a $scheme websocket through an HTTP proxy in the forward proxy mode")
        proxy.connections == 0

        cleanup:
        client?.close()
        ctx?.close()
        proxy?.close()

        where:
        scheme << ['ws', 'wss']
    }

    void 'a target the proxy selector connects to directly is not affected by the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.proxySelector = new ProxySelector() {
            @Override
            List<Proxy> select(URI uri) {
                // only the http targets go through the proxy
                uri.scheme == 'http' ? [new Proxy(Proxy.Type.HTTP, new InetSocketAddress('127.0.0.1', proxy.port))] : [Proxy.NO_PROXY]
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        }
        HttpClient client = HttpClient.create((URL) null, configuration)

        when: 'an https request goes directly to a target that does not exist'
        client.toBlocking().retrieve(HttpRequest.GET('https://localhost:1/path'))

        then: 'it fails to connect, not because of the forward mode'
        HttpClientException e = thrown()
        !e.message.contains('forward proxy mode')

        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET('http://example.com/path'))

        then:
        body == 'hello'
        proxy.requests*.requestLine == ['GET http://example.com/path HTTP/1.1']

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'the proxy credentials are not added to a TRACE request'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.proxyUsername = 'user'
        configuration.proxyPassword = 'secret'
        HttpClient client = HttpClient.create((URL) null, configuration)

        when:
        client.toBlocking().retrieve(HttpRequest.create(HttpMethod.TRACE, 'http://example.com/path'))
        client.toBlocking().retrieve(HttpRequest.GET('http://example.com/path'))

        then:
        proxy.requests*.requestLine == ['TRACE http://example.com/path HTTP/1.1', 'GET http://example.com/path HTTP/1.1']
        !proxy.requests[0].headers.containsKey('proxy-authorization')
        proxy.requests[1].headers['proxy-authorization'] == 'Basic ' + Base64.encoder.encodeToString('user:secret'.getBytes(StandardCharsets.UTF_8))

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'a request that asks to switch protocols fails in the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        RawHttpClient client = RawHttpClient.create((URI) null, forwardConfiguration(proxy))
        MutableHttpRequest<?> request = HttpRequest.GET('http://example.com/ws')
                .header('Connection', 'Upgrade')
                .header('Upgrade', 'websocket')

        when:
        Mono.from(client.exchange(request, null, null, RawRequestOptions.proxy())).block()

        then:
        HttpClientException e = thrown()
        e.message.contains('Cannot send a request that asks to switch protocols through an HTTP proxy in the forward proxy mode')
        proxy.connections == 0

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'an https request of an HTTP/3 client is not affected by the forward mode'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.alpnModes = ['h3']
        configuration.proxySelector = new ProxySelector() {
            @Override
            List<Proxy> select(URI uri) {
                // an https request of an HTTP/3 client does not use a proxy, so it must not ask
                throw new IllegalStateException('The proxy selector was asked for ' + uri)
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        }
        HttpClient client = HttpClient.create((URL) null, configuration)

        when: 'the request goes over QUIC to a target that does not exist'
        client.toBlocking().retrieve(HttpRequest.GET('https://127.0.0.1:1/path'))

        then: 'it fails to connect, not because of the forward mode or the proxy selector'
        HttpClientException e = thrown()
        !e.message.contains('forward proxy mode')
        !e.message.contains('proxy selector')
        proxy.connections == 0

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'a request that asks to switch protocols fails on a pooled forward connection'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        // the upgrade reuses the connection of the first request
        configuration.connectionPoolConfiguration.maxConcurrentHttp1Connections = 1
        AtomicBoolean direct = new AtomicBoolean()
        configuration.proxySelector = new ProxySelector() {
            @Override
            List<Proxy> select(URI uri) {
                // the first request goes through the proxy. The upgrade is checked against a direct
                // route, so only the pooled connection can reject it
                direct.get() ? [Proxy.NO_PROXY] : [new Proxy(Proxy.Type.HTTP, new InetSocketAddress('127.0.0.1', proxy.port))]
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        }
        RawHttpClient client = RawHttpClient.create((URI) null, configuration)

        when:
        ByteBodyHttpResponse<?> first = Mono.from(client.exchange(HttpRequest.GET('http://example.com/path'), null, null, RawRequestOptions.proxy())).cast(ByteBodyHttpResponse).block()
        first.byteBody().buffer().get().close()
        first.close()
        direct.set(true)
        MutableHttpRequest<?> upgrade = HttpRequest.GET('http://example.com/ws')
                .header('Connection', 'Upgrade')
                .header('Upgrade', 'websocket')
        Mono.from(client.exchange(upgrade, null, null, RawRequestOptions.proxy())).block()

        then:
        HttpClientException e = thrown()
        e.message.contains('Cannot send a request that asks to switch protocols through an HTTP proxy in the forward proxy mode')
        proxy.requests*.requestLine == ['GET http://example.com/path HTTP/1.1']

        cleanup:
        client?.close()
        proxy?.close()
    }

    void 'the proxy is resolved once per connection, so the credentials never go to the target'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        ForwardingProxy target = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.proxyUsername = 'user'
        configuration.proxyPassword = 'secret'
        AtomicInteger calls = new AtomicInteger()
        configuration.proxySelector = new ProxySelector() {
            @Override
            List<Proxy> select(URI uri) {
                // the proxy when the request is checked, then directly when the connection is opened,
                // then the proxy again
                calls.incrementAndGet() == 2 ? [Proxy.NO_PROXY] : [new Proxy(Proxy.Type.HTTP, new InetSocketAddress('127.0.0.1', proxy.port))]
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        }
        HttpClient client = HttpClient.create((URL) null, configuration)

        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET("http://127.0.0.1:${target.port}/path"))

        then: 'the direct connection carries an ordinary request'
        body == 'hello'
        target.requests*.requestLine == ['GET /path HTTP/1.1']
        !target.requests[0].headers.containsKey('proxy-authorization')
        proxy.connections == 0

        cleanup:
        client?.close()
        proxy?.close()
        target?.close()
    }

    void 'the forward mode resolves the proxy address with the dns resolution mode NOOP'() {
        given:
        ForwardingProxy proxy = new ForwardingProxy()
        DefaultHttpClientConfiguration configuration = forwardConfiguration(proxy)
        configuration.dnsResolutionMode = HttpClientConfiguration.DnsResolutionMode.NOOP
        HttpClient client = HttpClient.create((URL) null, configuration)

        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET('http://example.com/path'))

        then:
        body == 'hello'
        proxy.requests*.requestLine == ['GET http://example.com/path HTTP/1.1']

        cleanup:
        client?.close()
        proxy?.close()
    }

    private static DefaultHttpClientConfiguration forwardConfiguration(ForwardingProxy proxy) {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration()
        configuration.proxyType = Proxy.Type.HTTP
        configuration.proxyAddress = InetSocketAddress.createUnresolved('127.0.0.1', proxy.port)
        configuration.proxyMode = HttpProxyMode.FORWARD
        return configuration
    }

    @Requires(property = 'spec.name', value = 'ForwardProxySpec')
    @ClientWebSocket
    static abstract class NoopWebSocket implements AutoCloseable {
        @OnMessage
        void onMessage(String message) {
        }
    }

    /**
     * A proxy that records the requests it receives and answers them itself with {@code hello},
     * without connecting to the target. A {@code CONNECT} request is refused.
     */
    static class ForwardingProxy implements AutoCloseable {
        final ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getByName('127.0.0.1'))
        final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>()
        volatile int connections

        ForwardingProxy() {
            Thread.startDaemon('forwarding-proxy') {
                while (!serverSocket.closed) {
                    Socket socket
                    try {
                        socket = serverSocket.accept()
                    } catch (IOException ignored) {
                        return
                    }
                    connections++
                    Thread.startDaemon('forwarding-proxy-connection') { serve(socket) }
                }
            }
        }

        int getPort() {
            serverSocket.localPort
        }

        private void serve(Socket socket) {
            try (socket) {
                InputStream input = new BufferedInputStream(socket.inputStream)
                OutputStream output = socket.outputStream
                while (true) {
                    String requestLine = readLine(input)
                    if (requestLine == null) {
                        return
                    }
                    Map<String, String> headers = [:]
                    String line
                    while ((line = readLine(input))) {
                        int colon = line.indexOf(':')
                        headers[line.substring(0, colon).trim().toLowerCase(Locale.ROOT)] = line.substring(colon + 1).trim()
                    }
                    int length = headers['content-length'] ? Integer.parseInt(headers['content-length']) : 0
                    String body = new String(input.readNBytes(length), StandardCharsets.UTF_8)
                    requests << [requestLine: requestLine, headers: headers, body: body]
                    if (requestLine.startsWith('CONNECT ')) {
                        output.write('HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n'.getBytes(StandardCharsets.ISO_8859_1))
                        output.flush()
                        return
                    }
                    output.write('HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nhello'.getBytes(StandardCharsets.ISO_8859_1))
                    output.flush()
                }
            } catch (IOException ignored) {
            }
        }

        private static String readLine(InputStream input) {
            ByteArrayOutputStream line = new ByteArrayOutputStream()
            int b
            while ((b = input.read()) != -1) {
                if (b == '\n') {
                    String s = line.toString(StandardCharsets.ISO_8859_1)
                    return s.endsWith('\r') ? s.substring(0, s.length() - 1) : s
                }
                line.write(b)
            }
            return null
        }

        @Override
        void close() {
            serverSocket.close()
        }
    }
}
