package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.core.io.buffer.ByteBuffer
import io.micronaut.core.io.buffer.ReadBuffer
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.HttpVersion
import io.micronaut.http.MediaType
import io.micronaut.http.body.ByteBodyFactory
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.body.stream.BodySizeLimits
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.RawHttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.netty.NettyTlsUtils
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer
import io.micronaut.http.ssl.AbstractClientSslConfiguration
import io.micronaut.http.ssl.SslConfiguration
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.exceptions.WebSocketClientException
import io.netty.buffer.ByteBufAllocator
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelId
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelPromise
import io.netty.channel.EventLoop
import io.netty.channel.ServerChannel
import io.netty.channel.WriteBufferWaterMark
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpContentCompressor
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpServerUpgradeHandler
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.DefaultHttp2GoAwayFrame
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.DefaultHttp2PingFrame
import io.netty.handler.codec.http2.DefaultHttp2SettingsFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2FrameStream
import io.netty.handler.codec.http2.Http2FrameStreamEvent
import io.netty.handler.codec.http2.Http2Headers
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2PingFrame
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.handler.codec.http2.Http2ServerUpgradeCodec
import io.netty.handler.codec.http2.Http2Settings
import io.netty.handler.codec.http2.Http2SettingsAckFrame
import io.netty.handler.codec.http2.Http2SettingsFrame
import io.netty.handler.codec.http2.Http2Stream
import io.netty.handler.logging.LogLevel
import io.netty.handler.logging.LoggingHandler
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslHandshakeTimeoutException
import io.netty.handler.ssl.util.SelfSignedCertificate
import io.netty.util.AsciiString
import io.netty.util.ReferenceCountUtil
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.function.Executable
import org.spockframework.runtime.model.parallel.ExecutionMode
import org.reactivestreams.Subscription
import reactor.core.Disposable
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.Execution
import spock.lang.Ignore
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

@Execution(ExecutionMode.CONCURRENT)
class ConnectionManagerSpec extends Specification {
    private static void patch(DefaultHttpClient httpClient, EmbeddedTestConnectionBase... connections) {
        List<EmbeddedChannel> channels = new ArrayList<>()
        List<ChannelFuture> openFutures = new ArrayList<>()
        for (EmbeddedTestConnectionBase connection : connections) {
            connection.clientChannel = new EmbeddedChannel(new DummyChannelId('client'), connection.clientInitializer) {
                def loop

                @Override
                EventLoop eventLoop() {
                    if (loop == null) {
                        loop = new DelegateEventLoop(super.eventLoop()) {
                            @Override
                            boolean inEventLoop() {
                                return connection.inEventLoop
                            }
                        }
                    }
                    return loop
                }
            }
            channels.add(connection.clientChannel)
            ChannelPromise openFuture = connection.clientChannel.newPromise()
            connection.openFuture.whenComplete((v, t) -> {
                if (t == null) openFuture.setSuccess()
                else openFuture.setFailure(t)
            })
            openFutures.add(openFuture)
        }
        httpClient.connectionManager = new EmbeddedConnectionManager(httpClient.connectionManager, channels, openFutures);
    }

    def 'simple http2 get'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def future = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(future)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 streaming get'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def r1 = conn.testStreamingRequest(client)
        conn.exchangeSettings()
        conn.testStreamingResponse(r1)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 streaming window update is flushed when consumption is signalled after the read'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        long received = 0
        boolean complete = false
        BaseSubscriber<ByteBuffer<?>> subscriber = new BaseSubscriber<ByteBuffer<?>>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                // no demand yet: the consumer is slow
            }

            @Override
            protected void hookOnNext(ByteBuffer<?> value) {
                received += value.readableBytes()
            }

            @Override
            protected void hookOnComplete() {
                complete = true
            }
        }
        Flux.from(client.dataStream(HttpRequest.GET('https://example.com/foo'))).subscribe(subscriber)
        conn.exchangeSettings()
        conn.advance()
        Http2HeadersFrame request = conn.serverChannel.readInbound()

        int frameSize = 16384
        int frames = 16
        def responseHeaders = new DefaultHttp2Headers()
        responseHeaders.add(Http2Headers.PseudoHeaderName.STATUS.value(), "200")
        conn.serverChannel.write(new DefaultHttp2HeadersFrame(responseHeaders, false).stream(request.stream()))
        for (int i = 0; i < frames; i++) {
            conn.serverChannel.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(new byte[frameSize]), i == frames - 1).stream(request.stream()))
        }
        // the server can only send as much as the flow control window of the client allows. All
        // of it arrives in one read, so the client has a read pending when it has consumed it
        conn.serverChannel.config().setWriteBufferWaterMark(new WriteBufferWaterMark(1 << 20, 1 << 21))
        conn.serverChannel.flush()
        conn.advance()

        when:
        // the consumer only now asks for the data, outside the read of the connection
        subscriber.request(Long.MAX_VALUE)
        conn.advance()

        then:
        // the window update reached the server, which sent the rest
        received == (long) frameSize * frames
        complete

        cleanup:
        client.close()
        ctx.close()
    }

    def 'simple http1 get'() {
        def ctx = ApplicationContext.run()
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        conn.testExchangeResponse(conn.testExchangeRequest(client))

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 get with compression'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        conn.serverChannel.pipeline().addLast(new HttpContentCompressor())
        patch(client, conn)

        def future = Mono.from(client.exchange(
                HttpRequest.GET('http://example.com/foo').header('accept-encoding', 'gzip'), String)).toFuture()
        future.exceptionally(t -> t.printStackTrace())
        conn.advance()

        assert conn.serverChannel.readInbound() instanceof io.netty.handler.codec.http.HttpRequest

        def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer("foo".bytes))
        response.headers().add('content-length', 3)
        conn.serverChannel.writeOutbound(response)

        conn.advance()
        assert future.get().status() == HttpStatus.OK
        assert future.get().body() == 'foo'

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 get with compression'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def future = Mono.from(client.exchange('https://example.com/foo', String)).toFuture()
        future.exceptionally(t -> t.printStackTrace())
        conn.exchangeSettings()

        Http2HeadersFrame request = conn.serverChannel.readInbound()
        def responseHeaders = new DefaultHttp2Headers()
        responseHeaders.add(Http2Headers.PseudoHeaderName.STATUS.value(), "200")
        responseHeaders.add('content-encoding', "gzip")
        conn.serverChannel.writeOutbound(new DefaultHttp2HeadersFrame(responseHeaders, false).stream(request.stream()))
        def compressedOut = new ByteArrayOutputStream()
        try (OutputStream os = new GZIPOutputStream(compressedOut)) {
            os.write('foo'.bytes)
        }
        conn.serverChannel.writeOutbound(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(compressedOut.toByteArray()), true).stream(request.stream()))

        conn.advance()
        def response = future.get()
        assert response.status() == HttpStatus.OK
        assert response.body() == 'foo'

        cleanup:
        client.close()
        ctx.close()
    }

    def 'simple http1 tls get'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1Tls()
        patch(client, conn)

        conn.testExchangeResponse(conn.testExchangeRequest(client))

        cleanup:
        client.close()
        ctx.close()
    }

    def 'simple h2c get'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode': 'h2c',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupH2c()
        patch(client, conn)

        def future = conn.testExchangeRequest(client)
        conn.exchangeH2c()
        conn.testExchangeResponse(future)

        cleanup:
        client.close()
        ctx.close()
    }

    @Timeout(30)
    def 'h2c prior knowledge fails against http1 peer'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.plaintext-mode': 'h2c_prior_knowledge',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupH2c()
        patch(client, conn)

        when:
        def future = Mono.from(client.exchange('http://example.com/foo', String)).toFuture()
        conn.advance()

        then:
        def preface = conn.serverChannel.readInbound()
        preface instanceof io.netty.handler.codec.http.HttpRequest
        preface.method().name() == 'PRI'
        preface.uri() == '*'
        conn.serverChannel.readInbound() instanceof LastHttpContent

        when:
        conn.clientChannel.close()
        conn.advance()
        future.get()

        then:
        def e = thrown ExecutionException
        e.cause != null

        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 streaming get'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        conn.testStreamingResponse(conn.testStreamingRequest(client))

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 concurrent stream'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)

        when:
        // start two requests. this will open two connections
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        def f2 = Mono.from(client.exchange('https://example.com/r2')).toFuture()
        f2.exceptionally(t -> t.printStackTrace())

        then:
        // no data yet, haven't finished the handshake
        conn1.serverChannel.readInbound() == null

        when:
        // finish handshake for first connection
        conn1.exchangeSettings()
        then:
        // both requests immediately go to the first connection
        def req1 = conn1.serverChannel.<Http2HeadersFrame> readInbound()
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'
        def req2 = conn1.serverChannel.<Http2HeadersFrame> readInbound()
        req2.stream().id() != req1.stream().id()
        req2.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r2'

        when:
        // start a third request, this should reuse the existing connection
        def f3 = Mono.from(client.exchange('https://example.com/r3')).toFuture()
        f3.exceptionally(t -> t.printStackTrace())
        conn1.advance()
        then:
        def req3 = conn1.serverChannel.<Http2HeadersFrame> readInbound()
        req3.stream().id() != req1.stream().id()
        req3.stream().id() != req2.stream().id()
        req3.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r3'

        // finish up the third request
        when:
        conn1.respondOk(req3.stream())
        conn1.advance()
        then:
        f3.get().status() == HttpStatus.OK

        // finish up the second and first request
        when:
        conn1.respondOk(req2.stream())
        conn1.respondOk(req1.stream())
        conn1.advance()
        then:
        f1.get().status() == HttpStatus.OK
        f2.get().status() == HttpStatus.OK

        // the same connection is reused for all requests
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 server max concurrent streams limits pool dispatch'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        // the server only allows a single concurrent stream
        conn.setupHttp2Tls(new Http2Settings().maxConcurrentStreams(1))
        patch(client, conn)

        when:
        // start three requests before the handshake completes
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        def f2 = Mono.from(client.exchange('https://example.com/r2')).toFuture()
        f2.exceptionally(t -> t.printStackTrace())
        def f3 = Mono.from(client.exchange('https://example.com/r3')).toFuture()
        f3.exceptionally(t -> t.printStackTrace())
        conn.exchangeSettings()
        then:
        // only the first request is dispatched, the others stay pending in the pool
        def req1 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'
        conn.serverChannel.readInbound() == null
        !f1.isDone()
        !f2.isDone()
        !f3.isDone()

        when:
        conn.respondOk(req1.stream())
        conn.advance()
        then:
        f1.get().status() == HttpStatus.OK
        // the completed stream frees up a slot for the second request
        def req2 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req2.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r2'
        req2.stream().id() != req1.stream().id()
        conn.serverChannel.readInbound() == null
        !f2.isDone()
        !f3.isDone()

        when:
        conn.respondOk(req2.stream())
        conn.advance()
        then:
        f2.get().status() == HttpStatus.OK
        def req3 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req3.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r3'
        conn.serverChannel.readInbound() == null
        !f3.isDone()

        when:
        conn.respondOk(req3.stream())
        conn.advance()
        then:
        f3.get().status() == HttpStatus.OK
        conn.serverChannel.readInbound() == null

        // the same connection is reused for all requests
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 server max concurrent streams of zero queues requests until raised'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        // the server initially does not allow any streams
        conn.setupHttp2Tls(new Http2Settings().maxConcurrentStreams(0))
        patch(client, conn)

        when:
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        conn.exchangeSettings()
        then:
        // the request stays pending in the pool
        conn.serverChannel.readInbound() == null
        !f1.isDone()

        when:
        // the server raises the limit, the pending request is dispatched
        conn.sendMaxConcurrentStreams(1)
        then:
        def req1 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'

        when:
        conn.respondOk(req1.stream())
        conn.advance()
        then:
        f1.get().status() == HttpStatus.OK
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 server lowers max concurrent streams while streams are in flight'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls(new Http2Settings().maxConcurrentStreams(3))
        patch(client, conn)

        when:
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        def f2 = Mono.from(client.exchange('https://example.com/r2')).toFuture()
        f2.exceptionally(t -> t.printStackTrace())
        def f3 = Mono.from(client.exchange('https://example.com/r3')).toFuture()
        f3.exceptionally(t -> t.printStackTrace())
        conn.exchangeSettings()
        then:
        // all three requests are dispatched immediately
        def req1 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'
        def req2 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req2.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r2'
        def req3 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req3.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r3'
        conn.serverChannel.readInbound() == null

        when:
        // the server lowers the limit while the three streams are in flight
        conn.sendMaxConcurrentStreams(1)
        def f4 = Mono.from(client.exchange('https://example.com/r4')).toFuture()
        f4.exceptionally(t -> t.printStackTrace())
        conn.advance()
        then:
        // in-flight streams are unaffected, but no new stream is opened
        conn.serverChannel.readInbound() == null
        !f1.isDone()
        !f4.isDone()

        when:
        conn.respondOk(req1.stream())
        conn.advance()
        then:
        // two streams are still in flight, which is above the new limit
        f1.get().status() == HttpStatus.OK
        conn.serverChannel.readInbound() == null
        !f4.isDone()

        when:
        conn.respondOk(req2.stream())
        conn.advance()
        then:
        // one stream in flight, still at the limit
        f2.get().status() == HttpStatus.OK
        conn.serverChannel.readInbound() == null
        !f4.isDone()

        when:
        conn.respondOk(req3.stream())
        conn.advance()
        then:
        // now the fourth request can be dispatched
        f3.get().status() == HttpStatus.OK
        def req4 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req4.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r4'

        when:
        conn.respondOk(req4.stream())
        conn.advance()
        then:
        f4.get().status() == HttpStatus.OK
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 server raises max concurrent streams dispatches pending requests'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls(new Http2Settings().maxConcurrentStreams(1))
        patch(client, conn)

        when:
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        def f2 = Mono.from(client.exchange('https://example.com/r2')).toFuture()
        f2.exceptionally(t -> t.printStackTrace())
        def f3 = Mono.from(client.exchange('https://example.com/r3')).toFuture()
        f3.exceptionally(t -> t.printStackTrace())
        conn.exchangeSettings()
        then:
        // only the first request is dispatched
        def req1 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'
        conn.serverChannel.readInbound() == null

        when:
        // the server raises the limit, the pending requests are dispatched
        conn.sendMaxConcurrentStreams(3)
        then:
        def req2 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req2.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r2'
        def req3 = conn.serverChannel.<Http2HeadersFrame> readInbound()
        req3.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r3'
        conn.serverChannel.readInbound() == null

        when:
        conn.respondOk(req1.stream())
        conn.respondOk(req2.stream())
        conn.respondOk(req3.stream())
        conn.advance()
        then:
        f1.get().status() == HttpStatus.OK
        f2.get().status() == HttpStatus.OK
        f3.get().status() == HttpStatus.OK
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 reuse'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        conn.testExchangeResponse(conn.testExchangeRequest(client))

        Queue<String> responseData1 = conn.testStreamingRequest(client)
        conn.testStreamingResponse(responseData1)
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        Queue<String> responseData = conn.testStreamingRequest(client)
        conn.testStreamingResponse(responseData)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 not reused after refresh'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        client.connectionManager().refresh()
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 connection not reused after a successful CONNECT'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        when:
        def connectFuture = Mono.from(client.exchange(HttpRequest.create(io.micronaut.http.HttpMethod.CONNECT, conn1.scheme + '://example.com/foo'))).toFuture()
        conn1.advance()
        io.netty.handler.codec.http.HttpRequest connectRequest = conn1.serverChannel.readInbound()
        def connectTail = conn1.serverChannel.readInbound()
        // a 200 to CONNECT with no body bytes: the client codec now passes all bytes through raw
        conn1.respondOk()
        conn1.advance()

        then:
        connectRequest.method() == HttpMethod.CONNECT
        connectTail == null || connectTail instanceof LastHttpContent
        connectFuture.get().status() == HttpStatus.OK
        // the connection is closed instead of returned to the pool
        !conn1.clientChannel.isOpen()

        when:
        // the next exchange uses a new connection
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        then:
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 connection not reused after a protocol switch'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        when:
        def upgradeFuture = Mono.from(client.exchange(conn1.scheme + '://example.com/foo')).toFuture()
        conn1.advance()
        io.netty.handler.codec.http.HttpRequest upgradeRequest = conn1.serverChannel.readInbound()
        def upgradeTail = conn1.serverChannel.readInbound()
        // a 101 with an Upgrade header: the client codec now passes all bytes through raw
        def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.SWITCHING_PROTOCOLS)
        response.headers().add('upgrade', 'foo')
        response.headers().add('connection', 'upgrade')
        conn1.serverChannel.writeOutbound(response)
        conn1.advance()

        then:
        upgradeRequest.method() == HttpMethod.GET
        upgradeTail == null || upgradeTail instanceof LastHttpContent
        upgradeFuture.get().status() == HttpStatus.SWITCHING_PROTOCOLS
        // the connection is closed instead of returned to the pool
        !conn1.clientChannel.isOpen()

        when:
        // the next exchange uses a new connection
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        then:
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 tls works after client refresh'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1Tls()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1Tls()
        patch(client, conn1, conn2)

        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        client.refresh()
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'customizer handlers see the response on #protocol'(String protocol) {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
                'spec.recorder': true,
        ])
        def client = ctx.getBean(DefaultHttpClient)
        def recorder = ctx.getBean(ResponseRecorder)

        when:
        if (protocol == 'http2') {
            def conn = new EmbeddedTestConnectionHttp2()
            conn.setupHttp2Tls()
            patch(client, conn)
            def future = conn.testExchangeRequest(client)
            conn.exchangeSettings()
            conn.testExchangeResponse(future)
        } else {
            def conn = new EmbeddedTestConnectionHttp1()
            conn.setupHttp1()
            patch(client, conn)
            conn.testExchangeResponse(conn.testExchangeRequest(client))
        }

        then:
        // a handler appended by the customizer comes before the response handler, so it observes
        // the response head and the last content
        recorder.messages.any { it instanceof io.netty.handler.codec.http.HttpResponse }
        recorder.messages.any { it instanceof LastHttpContent }

        cleanup:
        client.close()
        ctx.close()

        where:
        protocol << ['http1', 'http2']
    }

    def 'http1 plain text customization'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)
        def tracker = ctx.getBean(CustomizerTracker)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))

        Queue<String> responseData = conn.testStreamingRequest(client)
        conn.testStreamingResponse(responseData)

        then:
        def outerChannel = tracker.initialPipelineBuilt.poll()
        outerChannel.channel == conn.clientChannel
        outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC)
        outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP_DECODER)
        !outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP_AGGREGATOR)
        !outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP_STREAM)
        tracker.initialPipelineBuilt.isEmpty()

        def innerChannel = tracker.streamPipelineBuilt.poll()
        innerChannel.channel == conn.clientChannel
        innerChannel.handlerNames == outerChannel.handlerNames
        tracker.streamPipelineBuilt.isEmpty()

        def req1Channel = tracker.requestPipelineBuilt.poll()
        req1Channel.channel == conn.clientChannel
        req1Channel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        def req2Channel = tracker.requestPipelineBuilt.poll()
        req2Channel.channel == conn.clientChannel
        req2Channel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        tracker.requestPipelineBuilt.isEmpty()

        cleanup:
        client.close()
        ctx.close()
    }


    def 'http1 request handlers added by a customizer do not collide on a reused connection'() {
        given:
        def ctx = ApplicationContext.run([
                'spec.name': ConnectionManagerSpec.simpleName,
                'spec.request-handler': true,
                'micronaut.http.client.pool.max-concurrent-http1-connections': 1,
        ])
        def client = ctx.getBean(DefaultHttpClient)
        def customizer = ctx.getBean(RequestHandlerCustomizer)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        def namesBetweenRequests = conn.clientChannel.pipeline().names()
        conn.testExchangeResponse(conn.testExchangeRequest(client))

        then:
        // no duplicate name error when adding the handler for the second request
        customizer.errors.isEmpty()
        // the handler was added exactly once for each request, and saw that request's response
        customizer.handlerCounts == [1, 1]
        customizer.handlers.size() == 2
        customizer.handlers.every { it.responses == 1 }
        // it is removed when the request completes, and the connection is kept
        !namesBetweenRequests.contains(RequestHandlerCustomizer.NAME)
        !conn.clientChannel.pipeline().names().contains(RequestHandlerCustomizer.NAME)
        conn.clientChannel.pipeline().get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE) != null
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 customization'(boolean secure) {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.plaintext-mode': 'h2c',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)
        def tracker = ctx.getBean(CustomizerTracker)

        def conn = new EmbeddedTestConnectionHttp2()
        if (secure) {
            conn.setupHttp2Tls()
        } else {
            conn.setupH2c()
        }
        patch(client, conn)

        when:
        def r1 = conn.testExchangeRequest(client)
        if (secure) {
            conn.exchangeSettings()
        } else {
            conn.exchangeH2c()
        }
        conn.testExchangeResponse(r1)

        def r2 = conn.testStreamingRequest(client)
        conn.testStreamingResponse(r2)

        then:
        def outerChannel = tracker.initialPipelineBuilt.poll()
        outerChannel.channel == conn.clientChannel
        outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_SSL) == secure
        !outerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION)
        tracker.initialPipelineBuilt.isEmpty()

        def innerChannel = tracker.streamPipelineBuilt.poll()
        innerChannel.channel == conn.clientChannel
        innerChannel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION)
        tracker.streamPipelineBuilt.isEmpty()

        def req1Channel = tracker.requestPipelineBuilt.poll()
        req1Channel.role == NettyClientCustomizer.ChannelRole.HTTP2_STREAM
        req1Channel.channel !== conn.clientChannel
        req1Channel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        def req2Channel = tracker.requestPipelineBuilt.poll()
        req2Channel.role == NettyClientCustomizer.ChannelRole.HTTP2_STREAM
        req2Channel.channel !== conn.clientChannel
        req2Channel.handlerNames.contains(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        tracker.requestPipelineBuilt.isEmpty()

        cleanup:
        client.close()
        ctx.close()

        where:
        secure << [true, false]
    }

    def 'http1 exchange read timeout'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.read-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        // do one request
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        // connection is in reserve, should not time out
        conn.clientChannel.advanceTimeBy(10, TimeUnit.SECONDS)
        conn.advance()

        // second request
        def future = Mono.from(client.exchange('http://example.com/foo', String)).toFuture()
        conn.advance()

        conn.clientChannel.advanceTimeBy(5, TimeUnit.SECONDS)
        conn.advance()

        assert future.isDone()
        when:
        future.get()
        then:
        def e = thrown ExecutionException
        e.cause instanceof ReadTimeoutException

        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 exchange read timeout'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.read-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        // one request opens the connection
        def r1 = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(r1)

        // connection is in reserve, should not time out
        conn.clientChannel.advanceTimeBy(10, TimeUnit.SECONDS)
        conn.advance()

        // second request
        def future = Mono.from(client.exchange('https://example.com/foo', String)).toFuture()
        conn.advance()

        conn.clientChannel.advanceTimeBy(5, TimeUnit.SECONDS)
        conn.advance()

        assert future.isDone()
        when:
        future.get()
        then:
        def e = thrown ExecutionException
        e.cause instanceof ReadTimeoutException

        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 read timeout during dispatch'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.read-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        // do one request
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        // wait for one part of the interval
        conn.clientChannel.advanceTimeBy(2, TimeUnit.SECONDS)
        conn.advance()

        // second request
        def future = Mono.from(client.exchange('http://example.com/foo', String)).toFuture()
        conn.advance()

        // wait for the second part of the interval: below read-timeout, but together with the first sleep, above it
        conn.clientChannel.advanceTimeBy(3, TimeUnit.SECONDS)
        conn.advance()

        assert !future.isDone()
        conn.testExchangeResponse(future)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 ttl'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.connect-ttl': '100s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        def r1 = conn1.testExchangeRequest(client)
        conn1.clientChannel.advanceTimeBy(101, TimeUnit.SECONDS)
        conn1.testExchangeResponse(r1)

        // conn1 should expire now, conn2 will be the next connection
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 ttl'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.connect-ttl': '100s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)

        def r1 = conn1.testExchangeRequest(client)
        conn1.exchangeSettings()
        conn1.clientChannel.advanceTimeBy(101, TimeUnit.SECONDS)
        conn1.testExchangeResponse(r1)

        // conn1 should expire now, conn2 will be the next connection
        def r2 = conn2.testExchangeRequest(client)
        conn2.exchangeSettings()
        conn2.testExchangeResponse(r2)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 pool timeout'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.connection-pool-idle-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        conn1.clientChannel.advanceTimeBy(5, TimeUnit.SECONDS)
        conn1.advance()
        // conn1 should expire now, conn2 will be the next connection
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 pool timeout defaults to 60s'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        conn.clientChannel.advanceTimeBy(59, TimeUnit.SECONDS)
        conn.advance()
        then:
        assertPoolConnections(client, 1)

        when:
        conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
        conn.advance()
        then:
        !conn.clientChannel.isOpen()
        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'pool timeout counts from the end of the last request'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.connection-pool-idle-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        conn.clientChannel.advanceTimeBy(4, TimeUnit.SECONDS)
        conn.advance()
        def r2 = conn.testExchangeRequest(client)
        // t=5: the first check sees the running request, the next one is due at t=10
        conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
        conn.advance()
        // t=7: the request ends
        conn.clientChannel.advanceTimeBy(2, TimeUnit.SECONDS)
        conn.advance()
        conn.testExchangeResponse(r2)
        // t=11: the check at t=10 did not close the connection
        conn.clientChannel.advanceTimeBy(3, TimeUnit.SECONDS)
        conn.advance()
        conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
        conn.advance()
        then:
        conn.clientChannel.isOpen()
        assertPoolConnections(client, 1)

        when:
        conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
        conn.advance()
        then:
        !conn.clientChannel.isOpen()
        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'tiny pool timeout is checked at most once per millisecond'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.connection-pool-idle-timeout': '1ns',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        def r1 = conn.testExchangeRequest(client)
        conn.testExchangeResponse(r1)
        conn.clientChannel.advanceTimeBy(999, TimeUnit.MICROSECONDS)
        conn.advance()
        then:
        conn.clientChannel.isOpen()

        when:
        conn.clientChannel.advanceTimeBy(1, TimeUnit.MICROSECONDS)
        conn.advance()
        then:
        !conn.clientChannel.isOpen()

        cleanup:
        client.close()
        ctx.close()
    }

    def 'zero pool timeout disables the idle timeout'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.connection-pool-idle-timeout': '0s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        conn.clientChannel.advanceTimeBy(1, TimeUnit.DAYS)
        conn.advance()
        then:
        conn.clientChannel.isOpen()
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 pool timeout does not depend on pings, pings=#pings'(boolean pings) {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.connection-pool-idle-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        when:
        def r1 = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(r1)
        for (int i = 0; i < 4; i++) {
            conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
            if (pings) {
                conn.serverChannel.writeAndFlush(new DefaultHttp2PingFrame(i))
            }
            conn.advance()
        }
        then:
        assertPoolConnections(client, 1)

        when:
        conn.clientChannel.advanceTimeBy(1, TimeUnit.SECONDS)
        conn.advance()
        then:
        !conn.clientChannel.isOpen()
        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()

        where:
        pings << [true, false]
    }

    @Unroll
    def 'websocket ssl=#secure'(boolean secure) {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.connect-ttl': '100s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        if (secure) {
            conn.setupHttp1Tls()
        } else {
            conn.setupHttp1()
        }
        conn.serverChannel.pipeline().addLast(new HttpObjectAggregator(1024))
        patch(client, conn)

        def uri = conn.scheme + "://example.com/foo"
        Mono.from(client.connect(Ws, uri)).subscribe()
        conn.advance()
        io.netty.handler.codec.http.HttpRequest req = conn.serverChannel.readInbound()
        def handshaker = new WebSocketServerHandshakerFactory(uri, null, false).newHandshaker(req)
        handshaker.handshake(conn.serverChannel, req)
        conn.advance()

        conn.serverChannel.writeOutbound(new TextWebSocketFrame('foo'))
        conn.advance()
        TextWebSocketFrame response = conn.serverChannel.readInbound()
        assert response.text() == 'received: foo'

        cleanup:
        client.close()
        ctx.close()

        where:
        secure << [true, false]
    }

    def 'websocket upgrade is only sent once the hostname verifier accepts the server (accept=#accept)'(boolean accept) {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def ssl = (AbstractClientSslConfiguration) ctx.getBean(DefaultHttpClientConfiguration).sslConfiguration
        ssl.endpointIdentification = false
        ssl.hostnameVerifier = { String host, SSLSession session -> accept }
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1Tls()
        conn.serverChannel.pipeline().addLast(new HttpObjectAggregator(1024))
        patch(client, conn)

        when:
        def future = Mono.from(client.connect(Ws, conn.scheme + "://example.com/foo")).toFuture()
        conn.advance()
        FullHttpRequest request = conn.serverChannel.readInbound()

        then:
        if (accept) {
            assert request != null
            assert request.uri() == '/foo'
            assert request.headers().get('upgrade') == 'websocket'
            assert conn.clientChannel.isOpen()
            assert !future.isDone()
        } else {
            assert request == null
            assert !conn.clientChannel.isOpen()
            assert future.isCompletedExceptionally()
            def e = null
            try {
                future.get()
            } catch (ExecutionException ex) {
                e = ex.cause
            }
            assert e instanceof WebSocketClientException
            assert e.message == 'Error opening WebSocket client session: TLS handshake failed'
            assert e.cause instanceof SSLPeerUnverifiedException
        }

        cleanup:
        request?.release()
        client.close()
        ctx.close()

        where:
        accept << [true, false]
    }

    def 'websocket tls handshake timeout reports the cause'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.ssl.handshake-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        // the server never answers the TLS handshake
        def conn = new EmbeddedTestConnectionHttp1()
        patch(client, conn)

        when:
        def future = Mono.from(client.connect(Ws, "wss://example.com/foo")).toFuture()
        conn.advance()

        then:
        !future.isDone()

        when:
        conn.clientChannel.advanceTimeBy(5, TimeUnit.SECONDS)
        conn.advance()
        future.get()

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof WebSocketClientException
        e.cause.message == 'Error opening WebSocket client session: TLS handshake failed'
        e.cause.cause instanceof SslHandshakeTimeoutException
        !conn.clientChannel.isOpen()

        cleanup:
        for (Object msg; (msg = conn.serverChannel.readInbound()) != null;) {
            ReferenceCountUtil.release(msg)
        }
        client.close()
        ctx.close()
    }

    @ClientWebSocket
    static class Ws implements AutoCloseable {
        @Override
        void close() throws Exception {
        }

        @OnMessage
        def onMessage(String msg, WebSocketSession session) {
            return session.send('received: ' + msg)
        }
    }

    def 'cancel pool acquisition'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()

        conn.openFuture = new CompletableFuture<>()

        patch(client, conn)

        def subscription = Mono.from(client.exchange(conn.scheme + '://example.com/foo')).subscribe()
        conn.advance()
        subscription.dispose()
        // this completes the handshake
        conn.openFuture.complete(null)
        conn.advance()

        conn.testExchangeResponse(conn.testExchangeRequest(client))

        cleanup:
        client.close()
        ctx.close()
    }

    def 'max pending acquires'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.max-pending-acquires': 5,
                'micronaut.http.client.pool.max-pending-connections': 1,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()

        conn.openFuture = new CompletableFuture<>() // delay open

        patch(client, conn)

        List<CompletableFuture<?>> futures = new ArrayList<>()
        for (int i = 0; i < 6; i++) {
            futures.add(Mono.from(client.exchange(conn.scheme + '://example.com/foo')).toFuture())
        }
        conn.advance()

        for (int i = 0; i < 5; i++) {
            assert !futures.get(i).isDone()
        }
        assert futures.get(5).isDone()
        assert futures.get(5).completedExceptionally

        cleanup:
        client.close()
        ctx.close()
    }

    def 'cancelled pending acquire does not count towards max pending acquires'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.max-pending-acquires': 1,
                'micronaut.http.client.pool.max-pending-connections': 1,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()

        conn.openFuture = new CompletableFuture<>() // delay open

        patch(client, conn)

        def subscription = Mono.from(client.exchange(conn.scheme + '://example.com/foo')).subscribe()
        conn.advance()
        subscription.dispose()
        conn.advance()

        // the cancelled acquire must not block this one
        def future = conn.testExchangeRequest(client)
        conn.advance()
        assert !future.isDone()

        conn.openFuture.complete(null)
        conn.advance()

        // the new request gets the connection, not the cancelled one
        conn.testExchangeResponse(future)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'unused pools are evicted once their connections close'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        List<EmbeddedTestConnectionHttp1> conns = (0..<3).collect {
            def conn = new EmbeddedTestConnectionHttp1()
            conn.setupHttp1()
            conn
        }
        patch(client, *conns)

        conns.eachWithIndex { conn, i ->
            def host = "host${i}.example".toString()
            conn.testExchangeResponse(conn.testExchangeRequest(client, host), "keep-alive", host)
        }
        // idle connections keep their pools alive
        assert client.connectionManager.poolCount() == 3
        assertPoolConnections(client, 3)

        when:
        conns.each {
            it.clientChannel.close()
            it.advance()
        }

        then:
        client.connectionManager.poolCount() == 0
        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'pool with an idle connection is kept and a new pool is created after eviction'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        def pool = client.connectionManager.pools().values().first()

        // the idle connection is reused, and the pool stays
        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        assert client.connectionManager.poolCount() == 1
        assert client.connectionManager.pools().values().first() == pool
        assertPoolConnections(client, 1)

        conn1.clientChannel.close()
        conn1.advance()
        assert client.connectionManager.poolCount() == 0
        assert ((Pool49) pool.pool).isRetired()
        // a retired pool refuses new requests, so that callers look up a fresh one
        assert pool.acquire(null, null) == null

        when:
        // the next connection is conn2, make sure the request prefers its event loop
        ((EmbeddedConnectionManager) client.connectionManager).preferredPoolCounter.set(1)
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        then:
        client.connectionManager.poolCount() == 1
        client.connectionManager.pools().values().first() != pool
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'request does not get stuck on a retired pool that is still in the pool map'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        conn1.testExchangeResponse(conn1.testExchangeRequest(client))
        def key = client.connectionManager.pools().keySet().first()
        def pool = client.connectionManager.pools().get(key)
        conn1.clientChannel.close()
        conn1.advance()
        assert ((Pool49) pool.pool).isRetired()

        // simulate a request that looked up the pool just before it retired
        client.connectionManager.pools().put(key, pool)

        when:
        conn2.testExchangeResponse(conn2.testExchangeRequest(client))

        then:
        client.connectionManager.poolCount() == 1
        client.connectionManager.pools().get(key) != pool
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    @Timeout(30)
    def 'failed connect evicts the pool'() {
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        conn.openFuture = new CompletableFuture<>() // delay open
        patch(client, conn)

        def future = Mono.from(client.exchange('http://example.com/foo')).toFuture()
        conn.advance()
        assert !future.isDone()
        assert client.connectionManager.poolCount() == 1

        when:
        conn.openFuture.completeExceptionally(new IOException('connect failed'))
        conn.advance()

        then:
        future.isCompletedExceptionally()
        client.connectionManager.poolCount() == 0

        cleanup:
        client.close()
        ctx.close()
    }

    @Timeout(30)
    def 'pending acquire still completes when another connect fails'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.max-pending-connections': 1,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        conn1.openFuture = new CompletableFuture<>() // delay open
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        def future1 = Mono.from(client.exchange('http://example.com/foo')).toFuture()
        conn1.advance()
        // can't open a second connection, so this request waits in the pool
        def future2 = Mono.from(client.exchange('http://example.com/foo')).toFuture()
        conn2.advance()
        assert !future1.isDone()
        assert !future2.isDone()

        when:
        conn1.openFuture.completeExceptionally(new IOException('connect failed'))
        conn1.advance()
        conn2.advance()

        then:
        future1.isCompletedExceptionally()
        // the pool must not retire while future2 is still waiting
        client.connectionManager.poolCount() == 1

        when:
        conn2.testExchangeResponse(future2)

        then:
        client.connectionManager.poolCount() == 1
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'max http1 connections'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.max-pending-connections': 1,
                'micronaut.http.client.pool.max-concurrent-http1-connections': 2,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()

        patch(client, conn1, conn2)

        // we open four requests, the first two of which will open connections.
        List<CompletableFuture<HttpResponse<?>>> futures = [
                conn1.testExchangeRequest(client),
                conn2.testExchangeRequest(client),
                conn1.testExchangeRequest(client),
                conn1.testExchangeRequest(client),
        ]

        conn1.testExchangeResponse(futures.get(0))
        conn1.testExchangeResponse(futures.get(2))
        conn1.testExchangeResponse(futures.get(3))
        conn2.testExchangeResponse(futures.get(1))

        cleanup:
        client.close()
        ctx.close()
    }

    def 'multipart request'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)
        conn.serverChannel.pipeline().addLast(new HttpObjectAggregator(1024))

        def future = Mono.from(client.exchange(HttpRequest.POST(conn.scheme + '://example.com/foo', MultipartBody.builder()
                .addPart('foo', 'fn', MediaType.TEXT_PLAIN_TYPE, 'bar'.bytes)
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA), String)).toFuture()
        future.exceptionally(t -> t.printStackTrace())
        conn.advance()

        FullHttpRequest request = conn.serverChannel.readInbound()
        assert request.uri() == '/foo'
        assert request.method() == HttpMethod.POST
        assert request.headers().get('host') == 'example.com'
        assert request.headers().get("connection") == "keep-alive"
        assert request.content().isReadable(100) // cba to check the exact content

        def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer('foo'.bytes))
        response.headers().add("Content-Length", 3)
        conn.serverChannel.writeOutbound(response)
        conn.advance()
        assert future.get().body() == 'foo'

        cleanup:
        client.close()
        ctx.close()
    }

    def 'publisher request'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)
        conn.serverChannel.pipeline().addLast(new HttpObjectAggregator(1024))

        def future = Mono.from(client.exchange(HttpRequest.POST(conn.scheme + '://example.com/foo', Flux.fromIterable([1,2,3,4,5]))
                .contentType(MediaType.APPLICATION_JSON_TYPE), String)).toFuture()
        future.exceptionally(t -> t.printStackTrace())
        conn.advance()

        FullHttpRequest request = conn.serverChannel.readInbound()
        assert request.uri() == '/foo'
        assert request.method() == HttpMethod.POST
        assert request.headers().get('host') == 'example.com'
        assert request.headers().get("connection") == "keep-alive"
        assert request.content().toString(StandardCharsets.UTF_8) == '[1,2,3,4,5]'

        def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer('foo'.bytes))
        response.headers().add("Content-Length", 3)
        conn.serverChannel.writeOutbound(response)
        conn.advance()
        assert future.get().body() == 'foo'

        cleanup:
        client.close()
        ctx.close()
    }

    def 'connection pool disabled http1'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.enabled': false,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp1()
        conn1.setupHttp1()
        def conn2 = new EmbeddedTestConnectionHttp1()
        conn2.setupHttp1()
        patch(client, conn1, conn2)

        def r1 = conn1.testExchangeRequest(client)
        conn1.testExchangeResponse(r1, "close")

        def r2 = conn2.testExchangeRequest(client)
        conn2.testExchangeResponse(r2, "close")

        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'connection pool disabled http2'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.pool.enabled': false,
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)

        def r1 = conn1.testExchangeRequest(client)
        conn1.exchangeSettings()
        conn1.testExchangeResponse(r1)

        def r2 = conn2.testExchangeRequest(client)
        conn2.exchangeSettings()
        conn2.testExchangeResponse(r2)

        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'connection pool disabled http2 still limits the connection count (locality #locality)'() {
        given:
        Map<String, Object> properties = [
                'micronaut.http.client.pool.enabled': false,
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ]
        if (locality != null) {
            // the requests are spread over both event loops, so with an enforced locality the
            // second request waits in the local queue of the other loop rather than the global one
            properties['micronaut.http.client.pool.connection-locality'] = locality
        }
        def ctx = ApplicationContext.run(properties)
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)
        def connectionManager = (EmbeddedConnectionManager) client.connectionManager

        when: 'a response is held open on the first connection'
        def f1 = Mono.from(client.exchange('https://example.com/r1')).toFuture()
        f1.exceptionally(t -> t.printStackTrace())
        conn1.exchangeSettings()
        def req1 = conn1.serverChannel.<Http2HeadersFrame> readInbound()

        and: 'another request is started'
        def f2 = Mono.from(client.exchange('https://example.com/r2')).toFuture()
        f2.exceptionally(t -> t.printStackTrace())
        conn1.advance()

        then: 'it neither goes to the first connection nor opens another one, as the limit is one connection'
        req1.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r1'
        conn1.serverChannel.readInbound() == null
        connectionManager.i == 1
        !f2.done

        when: 'the held response is answered'
        conn1.respondOk(req1.stream())
        conn1.advance()
        // the new connection may be opened on the event loop of either channel
        conn2.advance()

        then: 'the first connection closes, and the waiting request opens a new one'
        f1.get().status() == HttpStatus.OK
        !conn1.clientChannel.isActive()
        connectionManager.i == 2

        when:
        conn2.exchangeSettings()
        def req2 = conn2.serverChannel.<Http2HeadersFrame> readInbound()
        conn2.respondOk(req2.stream())
        conn2.advance()

        then:
        req2.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/r2'
        f2.get().status() == HttpStatus.OK
        assertPoolConnections(client, 0)

        cleanup:
        client.close()
        ctx.close()

        where:
        locality << [null, 'enforced-always']
    }

    def 'http2 goaway'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates'  : true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)

        def future = conn1.testExchangeRequest(client)
        conn1.exchangeSettings()
        conn1.testExchangeResponse(future)

        // use NO_ERROR so that netty doesn't close the channel
        conn1.serverChannel.writeOutbound(new DefaultHttp2GoAwayFrame(Http2Error.NO_ERROR, Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8)))
        conn1.advance()

        // after goaway, new requests should use a new connection
        def future2 = conn2.testExchangeRequest(client)
        conn2.exchangeSettings()
        conn2.testExchangeResponse(future2)

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http2 connection is retired after 50 resets within 30s, not when they are spread out (pause #pause)'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def first = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(first)

        when: 'requests are cancelled before the response'
        49.times {
            def request = Mono.from(client.exchange('https://example.com/cancelled')).subscribe()
            conn.advance()
            request.dispose()
            conn.advance()
        }
        then: 'the connection is still open'
        conn.clientChannel.isActive()

        when:
        conn.clientChannel.advanceTimeBy(pause, TimeUnit.SECONDS)
        def last = Mono.from(client.exchange('https://example.com/cancelled')).subscribe()
        conn.advance()
        last.dispose()
        conn.advance()
        def resets = 0
        for (def msg = conn.serverChannel.readInbound(); msg != null; msg = conn.serverChannel.readInbound()) {
            if (msg instanceof Http2ResetFrame) {
                resets++
            }
        }
        then:
        resets == 50
        conn.clientChannel.isActive() == stillOpen

        cleanup:
        client.close()
        ctx.close()

        where:
        pause | stillOpen
        0     | false
        29    | false
        30    | true
    }

    def 'http2 goaway before next request opens a new connection'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn1 = new EmbeddedTestConnectionHttp2()
        conn1.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn1, conn2)

        when:
        def first = conn1.testExchangeRequest(client)
        conn1.exchangeSettings()
        conn1.testExchangeResponse(first)

        and:
        conn1.serverChannel.writeOutbound(new DefaultHttp2GoAwayFrame(Http2Error.NO_ERROR, Unpooled.EMPTY_BUFFER))
        conn1.advance()

        def second = conn2.testExchangeRequest(client)
        conn2.exchangeSettings()

        then:
        conn1.serverChannel.readInbound() instanceof DefaultHttp2GoAwayFrame
        conn1.serverChannel.readInbound() == null
        conn2.testExchangeResponse(second)
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    @Ignore("EmbeddedChannel.close cancels the scheduled task that runs the timeout")
    def 'http2 channel inactive but fire inactive channel scheduled after acquire'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.read-timeout': '5s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        def conn2 = new EmbeddedTestConnectionHttp2()
        conn2.setupHttp2Tls()
        patch(client, conn, conn2)

        // The channel inactive event is scheduled to be fired in the event loop
        // after the channel is already inactive. If code running in the event loop
        // relies on the event being received to finish, it will block forever.

        // first request
        def future = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        // this closes the channel, but doesn't fire channel inactive
        conn.clientChannel.unsafe().closeForcibly()

        // second request
        Executable executable = () -> {
            // this would block forever before the fix
            def future2 = conn2.testExchangeRequest(client)
            // this will fire channel inactive
            conn.clientChannel.close()
            conn2.exchangeSettings()
            conn2.testExchangeResponse(future2)
        };
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10), executable);

        // first request times out as channel was closed
        when:
        future.get()
        then:
        def e = thrown ExecutionException
        e.cause instanceof ReadTimeoutException

        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'timeout before dispatch0'(boolean http2) {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.read-timeout': '1s',
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn
        if (http2) {
            conn = new EmbeddedTestConnectionHttp2()
            conn.setupHttp2Tls()
        } else {
            conn = new EmbeddedTestConnectionHttp1()
            conn.setupHttp1()
        }
        patch(client, conn)

        // do one request
        def r1 = conn.testExchangeRequest(client)
        if (http2) {
            conn.exchangeSettings()
        }
        conn.testExchangeResponse(r1)
        // trigger timeout
        conn.clientChannel.advanceTimeBy(2, TimeUnit.SECONDS)

        // second request
        // this triggers the dispatch0 logic to be delayed with execute
        conn.inEventLoop = false
        def future = Mono.from(client.exchange(conn.scheme + '://example.com/foo')).toFuture()
        future.exceptionally(t -> t.printStackTrace())
        conn.inEventLoop = true
        conn.clientChannel.runScheduledPendingTasks()
        conn.advance()
        conn.testExchangeResponse(future)

        cleanup:
        client.close()
        ctx.close()

        where:
        http2 << [false, true]
    }

    def 'automated ping, writes only'(String prop, boolean ping) {
        given:
        def props = [
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ]
        props.put(prop, '1s')
        def ctx = ApplicationContext.run(props)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        // do one request
        def r1 = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(r1)

        for (int i = 0; i < 8; i++) {
            conn.testExchangeRequest(client)
            conn.clientChannel.advanceTimeBy(250, TimeUnit.MILLISECONDS)
        }
        conn.advance()

        def msgs = conn.serverChannel.inboundMessages().toList()

        expect:
        msgs.size() >= (ping ? 9 : 8)
        msgs.any { it instanceof Http2PingFrame } == ping

        cleanup:
        client.close()
        ctx.close()

        where:
        prop                                              | ping
        'micronaut.http.client.http2.ping-interval-read'  | true
        'micronaut.http.client.http2.ping-interval-write' | false
        'micronaut.http.client.http2.ping-interval-idle'  | false
    }

    def 'automated ping, no traffic'(String prop, boolean ping) {
        given:
        def props = [
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ]
        props.put(prop, '1s')
        def ctx = ApplicationContext.run(props)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        // do one request
        def r1 = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(r1)

        conn.clientChannel.advanceTimeBy(2, TimeUnit.SECONDS)
        conn.advance()

        expect:
        conn.serverChannel.readInbound() instanceof Http2PingFrame == ping

        cleanup:
        client.close()
        ctx.close()

        where:
        prop                                              | ping
        'micronaut.http.client.http2.ping-interval-read'  | true
        'micronaut.http.client.http2.ping-interval-write' | true
        'micronaut.http.client.http2.ping-interval-idle'  | true
    }

    def 'http2 server ping'() {
        given:
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def future = conn.testExchangeRequest(client)
        conn.exchangeSettings()
        conn.testExchangeResponse(future)

        assertPoolConnections(client, 1)

        conn.serverChannel.writeAndFlush(new DefaultHttp2PingFrame(123))
        conn.advance()

        expect:
        def pong = conn.serverChannel.readInbound()
        pong instanceof Http2PingFrame
        pong.ack
        pong.content == 123

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 response handler is installed once per connection'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)
        conn.serverChannel.pipeline().addLast(new HttpObjectAggregator(1024))

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        def pipeline = conn.clientChannel.pipeline()
        def handlerNames = pipeline.names()
        def handler = pipeline.get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        then:
        handler instanceof Http1ResponseHandler
        handler.idle
        pipeline.toMap().values().count { it instanceof Http1ResponseHandler } == 1

        when:
        for (int i = 0; i < 5; i++) {
            conn.testExchangeResponse(conn.testExchangeRequest(client))
            conn.testStreamingResponse(conn.testStreamingRequest(client))
            conn.testPublisherRequest(client)
        }

        then:
        // the same handler served every request, and no request left anything behind
        pipeline.names() == handlerNames
        pipeline.get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE).is(handler)
        pipeline.toMap().values().count { it instanceof Http1ResponseHandler } == 1
        handler.idle
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'http1 connection serves the next request after a cancelled streaming response'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': ConnectionManagerSpec.simpleName])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        when:
        def received = new ArrayDeque<String>()
        Disposable subscription = Flux.from(client.dataStream(HttpRequest.GET(conn.scheme + '://example.com/foo')))
                .subscribe(b -> received.add(b.toString(StandardCharsets.UTF_8)))
        conn.advance()
        io.netty.handler.codec.http.HttpRequest request = conn.serverChannel.readInbound()
        def tail = conn.serverChannel.readInbound()
        def handler = conn.clientChannel.pipeline().get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE)

        then:
        request.uri() == '/foo'
        tail == null || tail instanceof LastHttpContent
        handler instanceof Http1ResponseHandler
        !handler.idle

        when:
        def response = new DefaultHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
        response.headers().add('content-length', 6)
        conn.serverChannel.writeOutbound(response)
        conn.serverChannel.writeOutbound(new DefaultHttpContent(Unpooled.wrappedBuffer('foo'.bytes)))
        conn.advance()

        then:
        received.poll() == 'foo'

        when:
        // the consumer goes away while the body is still on the wire
        subscription.dispose()
        conn.advance()
        conn.serverChannel.writeOutbound(new DefaultLastHttpContent(Unpooled.wrappedBuffer('bar'.bytes)))
        conn.advance()

        then:
        // the rest of the body is drained, nothing is delivered, and the connection is kept
        received.isEmpty()
        handler.idle
        conn.clientChannel.isOpen()
        assertPoolConnections(client, 1)

        when:
        conn.testExchangeResponse(conn.testExchangeRequest(client))

        then:
        conn.clientChannel.pipeline().get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE).is(handler)
        handler.idle
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'raw exchange cancelled before the response closes the http1 connection'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        def body = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE).copyOf('foo', StandardCharsets.UTF_8)
        def exchange = new RawExchange(client, HttpRequest.POST(conn.scheme + '://example.com/foo', null), body)
        conn.advance()

        io.netty.handler.codec.http.HttpRequest request = conn.serverChannel.readInbound()
        assert request.uri() == '/foo'
        assert request.method() == HttpMethod.POST
        LastHttpContent content = conn.serverChannel.readInbound()
        assert content.content().toString(StandardCharsets.UTF_8) == 'foo'
        content.release()

        when:
        exchange.cancel()
        conn.advance()

        then:
        // the connection is closed, and nothing is delivered, not even the error of the closed connection
        !conn.clientChannel.isOpen()
        !exchange.done
        assertPoolConnections(client, 0)

        when:
        // a response that arrives anyway is dropped
        conn.respondOk()
        conn.advance()

        then:
        !exchange.done

        cleanup:
        client.close()
        ctx.close()
    }

    def 'raw exchange cancelled while its response is on the wire discards the response'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        patch(client, conn)

        def exchange = new RawExchange(client, HttpRequest.GET(conn.scheme + '://example.com/foo'), null)
        conn.advance()

        io.netty.handler.codec.http.HttpRequest request = conn.serverChannel.readInbound()
        assert request.uri() == '/foo'
        def tail = conn.serverChannel.readInbound()
        assert tail == null || tail instanceof LastHttpContent

        def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer('foo'.bytes))
        response.headers().add('content-length', 3)
        conn.serverChannel.writeOutbound(response)

        when:
        // the response is sent, but the client has not read it yet
        exchange.cancel()
        conn.advance()

        then:
        // the response is not delivered, but it was read completely, so the connection is kept
        !exchange.done
        conn.clientChannel.isOpen()
        assertPoolConnections(client, 1)

        and:
        // and it is reused
        conn.testExchangeResponse(conn.testExchangeRequest(client))
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'raw exchange cancelled before the response resets only the http2 stream'() {
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'spec.name': ConnectionManagerSpec.simpleName,
        ])
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp2()
        conn.setupHttp2Tls()
        patch(client, conn)

        def exchange = new RawExchange(client, HttpRequest.GET(conn.scheme + '://example.com/foo'), null)
        conn.exchangeSettings()

        Http2HeadersFrame request = conn.serverChannel.readInbound()
        assert request.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/foo'

        when:
        exchange.cancel()
        conn.advance()

        then:
        // the stream is reset, nothing is delivered
        Http2ResetFrame reset = conn.serverChannel.readInbound()
        reset.stream().id() == request.stream().id()
        !exchange.done

        and:
        // the connection is kept and reused
        conn.clientChannel.isOpen()
        assertPoolConnections(client, 1)

        when:
        def future = conn.testExchangeRequest(client)
        conn.advance()
        conn.testExchangeResponse(future)

        then:
        assertPoolConnections(client, 1)

        cleanup:
        client.close()
        ctx.close()
    }

    def 'raw exchange cancelled while it waits for a connection closes its body'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def conn = new EmbeddedTestConnectionHttp1()
        conn.setupHttp1()
        conn.openFuture = new CompletableFuture<>() // delay open
        patch(client, conn)

        boolean discarded = false
        def body = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)
                .adapt(Flux.<ReadBuffer> never(), BodySizeLimits.UNLIMITED, null, { discarded = true })
        def exchange = new RawExchange(client, HttpRequest.POST(conn.scheme + '://example.com/foo', null), body)
        conn.advance()
        assert !discarded

        when:
        exchange.cancel()
        conn.advance()

        then:
        discarded
        !exchange.done

        when:
        // the connection that opens later serves the next exchange
        conn.openFuture.complete(null)
        conn.advance()

        then:
        conn.testExchangeResponse(conn.testExchangeRequest(client))

        cleanup:
        client.close()
        ctx.close()
    }

    def 'raw exchange that cannot be sent closes its body'() {
        def ctx = ApplicationContext.run('spec.name': ConnectionManagerSpec.simpleName)
        def client = ctx.getBean(DefaultHttpClient)

        def request = Stub(HttpRequest) {
            toMutableRequest() >> { throw new IllegalStateException('not mutable') }
        }
        def body = Mock(CloseableByteBody)

        when:
        client.exchange(request, body, (Thread) null)

        then:
        def e = thrown IllegalStateException
        e.message == 'not mutable'
        1 * body.close()

        cleanup:
        client.close()
        ctx.close()
    }

    /**
     * An exchange of the raw client, subscribed to until {@link #cancel}.
     */
    static class RawExchange {
        final Disposable subscription
        volatile HttpResponse<?> response
        volatile Throwable error

        RawExchange(RawHttpClient client, HttpRequest<?> request, CloseableByteBody body) {
            subscription = Mono.from(client.exchange(request, body, (Thread) null))
                    .subscribe(r -> response = r, e -> error = e)
        }

        boolean isDone() {
            return response != null || error != null
        }

        void cancel() {
            subscription.dispose()
        }
    }

    void assertPoolConnections(DefaultHttpClient client, int count) {
        assert client.connectionManager.getChannels().size() == count
        client.connectionManager.getChannels().forEach { assert it.isActive() }
    }

    static class EmbeddedTestConnectionBase {
        final EmbeddedChannel serverChannel
        CompletableFuture<?> openFuture = CompletableFuture.completedFuture(null)
        EmbeddedChannel clientChannel
        ChannelInitializer<EmbeddedChannel> clientInitializer = new ChannelInitializer<EmbeddedChannel>() {
            @Override
            protected void initChannel(EmbeddedChannel ch) throws Exception {
                ch.freezeTime()
                ch.config().setAutoRead(false)
                EmbeddedTestUtil.connect(serverChannel, ch)
            }
        }
        boolean inEventLoop = true

        EmbeddedTestConnectionBase() {
            serverChannel = new EmbeddedServerChannel(new DummyChannelId('server'))
            serverChannel.freezeTime()
            serverChannel.config().setAutoRead(true)
        }

        final void advance() {
            EmbeddedTestUtil.advance(serverChannel, clientChannel)
        }
    }

    static class EmbeddedServerChannel extends EmbeddedChannel implements ServerChannel {
        EmbeddedServerChannel(ChannelId channelId) {
            super(channelId)
        }
    }

    static class EmbeddedTestConnectionHttp1 extends EmbeddedTestConnectionBase {
        private String scheme

        void setupHttp1() {
            scheme = 'http'
            serverChannel.pipeline()
                    .addLast(new HttpServerCodec())
        }

        void setupHttp1Tls() {
            def certificate = new SelfSignedCertificate()
            def builder = SslContextBuilder.forServer(certificate.key(), certificate.cert())
            NettyTlsUtils.setupServerBuilder(builder, new SslConfiguration(), HttpVersion.HTTP_1_1);
            def tlsHandler = builder.build().newHandler(ByteBufAllocator.DEFAULT)

            scheme = 'https'
            serverChannel.pipeline()
                    .addLast(tlsHandler)
                    .addLast(new HttpServerCodec())
        }

        void respondOk() {
            def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
            response.headers().add('content-length', 0)
            serverChannel.writeOutbound(response)
        }

        CompletableFuture<HttpResponse<?>> testExchangeRequest(HttpClient client, String host = 'example.com') {
            def future = Mono.from(client.exchange(scheme + '://' + host + '/foo')).toFuture()
            future.exceptionally(t -> t.printStackTrace())
            advance()
            return future
        }

        void testExchangeResponse(CompletableFuture<HttpResponse<?>> future, String connectionHeader = "keep-alive", String host = 'example.com') {
            io.netty.handler.codec.http.HttpRequest request = serverChannel.readInbound()
            assert request.uri() == '/foo'
            assert request.method() == HttpMethod.GET
            assert request.headers().get('host') == host
            assert request.headers().get("connection") == connectionHeader

            def tail = serverChannel.readInbound()
            assert tail == null || tail instanceof LastHttpContent

            respondOk()
            advance()

            assert future.get().status() == HttpStatus.OK
        }

        /**
         * A request with a streaming (publisher) body, which is written by a StreamWriter. The
         * server needs a HttpObjectAggregator.
         */
        void testPublisherRequest(HttpClient client) {
            def future = Mono.from(client.exchange(HttpRequest.POST(scheme + '://example.com/foo', Flux.fromIterable([1, 2, 3]))
                    .contentType(MediaType.APPLICATION_JSON_TYPE), String)).toFuture()
            future.exceptionally(t -> t.printStackTrace())
            advance()

            FullHttpRequest request = serverChannel.readInbound()
            assert request.uri() == '/foo'
            assert request.method() == HttpMethod.POST
            assert request.headers().get('host') == 'example.com'
            assert request.headers().get("connection") == "keep-alive"
            assert request.content().toString(StandardCharsets.UTF_8) == '[1,2,3]'
            request.release()

            def response = new DefaultFullHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer('foo'.bytes))
            response.headers().add("Content-Length", 3)
            serverChannel.writeOutbound(response)
            advance()
            assert future.get().body() == 'foo'
        }

        private Queue<String> testStreamingRequest(StreamingHttpClient client) {
            def responseData = new ArrayDeque<String>()
            Flux.from(client.dataStream(HttpRequest.GET(scheme + '://example.com/foo')))
                    .doOnError(t -> t.printStackTrace())
                    .doOnComplete(() -> responseData.add("END"))
                    .subscribe(b -> responseData.add(b.toString(StandardCharsets.UTF_8)))
            responseData
        }

        private void testStreamingResponse(Queue<String> responseData) {
            advance()

            io.netty.handler.codec.http.HttpRequest request = serverChannel.readInbound()
            assert request.uri() == '/foo'
            assert request.method() == HttpMethod.GET
            assert request.headers().get('host') == 'example.com'
            assert request.headers().get("connection") == "keep-alive"

            def tail = serverChannel.readInbound()
            assert tail == null || tail instanceof LastHttpContent

            def response = new DefaultHttpResponse(io.netty.handler.codec.http.HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
            response.headers().add('content-length', 6)
            serverChannel.writeOutbound(response)
            serverChannel.writeOutbound(new DefaultHttpContent(Unpooled.wrappedBuffer('foo'.bytes)))
            advance()

            assert responseData.poll() == 'foo'
            assert responseData.isEmpty()

            serverChannel.writeOutbound(new DefaultLastHttpContent(Unpooled.wrappedBuffer('bar'.bytes)))
            advance()

            assert responseData.poll() == 'bar'
            assert responseData.poll() == 'END'
        }
    }

    static class EmbeddedTestConnectionHttp2 extends EmbeddedTestConnectionBase {
        private String scheme
        Http2FrameStream h2cResponseStream
        Http2FrameCodec serverFrameCodec

        void setupHttp2Tls(Http2Settings serverSettings = Http2Settings.defaultSettings()) {
            scheme = 'https'

            def certificate = new SelfSignedCertificate()
            def builder = SslContextBuilder.forServer(certificate.key(), certificate.cert())
            NettyTlsUtils.setupServerBuilder(builder, new SslConfiguration(), HttpVersion.HTTP_2_0);
            def tlsHandler = builder.build().newHandler(ByteBufAllocator.DEFAULT)

            serverChannel.pipeline()
                    .addLast(tlsHandler)
                    .addLast(new ApplicationProtocolNegotiationHandler("h2") {
                        @Override
                        protected void configurePipeline(ChannelHandlerContext chtx, String protocol) throws Exception {
                            serverFrameCodec = Http2FrameCodecBuilder.forServer().initialSettings(serverSettings).build()
                            chtx.pipeline()
                                    .addLast(serverFrameCodec)
                        }
                    })
        }

        void setupH2c() {
            scheme = 'http'

            ChannelHandler responseStreamHandler = new ChannelInboundHandlerAdapter() {
                @Override
                void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
                    if (evt instanceof Http2FrameStreamEvent && evt.stream().id() == 1) {
                        h2cResponseStream = evt.stream()
                    }

                    super.userEventTriggered(ctx, evt)
                }
            }
            serverFrameCodec = Http2FrameCodecBuilder.forServer()
                    .build()
            HttpServerUpgradeHandler.UpgradeCodecFactory upgradeCodecFactory = protocol -> {
                if (AsciiString.contentEquals("h2c", protocol)) {
                    return new Http2ServerUpgradeCodec(serverFrameCodec, responseStreamHandler)
                } else {
                    return null
                }
            }

            HttpServerCodec sourceCodec = new HttpServerCodec()
            serverChannel.pipeline()
                    .addLast(new LoggingHandler(LogLevel.INFO))
                    .addLast(sourceCodec)
                    .addLast(new HttpServerUpgradeHandler(sourceCodec, upgradeCodecFactory, 1024))
        }

        void exchangeSettings() {
            advance()

            assert serverChannel.readInbound() instanceof Http2SettingsFrame
            assert serverChannel.readInbound() instanceof Http2SettingsAckFrame
        }

        void exchangeH2c() {
            advance()

            Http2HeadersFrame upgradeRequest = serverChannel.readInbound()
            assert upgradeRequest.headers().get(Http2Headers.PseudoHeaderName.METHOD.value()) == 'GET'
            assert upgradeRequest.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/'
            assert upgradeRequest.headers().get(Http2Headers.PseudoHeaderName.AUTHORITY.value()) == 'example.com:80'
            assert upgradeRequest.headers().get('content-length') == '0'
            // client closes the stream immediately
            assert upgradeRequest.stream().state() == Http2Stream.State.CLOSED

            assert serverChannel.readInbound() instanceof Http2SettingsFrame
            assert serverChannel.readInbound() instanceof Http2ResetFrame
            assert serverChannel.readInbound() instanceof Http2SettingsAckFrame
        }

        void sendMaxConcurrentStreams(int maxConcurrentStreams) {
            serverChannel.writeOutbound(new DefaultHttp2SettingsFrame(new Http2Settings().maxConcurrentStreams(maxConcurrentStreams)))
            advance()
            assert serverChannel.readInbound() instanceof Http2SettingsAckFrame
        }

        void respondOk(Http2FrameStream stream) {
            def responseHeaders = new DefaultHttp2Headers()
            responseHeaders.add(Http2Headers.PseudoHeaderName.STATUS.value(), "200")
            serverChannel.writeOutbound(new DefaultHttp2HeadersFrame(responseHeaders, true).stream(stream))
        }

        Future<HttpResponse<?>> testExchangeRequest(HttpClient client) {
            def future = Mono.from(client.exchange(scheme + '://example.com/foo')).toFuture()
            future.exceptionally(t -> t.printStackTrace())
            return future
        }

        void testExchangeResponse(Future<HttpResponse<?>> future) {
            Http2HeadersFrame request = serverChannel.readInbound()
            assert request.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/foo'
            assert request.headers().get(Http2Headers.PseudoHeaderName.SCHEME.value()) == scheme
            assert request.headers().get(Http2Headers.PseudoHeaderName.AUTHORITY.value()) == 'example.com'
            assert request.headers().get(Http2Headers.PseudoHeaderName.METHOD.value()) == 'GET'

            respondOk(request.stream())
            advance()

            assert future.isDone()
            def response = future.get()
            assert response.status() == HttpStatus.OK
        }

        Queue<String> testStreamingRequest(StreamingHttpClient client) {
            def responseData = new ArrayDeque<String>()
            Flux.from(client.dataStream(HttpRequest.GET(scheme + '://example.com/foo')))
                    .doOnError(t -> t.printStackTrace())
                    .doOnComplete(() -> responseData.add("END"))
                    .subscribe(b -> responseData.add(b.toString(StandardCharsets.UTF_8)))
            return responseData
        }

        void testStreamingResponse(Queue<String> responseData) {
            advance()
            Http2HeadersFrame request = serverChannel.readInbound()
            assert request.headers().get(Http2Headers.PseudoHeaderName.PATH.value()) == '/foo'
            assert request.headers().get(Http2Headers.PseudoHeaderName.SCHEME.value()) == scheme
            assert request.headers().get(Http2Headers.PseudoHeaderName.AUTHORITY.value()) == 'example.com'
            assert request.headers().get(Http2Headers.PseudoHeaderName.METHOD.value()) == 'GET'

            def responseHeaders = new DefaultHttp2Headers()
            responseHeaders.add(Http2Headers.PseudoHeaderName.STATUS.value(), "200")
            serverChannel.writeOutbound(new DefaultHttp2HeadersFrame(responseHeaders, false).stream(request.stream()))
            serverChannel.writeOutbound(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer('foo'.bytes)).stream(request.stream()))
            advance()

            assert responseData.poll() == 'foo'
            assert responseData.isEmpty()

            serverChannel.writeOutbound(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer('bar'.bytes), true).stream(request.stream()))
            advance()

            assert responseData.poll() == 'bar'
            assert responseData.poll() == 'END'
        }
    }

    /**
     * Customizer that appends a recording inbound handler to every channel it specializes for,
     * like a logging customizer would.
     */
    @Requires(property = "spec.recorder", value = "true")
    @Singleton
    static class ResponseRecorder implements NettyClientCustomizer, BeanCreatedEventListener<Registry> {
        final List<Object> messages = new ArrayList<>()

        @Override
        NettyClientCustomizer specializeForChannel(Channel channel, ChannelRole role) {
            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                @Override
                void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    messages.add(msg)
                    super.channelRead(ctx, msg)
                }
            })
            return this
        }

        @Override
        Registry onCreated(BeanCreatedEvent<Registry> event) {
            event.getBean().register(this)
            return event.getBean()
        }
    }

    /**
     * Customizer that adds a named handler for each request, like the documented logbook
     * customizer.
     */
    @Requires(property = "spec.request-handler", value = "true")
    @Singleton
    static class RequestHandlerCustomizer implements NettyClientCustomizer, BeanCreatedEventListener<Registry> {
        static final String NAME = "request-handler"

        final List<Throwable> errors = new ArrayList<>()
        final List<Integer> handlerCounts = new ArrayList<>()
        final List<CountingHandler> handlers = new ArrayList<>()

        @Override
        NettyClientCustomizer specializeForChannel(Channel channel, ChannelRole role) {
            return new NettyClientCustomizer() {
                @Override
                NettyClientCustomizer specializeForChannel(Channel channel_, ChannelRole role_) {
                    return RequestHandlerCustomizer.this.specializeForChannel(channel_, role_)
                }

                @Override
                void onRequestPipelineBuilt() {
                    def handler = new CountingHandler()
                    try {
                        channel.pipeline().addBefore(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE, NAME, handler)
                    } catch (Throwable t) {
                        errors.add(t)
                        throw t
                    }
                    handlers.add(handler)
                    handlerCounts.add(channel.pipeline().names().count { it == NAME } as Integer)
                }
            }
        }

        @Override
        Registry onCreated(BeanCreatedEvent<Registry> event) {
            event.getBean().register(this)
            return event.getBean()
        }

        static class CountingHandler extends ChannelInboundHandlerAdapter {
            int responses

            @Override
            void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                if (msg instanceof io.netty.handler.codec.http.HttpResponse) {
                    responses++
                }
                super.channelRead(ctx, msg)
            }
        }
    }

    @Requires(property = "spec.name", value = "ConnectionManagerSpec")
    @Singleton
    static class CustomizerTracker implements NettyClientCustomizer, BeanCreatedEventListener<Registry> {
        final Queue<Snapshot> initialPipelineBuilt = new ArrayDeque<>()
        final Queue<Snapshot> streamPipelineBuilt = new ArrayDeque<>()
        final Queue<Snapshot> requestPipelineBuilt = new ArrayDeque<>()

        @Override
        NettyClientCustomizer specializeForChannel(Channel channel, ChannelRole role) {
            return new NettyClientCustomizer() {
                @Override
                NettyClientCustomizer specializeForChannel(Channel channel_, ChannelRole role_) {
                    return CustomizerTracker.this.specializeForChannel(channel_, role_)
                }

                Snapshot snap() {
                    return new Snapshot(channel, role, channel.pipeline().names())
                }

                @Override
                void onInitialPipelineBuilt() {
                    initialPipelineBuilt.add(snap())
                }

                @Override
                void onStreamPipelineBuilt() {
                    streamPipelineBuilt.add(snap())
                }

                @Override
                void onRequestPipelineBuilt() {
                    requestPipelineBuilt.add(snap())
                }
            }
        }

        @Override
        Registry onCreated(BeanCreatedEvent<Registry> event) {
            event.getBean().register(this)
            return event.getBean()
        }

        static class Snapshot {
            final Channel channel
            final ChannelRole role
            final List<String> handlerNames

            Snapshot(Channel channel, ChannelRole role, List<String> handlerNames) {
                this.channel = channel
                this.role = role
                this.handlerNames = handlerNames
            }
        }
    }
}
