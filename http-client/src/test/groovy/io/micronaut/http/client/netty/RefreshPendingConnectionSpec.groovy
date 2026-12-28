package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.netty.NettyTlsUtils
import io.micronaut.http.ssl.SslConfiguration
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2MultiplexHandler
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.util.SelfSignedCertificate
import io.netty.util.ReferenceCountUtil
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A connection that is still in its TLS handshake when the client is refreshed was set up with
 * the old TLS configuration. It must not carry any request, including requests that were waiting
 * for it before the refresh.
 */
class RefreshPendingConnectionSpec extends Specification {

    def 'connection pending during refresh carries no request (pool #poolVersion, #protocol)'() {
        given:
        boolean h2 = protocol == ApplicationProtocolNames.HTTP_2
        def certificate = new SelfSignedCertificate()
        def sslBuilder = SslContextBuilder.forServer(certificate.key(), certificate.cert())
        NettyTlsUtils.setupServerBuilder(sslBuilder, new SslConfiguration(), h2 ? io.micronaut.http.HttpVersion.HTTP_2_0 : io.micronaut.http.HttpVersion.HTTP_1_1)
        SslContext serverSslContext = sslBuilder.build()
        EventLoopGroup serverGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        List<Channel> accepted = new CopyOnWriteArrayList<>()
        Queue<String> served = new ConcurrentLinkedQueue<>()
        CompletableFuture<Channel> held = new CompletableFuture<>()
        Channel serverChannel = new ServerBootstrap()
                .group(serverGroup)
                .channel(NioServerSocketChannel)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) throws Exception {
                        int index = accepted.size()
                        accepted.add(ch)
                        if (index == 0) {
                            // hold the TLS handshake of the first connection
                            ch.config().setAutoRead(false)
                            held.complete(ch)
                        } else {
                            setupServerPipeline(ch, index, serverSslContext, served)
                        }
                    }
                })
                .bind("127.0.0.1", 0).sync().channel()
        int port = ((InetSocketAddress) serverChannel.localAddress()).port

        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.alpn-modes'                        : [protocol],
                'micronaut.http.client.pool.version'                      : poolVersion,
                // the request issued after the refresh cannot open a connection of its own
                'micronaut.http.client.pool.max-pending-connections'      : 1,
        ])
        DefaultHttpClient client = (DefaultHttpClient) ctx.createBean(HttpClient, new URL("https://127.0.0.1:$port"))

        when:
        def r1 = Mono.from(client.exchange(HttpRequest.GET('/r1'))).toFuture()
        Channel first = held.get(10, TimeUnit.SECONDS)
        client.refresh()
        def r2 = Mono.from(client.exchange(HttpRequest.GET('/r2'))).toFuture()
        first.eventLoop().submit {
            setupServerPipeline(first, 0, serverSslContext, served)
            first.config().setAutoRead(true)
        }.sync()

        then:
        // both requests are served on new connections. HTTP/1 runs one request at a time, so it
        // needs one or two connections, depending on when the first response arrives. HTTP/2 runs
        // both on one connection
        r1.get(10, TimeUnit.SECONDS).status() == HttpStatus.OK
        r2.get(10, TimeUnit.SECONDS).status() == HttpStatus.OK
        // neither request was sent on the connection that started before the refresh
        served.every { !it.startsWith('0 ') }
        served.collect { it.split(' ')[1] }.sort() == ['/r1', '/r2']
        // and that connection was closed
        first.closeFuture().await(10, TimeUnit.SECONDS)
        // the pool accounting is consistent: no pending connection is left over, and only the
        // new connections are counted
        new PollingConditions(timeout: 10).eventually {
            def counts = poolCounts(client)
            assert counts.pending == 0
            assert counts.http1 + counts.http2 == accepted.size() - 1
            assert h2 ? counts.http2 == 1 : counts.http1 in 1..2
        }
        int acceptedBefore = accepted.size()

        when:
        // the pool still works: a later request reuses one of the new connections
        def r3 = Mono.from(client.exchange(HttpRequest.GET('/r3'))).toFuture()

        then:
        r3.get(10, TimeUnit.SECONDS).status() == HttpStatus.OK
        served.size() == 3
        served.every { !it.startsWith('0 ') }
        accepted.size() == acceptedBefore

        cleanup:
        client?.close()
        ctx?.close()
        serverChannel?.close()?.sync()
        serverGroup?.shutdownGracefully(0, 5, TimeUnit.SECONDS)?.sync()
        ReferenceCountUtil.release(serverSslContext)

        where:
        poolVersion | protocol
        'V4_9'      | ApplicationProtocolNames.HTTP_1_1
        'V4_0'      | ApplicationProtocolNames.HTTP_1_1
        'V4_9'      | ApplicationProtocolNames.HTTP_2
        'V4_0'      | ApplicationProtocolNames.HTTP_2
    }

    private static Map<String, Integer> poolCounts(DefaultHttpClient client) {
        def pools = client.connectionManager.@pools.values()
        assert pools.size() == 1
        def pool = pools.first().pool
        if (pool instanceof Pool49) {
            def stats = pool.@globalStats.get()
            assert pool.@localPools.every { it.localPendingConnections == 0 }
            return [pending: stats.pendingConnectionCount(), http1: stats.http1ConnectionCount(), http2: stats.http2ConnectionCount()]
        } else {
            def pool40 = (Pool40) pool
            return [pending: pool40.@pendingConnectionCount.get(), http1: pool40.@http1Connections.@unsafeItems.length, http2: pool40.@http2Connections.@unsafeItems.length]
        }
    }

    private static void setupServerPipeline(Channel ch, int index, SslContext sslContext, Queue<String> served) {
        ch.pipeline()
                .addLast(sslContext.newHandler(ch.alloc()))
                .addLast(new ApplicationProtocolNegotiationHandler(ApplicationProtocolNames.HTTP_1_1) {
                    @Override
                    protected void configurePipeline(ChannelHandlerContext ctx, String protocol) throws Exception {
                        if (protocol == ApplicationProtocolNames.HTTP_2) {
                            ctx.pipeline()
                                    .addLast(Http2FrameCodecBuilder.forServer().build())
                                    .addLast(new Http2MultiplexHandler(new ChannelInitializer<Http2StreamChannel>() {
                                        @Override
                                        protected void initChannel(Http2StreamChannel stream) throws Exception {
                                            stream.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                                                @Override
                                                void channelRead(ChannelHandlerContext sctx, Object msg) throws Exception {
                                                    if (msg instanceof Http2HeadersFrame) {
                                                        served.add(index + ' ' + msg.headers().path())
                                                        def headers = new DefaultHttp2Headers().status('200')
                                                        sctx.writeAndFlush(new DefaultHttp2HeadersFrame(headers, true))
                                                    }
                                                    ReferenceCountUtil.release(msg)
                                                }
                                            })
                                        }
                                    }))
                        } else {
                            ctx.pipeline()
                                    .addLast(new HttpServerCodec())
                                    .addLast(new HttpObjectAggregator(1024))
                                    .addLast(new SimpleChannelInboundHandler<FullHttpRequest>() {
                                        @Override
                                        protected void channelRead0(ChannelHandlerContext hctx, FullHttpRequest msg) throws Exception {
                                            served.add(index + ' ' + msg.uri())
                                            def response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
                                            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0)
                                            hctx.writeAndFlush(response)
                                        }
                                    })
                        }
                    }
                })
    }
}
