package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClientConfiguration
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.exceptions.UnprocessedRequestException
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2FrameStream
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.util.ReferenceCountUtil
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Http2ResetBudgetSpec extends Specification {
    @AutoCleanup
    Upstream upstream = new Upstream()

    def 'abandoned http2 streams do not trip the upstream reset limit for other requests'() {
        given:
        def appCtx = ApplicationContext.run(clientConfig())
        def client = appCtx.createBean(StreamingHttpClient, new URL("http://127.0.0.1:$upstream.port"))

        when:
        // a victim request is in flight on the shared connection
        def victim = Mono.from(client.exchange(HttpRequest.GET('/slow'), String)).toFuture()
        def runSlow = upstream.slowResponder.get(10, TimeUnit.SECONDS)

        // another caller abandons many streamed responses, each ending in RST_STREAM
        for (int i = 0; i < 49; i++) {
            abandon(client)
        }
        upstream.awaitResets(49)
        then:
        // 49 resets: the connection is still used
        upstream.connections.get() == 1

        when:
        abandon(client)
        upstream.awaitResets(50)
        abandon(client)
        then:
        // the 50th reset retired the connection, the next request used a new one
        upstream.connections.get() == 2

        when:
        for (int i = 0; i < 200; i++) {
            abandon(client)
        }
        runSlow.run()
        HttpResponse<String> response = victim.get(10, TimeUnit.SECONDS)

        then:
        response.status() == HttpStatus.OK
        response.body() == 'victim-ok'
        upstream.connections.get() > 2

        cleanup:
        client?.close()
        appCtx?.close()
    }

    def 'concurrently abandoned http2 streams at retirement do not trip the upstream reset limit'() {
        given:
        def appCtx = ApplicationContext.run(clientConfig())
        def client = appCtx.createBean(StreamingHttpClient, new URL("http://127.0.0.1:$upstream.port"))
        // the upstream allows 100 concurrent streams (netty default). One is the victim.
        int concurrent = 99

        when:
        def victim = Mono.from(client.exchange(HttpRequest.GET('/slow'), String)).toFuture()
        def runSlow = upstream.slowResponder.get(10, TimeUnit.SECONDS)

        // two rounds of the worst case: just below the budget sequentially, then as many
        // concurrent abandoned streams as the upstream allows. Without the budget, both rounds
        // reset on the victim's connection and exceed the upstream limit.
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 49; i++) {
                abandon(client)
            }
            // make sure those streams are closed, so the held streams fit next to the victim
            upstream.awaitResets(round * (49 + concurrent) + 49)
            List<CompletableFuture<?>> held = []
            for (int i = 0; i < concurrent; i++) {
                held.add(Flux.from(client.dataStream(HttpRequest.GET('/held'))).next().toFuture())
            }
            new PollingConditions(timeout: 10).eventually {
                assert upstream.held.size() == concurrent
            }
            upstream.releaseHeld()
            for (CompletableFuture<?> f : held) {
                f.get(10, TimeUnit.SECONDS)
            }
            upstream.awaitResets((round + 1) * (49 + concurrent))
        }
        runSlow.run()
        HttpResponse<String> response = victim.get(10, TimeUnit.SECONDS)

        then:
        response.status() == HttpStatus.OK
        response.body() == 'victim-ok'
        upstream.connections.get() == 2

        cleanup:
        client?.close()
        appCtx?.close()
    }

    def 'closing the client also closes a retired http2 connection'() {
        given:
        def appCtx = ApplicationContext.run(clientConfig())
        def client = appCtx.createBean(StreamingHttpClient, new URL("http://127.0.0.1:$upstream.port"))

        when:
        def victim = Mono.from(client.exchange(HttpRequest.GET('/slow'), String)).toFuture()
        upstream.slowResponder.get(10, TimeUnit.SECONDS)
        for (int i = 0; i < 50; i++) {
            abandon(client)
        }
        upstream.awaitResets(50)
        abandon(client)
        then:
        upstream.connections.get() == 2
        upstream.openConnections.get() == 2

        when:
        client.close()
        then:
        new PollingConditions(timeout: 5).eventually {
            assert upstream.openConnections.get() == 0
            assert victim.isDone()
        }

        cleanup:
        client?.close()
        appCtx?.close()
    }

    def 'streams reset by the upstream do not retire the http2 connection'() {
        given:
        def appCtx = ApplicationContext.run(clientConfig())
        def client = appCtx.createBean(StreamingHttpClient, new URL("http://127.0.0.1:$upstream.port"))

        when:
        int refused = 0
        60.times {
            try {
                client.toBlocking().exchange(HttpRequest.GET('/refused'))
            } catch (UnprocessedRequestException e) {
                assert e.reason == UnprocessedRequestException.Reason.STREAM_REFUSED
                refused++
            }
        }
        abandon(client)
        then:
        refused == 60
        upstream.connections.get() == 1

        cleanup:
        client?.close()
        appCtx?.close()
    }

    def 'a request that fails before it is written does not count as a reset'() {
        given:
        def appCtx = ApplicationContext.run(clientConfig())
        def failPreparation = new AtomicBoolean()
        // not registered in the client registry, which would log and swallow the failure
        def customizer = new NettyClientCustomizer() {
            @Override
            NettyClientCustomizer specializeForChannel(Channel channel, NettyClientCustomizer.ChannelRole role) {
                return this
            }

            @Override
            void onRequestPipelineBuilt() {
                if (failPreparation.get()) {
                    throw new IllegalStateException('preparation failed')
                }
            }
        }
        def client = DefaultHttpClient.builder()
                .uri(new URI("http://127.0.0.1:$upstream.port"))
                .configuration(appCtx.getBean(HttpClientConfiguration))
                .clientCustomizer(customizer)
                .build()

        when:
        for (int i = 0; i < 49; i++) {
            abandon(client)
        }
        upstream.awaitResets(49)
        failPreparation.set(true)
        client.toBlocking().exchange(HttpRequest.GET('/unsent'))
        then:
        def e = thrown(Exception)
        e.toString().contains('preparation failed') || e.cause?.toString()?.contains('preparation failed')

        when:
        failPreparation.set(false)
        abandon(client)
        then:
        // the connection is retired only now, by the 50th reset
        upstream.connections.get() == 1

        when:
        upstream.awaitResets(50)
        abandon(client)
        then:
        upstream.connections.get() == 2

        cleanup:
        client?.close()
        appCtx?.close()
    }

    private static Map<String, Object> clientConfig() {
        return [
                'micronaut.http.client.plaintext-mode': 'h2c_prior_knowledge',
                'micronaut.http.client.read-timeout'  : '60s',
        ]
    }

    private static void abandon(StreamingHttpClient client) {
        // take the first chunk of a large streamed response and cancel
        Flux.from(client.dataStream(HttpRequest.GET('/big'))).blockFirst(Duration.ofSeconds(10))
    }

    /**
     * Upstream with netty's default server settings: at most 200 RST_STREAM per 30 seconds per
     * connection, after that the connection is closed with ENHANCE_YOUR_CALM. 100 concurrent
     * streams.
     */
    static class Upstream implements AutoCloseable {
        final AtomicInteger connections = new AtomicInteger()
        final AtomicInteger openConnections = new AtomicInteger()
        final AtomicInteger resets = new AtomicInteger()
        final CompletableFuture<Runnable> slowResponder = new CompletableFuture<>()
        final Queue<Runnable> held = new ConcurrentLinkedQueue<>()
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        final Channel server
        final int port

        Upstream() {
            server = new ServerBootstrap()
                    .group(group)
                    .channel(NioServerSocketChannel)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) throws Exception {
                            connections.incrementAndGet()
                            openConnections.incrementAndGet()
                            ch.closeFuture().addListener { openConnections.decrementAndGet() }
                            ch.pipeline()
                                    .addLast(Http2FrameCodecBuilder.forServer().build())
                                    .addLast(new ChannelInboundHandlerAdapter() {
                                        @Override
                                        void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                                            if (msg instanceof Http2ResetFrame) {
                                                resets.incrementAndGet()
                                            }
                                            if (msg instanceof Http2HeadersFrame && msg.headers().method() != null) {
                                                Http2FrameStream stream = msg.stream()
                                                def path = msg.headers().path().toString()
                                                if (path == '/slow') {
                                                    slowResponder.complete(() -> ctx.channel().eventLoop().execute(() -> {
                                                        ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status('200'), false).stream(stream))
                                                        ctx.writeAndFlush(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer('victim-ok'.bytes), true).stream(stream))
                                                    }))
                                                } else if (path == '/held') {
                                                    held.add(() -> ctx.channel().eventLoop().execute(() -> sendBig(ctx, stream)))
                                                } else if (path == '/refused') {
                                                    ctx.writeAndFlush(new DefaultHttp2ResetFrame(Http2Error.REFUSED_STREAM).stream(stream))
                                                } else {
                                                    sendBig(ctx, stream)
                                                }
                                            }
                                            ReferenceCountUtil.release(msg)
                                        }
                                    })
                        }
                    })
                    .bind('127.0.0.1', 0).sync().channel()
            port = ((InetSocketAddress) server.localAddress()).port
        }

        private static void sendBig(ChannelHandlerContext ctx, Http2FrameStream stream) {
            // large streaming response, more than the client drains when the body is
            // abandoned, so the client resets the stream
            ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status('200'), false).stream(stream))
            for (int i = 0; i < 8; i++) {
                ctx.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(new byte[16384]), false).stream(stream))
            }
            ctx.flush()
        }

        void awaitResets(int n) {
            new PollingConditions(timeout: 10).eventually {
                assert resets.get() >= n
            }
        }

        void releaseHeld() {
            Runnable r
            while ((r = held.poll()) != null) {
                r.run()
            }
        }

        @Override
        void close() {
            server.close()
            group.shutdownGracefully()
        }
    }
}
