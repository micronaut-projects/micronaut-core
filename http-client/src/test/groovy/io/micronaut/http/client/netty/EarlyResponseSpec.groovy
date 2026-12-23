package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.core.io.buffer.ByteBuffer
import io.micronaut.discovery.ServiceInstance
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.LoadBalancer
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.exceptions.ResponseClosedException
import io.netty.channel.Channel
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
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A server that answers without reading the whole request, and closes the connection, makes the
 * client's write of the request body fail. The response arrived before that, so the client must
 * deliver it instead of the failed write (RFC 9112 section 9.5 and 9.6).
 */
class EarlyResponseSpec extends Specification {
    // more than the socket buffers take, so that the write is still in progress when the server closes
    private static final int BODY_SIZE = 32 * 1024 * 1024
    private static final String TOO_LARGE = "HTTP/1.1 413 Content Too Large\r\nContent-Length: 5\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nlarge"

    @Shared
    SSLContext serverSslContext = createServerSslContext()

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run([
        'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
        'micronaut.http.client.read-timeout'                       : '20s',
        'micronaut.http.client.expect-continue-timeout'            : '20s',
    ])
    ConnectionRecorder connections = new ConnectionRecorder()
    StreamingHttpClient client
    CountDownLatch uploadCancelled = new CountDownLatch(1)

    @AutoCleanup
    ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    AtomicInteger accepted = new AtomicInteger()

    def setup() {
        ctx.getBean(NettyClientCustomizer.Registry).register(connections)
        client = ctx.createBean(StreamingHttpClient)
    }

    void "a response sent before the connection was closed is delivered (tls: #tls, body: #body)"() {
        given:
        start(tls) { Socket socket ->
            closeWhileTheClientWrites(socket, TOO_LARGE)
        }

        when:
        client.toBlocking().exchange(request(tls, body), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.REQUEST_ENTITY_TOO_LARGE
        e.response.getBody(String).get() == 'large'

        and: "the producer of a streamed body is told to stop"
        body == 'buffered' || uploadCancelled.await(10, TimeUnit.SECONDS)

        and: "the connection is closed"
        connections.awaitClosed(0)

        where:
        [tls, body] << [[false, true], ['buffered', 'streamed']].combinations()
    }

    void "the connection is not used for the next request (tls: #tls)"() {
        given:
        start(tls) { Socket socket ->
            if (accepted.get() == 1) {
                // without 'Connection: close', so that only the failed write tells
                closeWhileTheClientWrites(socket, "HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Type: text/plain\r\n\r\nearly")
            } else {
                write(socket, "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nContent-Type: text/plain\r\n\r\nnext")
            }
        }

        expect:
        client.toBlocking().retrieve(request(tls, 'buffered'), String) == 'early'
        client.toBlocking().retrieve(HttpRequest.GET(uri(tls)), String) == 'next'
        accepted.get() == 2
        connections.awaitClosed(0)

        where:
        tls << [false, true]
    }

    void "a response body is delivered to a slow consumer (tls: #tls)"() {
        given:
        String content = 'r' * 60_000
        start(tls) { Socket socket ->
            closeWhileTheClientWrites(socket, "HTTP/1.1 200 OK\r\nContent-Length: ${content.length()}\r\nContent-Type: text/plain\r\n\r\n$content")
        }

        when:
        String received = Flux.from(client.dataStream(request(tls, 'buffered')))
            .limitRate(1)
            .map { ByteBuffer<?> it -> it.toString(StandardCharsets.UTF_8) }
            .delayElements(Duration.ofMillis(50))
            .collectList()
            .block(Duration.ofSeconds(20))
            .join('')

        then:
        received == content

        where:
        tls << [false, true]
    }

    void "a response to the body sent after 100 Continue is delivered (tls: #tls, body: #body)"() {
        given:
        start(tls) { Socket socket ->
            write(socket, "HTTP/1.1 100 Continue\r\n\r\n")
            closeWhileTheClientWrites(socket, TOO_LARGE)
        }

        when:
        client.toBlocking().exchange(request(tls, body).header('Expect', '100-continue'), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.REQUEST_ENTITY_TOO_LARGE

        where:
        [tls, body] << [[false, true], ['buffered', 'streamed']].combinations()
    }

    void "the failure of the write after 100 Continue is kept when there is no response (tls: #tls, body: #body)"() {
        given:
        start(tls) { Socket socket ->
            write(socket, "HTTP/1.1 100 Continue\r\n\r\n")
            closeWhileTheClientWrites(socket, '')
        }

        when:
        client.toBlocking().exchange(request(tls, body).header('Expect', '100-continue'), String)

        then:
        HttpClientException e = thrown()
        !(e instanceof HttpClientResponseException)
        !(e instanceof ResponseClosedException)
        e.cause instanceof IOException
        connections.awaitClosed(0)

        where:
        [tls, body] << [[false, true], ['buffered', 'streamed']].combinations()
    }

    void "the load balancer is told the outcome #outcome (tls: #tls, body: #body)"() {
        given:
        def outcomes = new LinkedBlockingQueue<LoadBalancer.Outcome>()
        def instance = ServiceInstance.of('early', uri(tls))
        client.close()
        client = ctx.createBean(StreamingHttpClient, new LoadBalancer() {
            @Override
            Publisher<ServiceInstance> select(Object discriminator) {
                return Flux.just(instance)
            }

            @Override
            void report(ServiceInstance selected, LoadBalancer.Outcome reported) {
                outcomes.add(reported)
            }
        })
        start(tls) { Socket socket ->
            closeWhileTheClientWrites(socket, response)
        }

        when:
        client.toBlocking().exchange(request(tls, body).uri(URI.create('/')), String)

        then:
        thrown(HttpClientException)
        outcomes.poll(10, TimeUnit.SECONDS) == outcome
        outcomes.isEmpty()

        where:
        [tls, body, [response, outcome]] << [[false, true], ['buffered', 'streamed'],
            [['', LoadBalancer.Outcome.RESET], [TOO_LARGE, LoadBalancer.Outcome.SUCCESS]]].combinations()
    }

    void "the failure of the write is kept when there is no response (tls: #tls, body: #body, sent: #sent)"() {
        given:
        start(tls) { Socket socket ->
            closeWhileTheClientWrites(socket, sent)
        }

        when:
        client.toBlocking().exchange(request(tls, body), String)

        then:
        HttpClientException e = thrown()
        !(e instanceof HttpClientResponseException)
        !(e instanceof ResponseClosedException)
        e.cause instanceof IOException
        connections.awaitClosed(0)

        where:
        [tls, body, sent] << [[false, true], ['buffered', 'streamed'], ['', 'HTTP/1.1 413 Cont']].combinations()
    }

    void "a response body that was cut off fails"() {
        given:
        start(false) { Socket socket ->
            closeWhileTheClientWrites(socket, "HTTP/1.1 413 Content Too Large\r\nContent-Length: 500\r\nContent-Type: text/plain\r\n\r\npart")
        }

        when:
        client.toBlocking().exchange(request(false, 'buffered'), String)

        then:
        HttpClientException e = thrown()
        !(e instanceof HttpClientResponseException)
        connections.awaitClosed(0)
    }

    private URI uri(boolean tls) {
        return URI.create("${tls ? 'https' : 'http'}://127.0.0.1:$serverSocket.localPort/")
    }

    private MutableHttpRequest<?> request(boolean tls, String body) {
        Object content
        if (body == 'buffered') {
            content = new byte[BODY_SIZE]
        } else {
            byte[] chunk = new byte[64 * 1024]
            content = Flux.range(0, BODY_SIZE.intdiv(chunk.length)).map { chunk }.doOnCancel { uploadCancelled.countDown() }
        }
        return HttpRequest.POST(uri(tls), content).contentType('application/octet-stream')
    }

    /**
     * Read some of the body, and then respond and close the connection. The event loop of the
     * client is held up meanwhile, so that it finds the failure of its write and the response at
     * the same time. It writes first then.
     */
    private void closeWhileTheClientWrites(Socket socket, String response) {
        socket.inputStream.readNBytes(8192)
        CountDownLatch blocked = new CountDownLatch(1)
        CountDownLatch closed = new CountDownLatch(1)
        connections.last().eventLoop().execute {
            blocked.countDown()
            closed.await(10, TimeUnit.SECONDS)
        }
        assert blocked.await(10, TimeUnit.SECONDS)
        try {
            write(socket, response)
            socket.close()
            // let the reset arrive
            Thread.sleep(50)
        } finally {
            closed.countDown()
        }
    }

    private static void write(Socket socket, String response) {
        socket.outputStream.write(response.getBytes(StandardCharsets.ISO_8859_1))
        socket.outputStream.flush()
    }

    private void start(boolean tls, Closure<?> onRequest) {
        Thread.startDaemon("early-response-server") {
            while (!serverSocket.closed) {
                try {
                    Socket plain = serverSocket.accept()
                    accepted.incrementAndGet()
                    plain.soTimeout = 20_000
                    Socket socket = tls ? serverSslContext.socketFactory.createSocket(plain, null, true) : plain
                    readHead(socket.inputStream)
                    onRequest.call(socket)
                } catch (IOException ignored) {
                    // closed by the test or the client
                }
            }
        }
    }

    private static void readHead(InputStream stream) {
        StringBuilder head = new StringBuilder()
        while (!head.toString().endsWith("\r\n\r\n")) {
            int b = stream.read()
            if (b < 0) {
                throw new EOFException("Connection closed after: " + head)
            }
            head.append((char) b)
        }
    }

    private static SSLContext createServerSslContext() {
        SelfSignedCertificate cert = new SelfSignedCertificate()
        return ((JdkSslContext) SslContextBuilder.forServer(cert.certificate(), cert.privateKey())
            .sslProvider(SslProvider.JDK)
            .build()).context()
    }

    private static final class ConnectionRecorder implements NettyClientCustomizer {
        private final List<Channel> channels = Collections.synchronizedList(new ArrayList<Channel>())

        @Override
        NettyClientCustomizer specializeForChannel(Channel channel, ChannelRole role) {
            if (role == ChannelRole.CONNECTION) {
                channels.add(channel)
            }
            return this
        }

        Channel last() {
            return channels.last()
        }

        boolean awaitClosed(int index) {
            return channels[index].closeFuture().await(10, TimeUnit.SECONDS)
        }
    }
}
