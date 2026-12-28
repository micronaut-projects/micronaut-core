/*
 * Copyright 2017-2022 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.client.netty;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.reflect.InstantiationUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientExceptionUtils;
import io.micronaut.http.client.netty.ssl.ClientSslBuilder;
import io.micronaut.http.client.netty.ssl.NettyClientSslBuilder;
import io.micronaut.http.client.netty.ssl.NettyClientSslFactory;
import io.micronaut.http.netty.NettySslContextBuilder;
import io.micronaut.http.netty.SslContextAutoLoader;
import io.micronaut.http.netty.SslContextHolder;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.CertificateProvider;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.websocket.exceptions.WebSocketSessionException;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.MultithreadEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpClientUpgradeHandler;
import io.netty.handler.codec.http.HttpContentDecompressor;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpScheme;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.websocketx.extensions.compression.WebSocketClientCompressionHandler;
import io.netty.handler.codec.http2.Http2ClientUpgradeCodec;
import io.netty.handler.codec.http2.Http2FrameCodec;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2FrameLogger;
import io.netty.handler.codec.http2.Http2GoAwayFrame;
import io.netty.handler.codec.http2.Http2HeadersFrame;
import io.netty.handler.codec.http2.Http2MultiplexActiveStreamsException;
import io.netty.handler.codec.http2.Http2MultiplexHandler;
import io.netty.handler.codec.http2.Http2PingFrame;
import io.netty.handler.codec.http2.Http2Settings;
import io.netty.handler.codec.http2.Http2SettingsAckFrame;
import io.netty.handler.codec.http2.Http2SettingsFrame;
import io.netty.handler.codec.http2.Http2StreamChannel;
import io.netty.handler.codec.http2.Http2StreamChannelBootstrap;
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec;
import io.netty.handler.codec.http3.Http3;
import io.netty.handler.codec.http3.Http3ClientConnectionHandler;
import io.netty.handler.codec.http3.Http3FrameToHttpObjectCodec;
import io.netty.handler.codec.http3.Http3HeadersFrame;
import io.netty.handler.codec.http3.Http3RequestStreamInitializer;
import io.netty.handler.codec.http3.Http3SettingsFrame;
import io.netty.handler.codec.quic.QuicChannel;
import io.netty.handler.codec.quic.QuicSslContext;
import io.netty.handler.codec.quic.QuicStreamChannel;
import io.netty.handler.codec.quic.QuicStreamType;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import io.netty.handler.pcap.PcapWriteHandler;
import io.netty.handler.proxy.HttpProxyHandler;
import io.netty.handler.proxy.Socks5ProxyHandler;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslHandshakeCompletionEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.timeout.ReadTimeoutException;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.DefaultAddressResolverGroup;
import io.netty.resolver.DefaultNameResolver;
import io.netty.resolver.InetSocketAddressResolver;
import io.netty.resolver.NoopAddressResolverGroup;
import io.netty.resolver.RoundRobinInetAddressResolver;
import io.netty.util.NettyRuntime;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ResourceLeakDetector;
import io.netty.util.ResourceLeakDetectorFactory;
import io.netty.util.ResourceLeakTracker;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import io.netty.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketAddress;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Connection manager for {@link DefaultHttpClient}. This class manages the lifecycle of netty
 * channels (wrapped in {@link PoolHandle}s), including pooling and timeouts.<br>
 * Note: This class is public for use in micronaut-oracle-cloud.
 */
@Internal
public class ConnectionManager {
    final NettyClientCustomizer clientCustomizer;

    private final HttpVersionSelection httpVersion;
    private final Logger log;
    private final Map<NettyHttpClient.RequestKey, PoolHolder> pools = new ConcurrentHashMap<>();
    private final ClientSslBuilder nettyClientSslBuilder;
    private final NettyClientSslFactory sslFactory;
    private final BeanProvider<CertificateProvider> certificateProviders;

    private EventLoopGroup group;
    private final boolean shutdownGroup;

    private final AddressResolverGroup<?> resolverGroup;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ThreadFactory threadFactory;
    private final ChannelFactory<? extends Channel> socketChannelFactory;
    private final ChannelFactory<? extends Channel> udpChannelFactory;
    @Nullable
    private Bootstrap bootstrap;
    @Nullable
    private Bootstrap udpBootstrap;
    private final HttpClientConfiguration configuration;
    private final SslContextAutoLoader sslContextWrapper;
    private final SslContextAutoLoader sslContextWrapperWs;
    /**
     * Lock that guards the lazy initialization of {@link #sslContextWrapperWs}. Without mutual
     * exclusion, concurrent first-time websocket connections can each trigger
     * {@link SslContextAutoLoader#autoLoad()}, and the resulting generation conflict can leave the
     * loader without a context.
     */
    private final Object wsContextLock;
    private boolean wsContextLoaded;
    @Nullable
    private final String informationalServiceId;

    /**
     * Copy constructor used by the test suite to patch this manager.
     *
     * @param from Original connection manager
     */
    ConnectionManager(ConnectionManager from) {
        this.httpVersion = from.httpVersion;
        this.log = from.log;
        this.group = from.group;
        this.shutdownGroup = from.shutdownGroup;
        this.resolverGroup = from.resolverGroup;
        this.threadFactory = from.threadFactory;
        this.socketChannelFactory = from.socketChannelFactory;
        this.udpChannelFactory = from.udpChannelFactory;
        this.bootstrap = from.bootstrap;
        this.udpBootstrap = from.udpBootstrap;
        this.configuration = from.configuration;
        this.clientCustomizer = from.clientCustomizer;
        this.informationalServiceId = from.informationalServiceId;
        this.nettyClientSslBuilder = from.nettyClientSslBuilder;
        this.sslFactory = from.sslFactory;
        this.certificateProviders = from.certificateProviders;
        this.sslContextWrapper = from.sslContextWrapper;
        this.sslContextWrapperWs = from.sslContextWrapperWs;
        this.wsContextLock = from.wsContextLock;
        synchronized (wsContextLock) {
            this.wsContextLoaded = from.wsContextLoaded;
        }
        this.running.set(from.running.get());
    }

    ConnectionManager(
        Logger log,
        HttpClientConfiguration configuration,
        NettyHttpClientBuilder builder) {

        this.httpVersion = builder.explicitHttpVersion == null ? HttpVersionSelection.forClientConfiguration(configuration) : builder.explicitHttpVersion;
        this.log = log;
        this.threadFactory = builder.threadFactory == null ? new DefaultThreadFactory(MultithreadEventLoopGroup.class) : builder.threadFactory;
        this.socketChannelFactory = builder.socketChannelFactory;
        this.udpChannelFactory = builder.udpChannelFactory;
        this.configuration = configuration;
        this.clientCustomizer = builder.clientCustomizer;
        this.informationalServiceId = builder.informationalServiceId;
        this.nettyClientSslBuilder = builder.nettyClientSslBuilder == null ? new NettyClientSslBuilder(new ResourceResolver()) : builder.nettyClientSslBuilder;
        this.sslFactory = builder.sslFactory == null ? new NettyClientSslFactory() : builder.sslFactory;
        this.certificateProviders = builder.certificateProviders == null ? new BeanProvider<>() {
            @Override
            public CertificateProvider get() {
                throw new NoSuchBeanException(CertificateProvider.class);
            }

            @Override
            public boolean isPresent() {
                return false;
            }
        } : builder.certificateProviders;
        this.sslContextWrapper = new ClientContextWrapper(false);
        this.sslContextWrapperWs = new ClientContextWrapper(true);
        this.wsContextLock = new Object();

        if (builder.eventLoopGroup != null) {
            group = builder.eventLoopGroup;
            shutdownGroup = false;
        } else {
            group = createEventLoopGroup(configuration, threadFactory);
            shutdownGroup = true;
        }

        this.resolverGroup = builder.resolverGroup == null ? getResolver(configuration.getDnsResolutionMode()) : builder.resolverGroup;

        refresh();
    }

    final void refresh() {
        if (httpVersion.isHttp3() || configuration.getSslConfiguration().isEnabled()) {
            sslContextWrapper.autoLoad();
        } else {
            sslContextWrapper.clear();
        }
        synchronized (wsContextLock) {
            sslContextWrapperWs.clear();
            wsContextLoaded = false;
        }
        initBootstrap();
        running.set(true);
        for (PoolHolder pool : pools.values()) {
            pool.pool.forEachConnection(c -> ((PoolHolder.ConnectionHolder) c).windDownConnection());
        }
    }

    /**
     * Creates the {@link EventLoopGroup} for this client.
     *
     * @param configuration The configuration
     * @param threadFactory The thread factory
     * @return The group
     */
    private static EventLoopGroup createEventLoopGroup(HttpClientConfiguration configuration, ThreadFactory threadFactory) {
        if (configuration.getThreadFactory().isPresent()) {
            threadFactory = InstantiationUtils.instantiate(configuration.getThreadFactory().get());
        }
        return new MultiThreadIoEventLoopGroup(
            configuration.getNumOfThreads().orElseGet(NettyRuntime::availableProcessors),
            threadFactory,
            NioIoHandler.newFactory()
        );
    }

    /**
     * Allocator for this connection manager. Used by micronaut-oracle-cloud.
     *
     * @return The configured allocator
     */
    public final ByteBufAllocator alloc() {
        return (ByteBufAllocator) Objects.requireNonNull(bootstrap).config().options().getOrDefault(ChannelOption.ALLOCATOR, ByteBufAllocator.DEFAULT);
    }

    /**
     * Returns event loop group.
     *
     * @return the group
     */
    EventLoopGroup getGroup() {
        return group;
    }

    /**
     * For testing.
     *
     * @return Connected channels in all pools
     * @since 4.0.0
     */
    @SuppressWarnings("unused")
    final List<Channel> getChannels() {
        List<Channel> channels = new ArrayList<>();
        for (PoolHolder pool : pools.values()) {
            pool.pool.forEachConnection(c -> channels.add(((PoolHolder.ConnectionHolder) c).channel));
        }
        return channels;
    }

    /**
     * For testing.
     *
     * @return Number of running requests
     * @since 4.0.0
     */
    @SuppressWarnings("unused")
    final int liveRequestCount() {
        AtomicInteger count = new AtomicInteger();
        for (PoolHolder pool : pools.values()) {
            pool.pool.forEachConnection(c -> {
                if (c instanceof PoolHolder.Http1ConnectionHolder holder) {
                    if (holder.hasLiveRequests()) {
                        count.incrementAndGet();
                    }
                } else {
                    count.addAndGet(((PoolHolder.Http2ConnectionHolder) c).liveRequests.get());
                }
            });
        }
        return count.get();
    }

    /**
     * @see DefaultHttpClient#start()
     */
    public final void start() {
        if (running.compareAndSet(false, true)) {
            // only need to start new group if it's managed by us
            if (shutdownGroup) {
                group = createEventLoopGroup(configuration, threadFactory);
                initBootstrap(); // rebuild bootstrap with new group
            }
        }
    }

    private void initBootstrap() {
        Bootstrap newBootstrap = new Bootstrap()
            .channelFactory(socketChannelFactory)
            .option(ChannelOption.SO_KEEPALIVE, true);
        this.bootstrap = newBootstrap;
        if (httpVersion.isHttp3()) {
            this.udpBootstrap = new Bootstrap()
                .channelFactory(udpChannelFactory);
        }

        Optional<Duration> connectTimeout = configuration.getConnectTimeout();
        connectTimeout.ifPresent(duration -> newBootstrap.option(
            ChannelOption.CONNECT_TIMEOUT_MILLIS,
            (int) duration.toMillis()
        ));

        for (Map.Entry<String, Object> entry : configuration.getChannelOptions().entrySet()) {
            Object v = entry.getValue();
            if (v != null) {
                String channelOption = entry.getKey();
                newBootstrap.option(ChannelOption.valueOf(NameUtils.underscoreSeparate(channelOption).toUpperCase(Locale.ENGLISH)), v);
            }
        }

        newBootstrap.resolver(resolverGroup);
    }

    static AddressResolverGroup<? extends SocketAddress> getResolver(HttpClientConfiguration.DnsResolutionMode mode) {
        return switch (mode) {
            case DEFAULT -> DefaultAddressResolverGroup.INSTANCE;
            case NOOP -> NoopAddressResolverGroup.INSTANCE;
            case ROUND_ROBIN -> new AddressResolverGroup<InetSocketAddress>() {
                @Override
                protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
                    return new InetSocketAddressResolver(executor, new RoundRobinInetAddressResolver(executor, new DefaultNameResolver(executor)));
                }
            };
        };
    }

    /**
     * @see DefaultHttpClient#stop()
     */
    public final void shutdown() {
        if (running.compareAndSet(true, false)) {

            for (PoolHolder pool : pools.values()) {
                pool.shutdown();
            }
            pools.clear();
            if (shutdownGroup) {
                Duration shutdownTimeout = configuration.getShutdownTimeout()
                    .orElse(Duration.ofMillis(HttpClientConfiguration.DEFAULT_SHUTDOWN_TIMEOUT_MILLISECONDS));
                Duration shutdownQuietPeriod = configuration.getShutdownQuietPeriod()
                    .orElse(Duration.ofMillis(HttpClientConfiguration.DEFAULT_SHUTDOWN_QUIET_PERIOD_MILLISECONDS));

                Future<?> future = group.shutdownGracefully(
                    shutdownQuietPeriod.toMillis(),
                    shutdownTimeout.toMillis(),
                    TimeUnit.MILLISECONDS
                );
                try {
                    future.await(shutdownTimeout.toMillis());
                } catch (InterruptedException e) {
                    // ignore
                    Thread.currentThread().interrupt();
                }
            }
            sslContextWrapper.clear();
            synchronized (wsContextLock) {
                sslContextWrapperWs.clear();
                wsContextLoaded = false;
            }
            resolverGroup.close();
        }
    }

    /**
     * @see DefaultHttpClient#isRunning()
     *
     * @return Whether this connection manager is still running and can serve requests
     */
    public final boolean isRunning() {
        return running.get() && !group.isShutdown();
    }

    /**
     * Use the bootstrap to connect to the given host. Also does some proxy setup. This method is
     * not final: The test suite overrides it to return embedded channels instead.
     *
     * @param requestKey         The host to connect to
     * @param channelInitializer The initializer to use
     * @param eventLoop          Event loop this connection should be created on
     * @return Future that terminates when the TCP connection is established.
     */
    ChannelFuture doConnect(NettyHttpClient.RequestKey requestKey, CustomizerAwareInitializer channelInitializer, EventLoopGroup eventLoop) {
        String host = requestKey.getHost();
        int port = requestKey.getPort();
        Bootstrap localBootstrap = Objects.requireNonNull(bootstrap).clone();
        Proxy proxy = configuration.resolveProxy(requestKey.isSecure(), host, port);
        if (proxy.type() != Proxy.Type.DIRECT) {
            localBootstrap.resolver(NoopAddressResolverGroup.INSTANCE);
        }
        localBootstrap.handler(channelInitializer)
            .remoteAddress(host, port)
            .group(eventLoop);
        channelInitializer.bootstrappedCustomizer = clientCustomizer.specializeForBootstrap(localBootstrap);
        return localBootstrap.connect();
    }

    /**
     * Builds an {@link SslContext} for the given URI if necessary.
     *
     * @return The {@link SslContext} instance
     */
    @Nullable
    private SslContext buildSslContext(NettyHttpClient.RequestKey requestKey) {
        final SslContext sslCtx;
        if (requestKey.isSecure()) {
            SslContextHolder holder = sslContextWrapper.takeRetained();
            sslCtx = holder == null ? null : holder.sslContext();
            //Allow https requests to be sent if SSL is disabled but a proxy is present
            if (sslCtx == null && configuration.getProxyAddress().isEmpty()) {
                throw decorate(new HttpClientException("Cannot send HTTPS request. SSL is disabled"));
            }
        } else {
            sslCtx = null;
        }
        return sslCtx;
    }

    /**
     * Get a connection for non-websocket http client methods.
     *
     * @param requestKey The remote to connect to
     * @param blockHint  Optional information about what threads are blocked for this connection
     *                   request
     * @return A mono that will complete once the channel is ready for transmission
     */
    public final ExecutionFlow<PoolHandle> connect(NettyHttpClient.RequestKey requestKey, @Nullable BlockHint blockHint) {
        return connect(requestKey, blockHint, null);
    }

    /**
     * Get a connection for non-websocket http client methods.
     *
     * @param requestKey         The remote to connect to
     * @param blockHint          Optional information about what threads are blocked for this
     *                           connection request
     * @param preferredScheduler Reference to set to the preferred scheduler (for timeouts) as soon
     *                           as it becomes available
     * @return A mono that will complete once the channel is ready for transmission
     */
    public final ExecutionFlow<PoolHandle> connect(NettyHttpClient.RequestKey requestKey, @Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler) {
        if (!running.get()) {
            // a request that raced shutdown() must not create a pool that is never shut down
            return ExecutionFlow.error(clientClosedException());
        }
        PoolHolder holder = pools.computeIfAbsent(requestKey, rk -> createPool(rk, group));
        if (!running.get()) {
            // shutdown() ran after the check above and may have missed this pool
            pools.remove(requestKey, holder);
            holder.shutdown();
            return ExecutionFlow.error(clientClosedException());
        }
        return holder.acquire(blockHint, preferredScheduler);
    }

    /**
     * @return The failure for a request that waits for a connection when the client closes
     */
    private HttpClientException clientClosedException() {
        return decorate(new HttpClientException("The HTTP client is closed"));
    }

    /**
     * Builds an {@link SslContext} for the given WebSocket URI if necessary.
     *
     * @return The {@link SslContext} instance
     */
    @Nullable
    private SslContext buildWebsocketSslContext(NettyHttpClient.RequestKey requestKey) {
        if (requestKey.isSecure()) {
            if (configuration.getSslConfiguration().isEnabled()) {
                SslContextHolder holder;
                synchronized (wsContextLock) {
                    if (!wsContextLoaded) {
                        sslContextWrapperWs.autoLoad();
                        wsContextLoaded = true;
                    }
                    holder = sslContextWrapperWs.takeRetained();
                }
                SslContext sslCtx = holder == null ? null : holder.sslContext();
                // Allow wss requests to be sent without an SslHandler if a proxy is present
                if (sslCtx == null && configuration.getProxyAddress().isEmpty()) {
                    throw decorate(new HttpClientException("Cannot send WSS request. SSL context is unavailable"));
                }
                return sslCtx;
            } else if (configuration.getProxyAddress().isEmpty()) {
                throw decorate(new HttpClientException("Cannot send WSS request. SSL is disabled"));
            }
        }
        return null;
    }

    /**
     * Describe a failure for an error message. Falls back to the exception type when the exception
     * carries no message.
     *
     * @param e The failure
     * @return The description
     */
    private static String describe(Throwable e) {
        String message = e.getMessage();
        return message == null ? e.toString() : message;
    }

    /**
     * Connect to a remote websocket. The given {@link ChannelHandler} is added to the pipeline
     * when the handshakes complete.
     *
     * @param requestKey The remote to connect to
     * @param handler The websocket message handler
     * @return A mono that will complete when the handshakes complete
     */
    final Mono<?> connectForWebsocket(NettyHttpClient.RequestKey requestKey, ChannelHandler handler) {
        Sinks.Empty<Object> initial = new CancellableMonoSink<>(null);

        ChannelFuture connectFuture = doConnect(requestKey, new CustomizerAwareInitializer() {
            @Override
            protected void initChannel(Channel ch) {
                addLogHandler(ch);

                try {
                    SslContext sslContext = buildWebsocketSslContext(requestKey);
                    if (sslContext != null) {
                        try {
                            ch.pipeline().addLast(configureSslHandler(sslContext.newHandler(ch.alloc(), requestKey.getHost(), requestKey.getPort())));
                        } finally {
                            ReferenceCountUtil.release(sslContext);
                        }
                    }
                } catch (Throwable e) {
                    // report the failure instead of letting the channel close with a generic error
                    initial.tryEmitError(new WebSocketSessionException("Error opening WebSocket client session: " + describe(e), e));
                    ch.close();
                    return;
                }

                ch.pipeline()
                    .addLast(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, new HttpClientCodec(
                        configuration.getMaxInitialLineLength(),
                        configuration.getMaxHeaderSize(),
                        configuration.getMaxChunkSize()))
                    .addLast(ChannelPipelineCustomizer.HANDLER_HTTP_AGGREGATOR, new HttpObjectAggregator(configuration.getMaxContentLength()));

                Optional<Duration> readIdleTime = configuration.getReadIdleTimeout();
                if (readIdleTime.isPresent()) {
                    Duration duration = readIdleTime.get();
                    if (!duration.isNegative()) {
                        ch.pipeline()
                            .addLast(ChannelPipelineCustomizer.HANDLER_IDLE_STATE, new IdleStateHandler(duration.toMillis(), duration.toMillis(), duration.toMillis(), TimeUnit.MILLISECONDS));
                    }
                }

                try {
                    if (configuration.getWebSocketCompressionConfiguration() != null && configuration.getWebSocketCompressionConfiguration().isEnabled()) {
                        ch.pipeline().addLast(WebSocketClientCompressionHandler.INSTANCE);
                    }
                    ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_MICRONAUT_WEBSOCKET_CLIENT, handler);
                    Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION).onInitialPipelineBuilt();
                    if (initial.tryEmitEmpty().isSuccess()) {
                        return;
                    }
                } catch (Throwable e) {
                    initial.tryEmitError(new WebSocketSessionException("Error opening WebSocket client session: " + describe(e), e));
                }
                // failed
                ch.close();
            }
        }, group);
        withPropagation(connectFuture, future -> {
            if (!future.isSuccess()) {
                initial.tryEmitError(future.cause());
            }
        });

        return initial.asMono();
    }

    private void configureProxy(ChannelPipeline pipeline, boolean secure, String host, int port) {
        Proxy proxy = configuration.resolveProxy(secure, host, port);
        if (Proxy.NO_PROXY.equals(proxy)) {
            return;
        }
        Proxy.Type proxyType = proxy.type();
        SocketAddress proxyAddress = proxy.address();
        String username = configuration.getProxyUsername().orElse(null);
        String password = configuration.getProxyPassword().orElse(null);

        if (proxyAddress instanceof InetSocketAddress isa) {
            if (isa.isUnresolved()) {
                proxyAddress = new InetSocketAddress(isa.getHostString(), isa.getPort());
            }
        }

        if (StringUtils.isNotEmpty(username) && StringUtils.isNotEmpty(password)) {
            switch (proxyType) {
                case HTTP:
                    pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_PROXY, new HttpProxyHandler(proxyAddress, username, password));
                    break;
                case SOCKS:
                    pipeline.addLast(ChannelPipelineCustomizer.HANDLER_SOCKS_5_PROXY, new Socks5ProxyHandler(proxyAddress, username, password));
                    break;
                default:
                    // no-op
            }
        } else {
            switch (proxyType) {
                case HTTP:
                    pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_PROXY, new HttpProxyHandler(proxyAddress));
                    break;
                case SOCKS:
                    pipeline.addLast(ChannelPipelineCustomizer.HANDLER_SOCKS_5_PROXY, new Socks5ProxyHandler(proxyAddress));
                    break;
                default:
                    // no-op
            }
        }
    }

    final <V, C extends Future<V>> void withPropagation(Future<? extends V> channelFuture, GenericFutureListener<C> listener) {
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        channelFuture.addListener(f -> {
            if (propagatedContext.isBound()) {
                //noinspection unchecked
                listener.operationComplete((C) f);
            } else {
                propagatedContext.propagateCall(() -> {
                    //noinspection unchecked
                    listener.operationComplete((C) f);
                    return null;
                });
            }
        });
    }

    private Http2FrameCodec makeFrameCodec() {
        Http2Settings defaultSettings = Http2Settings.defaultSettings();
        // we don't handle pushed streams. Http2MultiplexHandler does not create a channel for them
        // and never releases their frames
        defaultSettings.pushEnabled(false);

        HttpClientConfiguration.Http2ClientConfiguration http2Configuration = configuration.getHttp2Configuration();
        defaultSettings.maxHeaderListSize(http2Configuration == null
            ? HttpClientConfiguration.Http2ClientConfiguration.DEFAULT_MAX_HEADER_LIST_SIZE
            : http2Configuration.getMaxHeaderListSize());

        Http2FrameCodecBuilder builder = Http2FrameCodecBuilder.forClient()
            .initialSettings(defaultSettings);

        configuration.getLogLevel().ifPresent(logLevel -> {
            try {
                final LogLevel nettyLevel =
                    LogLevel.valueOf(logLevel.name());
                builder.frameLogger(new Http2FrameLogger(nettyLevel, NettyHttpClient.class));
            } catch (IllegalArgumentException e) {
                throw decorate(new HttpClientException("Unsupported log level: " + logLevel));
            }
        });
        Http2FrameCodec frameCodec = builder.build();
        // netty only enforces the setting once the server acknowledges it, don't rely on that
        frameCodec.connection().local().allowPushTo(false);
        return frameCodec;
    }

    private SslHandler configureSslHandler(SslHandler sslHandler) {
        sslHandler.setHandshakeTimeoutMillis(configuration.getSslConfiguration().getHandshakeTimeout().toMillis());
        SSLEngine engine = sslHandler.engine();
        SSLParameters params = engine.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        engine.setSSLParameters(params);
        return sslHandler;
    }

    /**
     * Initializer for HTTP1.1, called either in plaintext mode, or after ALPN in TLS.
     *
     * @param ch The plaintext channel
     */
    private void initHttp1(Channel ch) {
        addLogHandler(ch);

        ChannelPipeline pipeline = ch.pipeline();
        pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, new HttpClientCodec(
            configuration.getMaxInitialLineLength(),
            configuration.getMaxHeaderSize(),
            configuration.getMaxChunkSize()));
        if (configuration.isDecompressionEnabled()) {
            pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_DECODER, new HttpContentDecompressor());
        }
    }

    private void addLogHandler(Channel ch) {
        configuration.getLogLevel().ifPresent(logLevel -> {
            try {
                final LogLevel nettyLevel =
                    LogLevel.valueOf(logLevel.name());
                ch.pipeline().addLast(new LoggingHandler(NettyHttpClient.class, nettyLevel));
            } catch (IllegalArgumentException e) {
                throw decorate(new HttpClientException("Unsupported log level: " + logLevel));
            }
        });
    }

    private void insertPcapLoggingHandlerLazy(Channel ch, String qualifier) {
        if (configuration.getPcapLoggingPathPattern() == null) {
            return;
        }

        if (ch.isActive()) {
            ChannelHandler actual = createPcapLoggingHandler(ch, qualifier);
            ch.pipeline().addLast("pcap-" + qualifier, actual);
        } else {
            ch.pipeline().addLast(new ActivityHandler() {
                @Override
                public void channelActive0(ChannelHandlerContext ctx) throws Exception {
                    ChannelHandler actual = createPcapLoggingHandler(ch, qualifier);
                    ctx.pipeline().addBefore(ctx.name(), "pcap-" + qualifier, actual);
                    ctx.pipeline().remove(ctx.name());
                }
            });
        }
    }

    @Nullable
    private ChannelHandler createPcapLoggingHandler(Channel ch, String qualifier) {
        String pattern = configuration.getPcapLoggingPathPattern();
        if (pattern == null) {
            return null;
        }

        String path = pattern;
        path = path.replace("{qualifier}", qualifier);
        if (ch.localAddress() != null) {
            path = path.replace("{localAddress}", resolveIfNecessary(ch.localAddress()));
        }
        if (ch.remoteAddress() != null) {
            path = path.replace("{remoteAddress}", resolveIfNecessary(ch.remoteAddress()));
        }
        if (udpBootstrap != null && ch instanceof QuicStreamChannel qsc) {
            path = path.replace("{localAddress}", resolveIfNecessary(qsc.parent().localSocketAddress()));
            path = path.replace("{remoteAddress}", resolveIfNecessary(qsc.parent().remoteSocketAddress()));
        }
        path = path.replace("{random}", Long.toHexString(ThreadLocalRandom.current().nextLong()));
        path = path.replace("{timestamp}", Instant.now().toString());

        path = path.replace(':', '_'); // for windows

        log.warn("Logging *full* request data, as configured. This will contain sensitive information! Path: '{}'", path);

        try {
            PcapWriteHandler.Builder builder = PcapWriteHandler.builder();

            if (udpBootstrap != null && ch instanceof QuicStreamChannel qsc) {
                builder.forceTcpChannel((InetSocketAddress) qsc.parent().localSocketAddress(), (InetSocketAddress) qsc.parent().remoteSocketAddress(), true);
            }

            return builder.build(new FileOutputStream(path));
        } catch (FileNotFoundException e) {
            log.warn("Failed to create target pcap at '{}', not logging.", path, e);
            return null;
        }
    }

    /**
     * Force resolution of the given address, and then transform it to string. This prevents any potential user data
     * appearing in the file path
     */
    private String resolveIfNecessary(SocketAddress address) {
        if (address instanceof InetSocketAddress socketAddress) {
            if (socketAddress.isUnresolved()) {
                // try resolution
                socketAddress = new InetSocketAddress(socketAddress.getHostString(), socketAddress.getPort());
                if (socketAddress.isUnresolved()) {
                    // resolution failed, bail
                    return "unresolved";
                }
            }
            return socketAddress.getAddress().getHostAddress() + ':' + socketAddress.getPort();
        }
        String s = address.toString();
        if (s.contains("/")) {
            return "weird";
        }
        return s;
    }

    /**
     * Initializer for HTTP2 multiplexing, called either in h2c mode, or after ALPN in TLS. The
     * channel should already contain a {@link #makeFrameCodec() frame codec} that does the HTTP2
     * parsing, this method adds the handlers that do multiplexing, error handling, etc.
     *
     * @param pool The pool to add the connection to once the handshake is done
     * @param ch The plaintext channel
     * @param connectionCustomizer Customizer for the connection
     */
    private void initHttp2(PoolHolder pool, Channel ch, NettyClientCustomizer connectionCustomizer, boolean priorKnowledge) {
        Http2MultiplexHandler multiplexHandler = new Http2MultiplexHandler(new ChannelInitializer<Http2StreamChannel>() {
            @Override
            protected void initChannel(Http2StreamChannel ch) throws Exception {
                log.warn("Server opened HTTP2 stream {}, closing immediately", ch.stream().id());
                ch.close();
            }
        }, new ChannelInitializer<Http2StreamChannel>() {
            @Override
            protected void initChannel(Http2StreamChannel ch) throws Exception {
                // discard any response data for the upgrade request
                ch.close();
            }
        });
        PoolHolder.Http2ConnectionHolder connectionHolder = pool.new Http2ConnectionHolder(ch, connectionCustomizer);
        ch.pipeline().addLast(multiplexHandler);
        if (priorKnowledge) {
            ch.pipeline().addLast(new ActivityHandler() {
                @Override
                public void channelActive0(ChannelHandlerContext ctx) {
                    connectionHolder.init();
                    ctx.pipeline().remove(ctx.name());
                }
            });
        } else {
            // the connection only joins the pool once the server sends its SETTINGS frame. Until
            // then, none of the connection timeouts apply.
            InitialConnectionErrorHandler.startSetupDeadline(ch, setupTimeout());
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_SETTINGS, new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    if (msg instanceof Http2SettingsFrame) {
                        ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_HTTP2_SETTINGS);
                        connectionHolder.init();
                        return;
                    } else {
                        log.warn("Premature frame: {}", msg.getClass());
                    }

                    super.channelRead(ctx, msg);
                }
            });
        }
        // stream frames should be handled by the multiplexer
        ch.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
                ctx.read();
            }

            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                if (msg instanceof Http2SettingsAckFrame || msg instanceof Http2PingFrame) {
                    // this is fine
                    return;
                }
                if (msg instanceof Http2GoAwayFrame goAway) {
                    connectionHolder.windDownConnection();
                    if (log.isDebugEnabled()) {
                        // include the debug content, but at most 64 bytes for safety
                        byte[] debug = new byte[Math.min(64, goAway.content().readableBytes())];
                        goAway.content().readBytes(debug);
                        log.debug("Server sent GOAWAY frame. errorCode={} base64(content)={}", goAway.errorCode(), Base64.getEncoder().encodeToString(debug));
                    }
                    goAway.release();
                    return;
                }

                log.warn("Unexpected message on HTTP2 connection channel: {}", msg);
                ReferenceCountUtil.release(msg);
                ctx.read();
            }
        });
    }

    /**
     * Maximum time between the end of the transport handshake and the end of the HTTP/2 or HTTP/3
     * setup (the server's SETTINGS frame) of a new connection. This is the read timeout, or the
     * connect timeout if the read timeout is disabled.
     *
     * @return The timeout, or {@code null} if both are disabled
     */
    private @Nullable Duration setupTimeout() {
        return configuration.getReadTimeout().filter(ConnectionManager::isPositive)
            .or(() -> configuration.getConnectTimeout().filter(ConnectionManager::isPositive))
            .orElse(null);
    }

    private static boolean isPositive(Duration duration) {
        return !duration.isNegative() && !duration.isZero();
    }

    private <E extends HttpClientException> E decorate(E exc) {
        return HttpClientExceptionUtils.populateServiceId(exc, informationalServiceId, configuration);
    }

    /**
     * Create a new connection pool. Overridden by tests.
     *
     * @param requestKey The request key (host + port)
     * @param group
     * @return The pool
     */
    PoolHolder createPool(NettyHttpClient.RequestKey requestKey, Iterable<? extends EventExecutor> group) {
        return new PoolHolder(requestKey, group);
    }

    abstract static class CustomizerAwareInitializer extends ChannelInitializer<Channel> {
        @Nullable
        NettyClientCustomizer bootstrappedCustomizer;
        /**
         * When the connection attempt started, for {@link InitialConnectionErrorHandler}.
         */
        long startTime;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            // before initChannel, so that any failure sees it
            InitialConnectionErrorHandler.setStartTime(ctx.channel(), startTime);
            super.handlerAdded(ctx);
        }
    }

    /**
     * Initializer for TLS channels. After ALPN we will proceed either with
     * {@link #initHttp1(Channel)} or {@link #initHttp2}.
     */
    private final class AdaptiveAlpnChannelInitializer extends CustomizerAwareInitializer {
        private final PoolHolder pool;

        private final Supplier<@Nullable SslContext> sslContext;
        private final String host;
        private final int port;

        AdaptiveAlpnChannelInitializer(PoolHolder pool,
                                       Supplier<@Nullable SslContext> sslContext,
                                       String host,
                                       int port) {
            this.pool = pool;
            this.sslContext = sslContext;
            this.host = host;
            this.port = port;
        }

        /**
         * @param ch The channel
         */
        @Override
        protected void initChannel(Channel ch) {
            NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            configureProxy(ch.pipeline(), true, host, port);

            SslContext sslContext = this.sslContext.get();
            if (sslContext != null) {
                try {
                    ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_SSL, configureSslHandler(sslContext.newHandler(ch.alloc(), host, port)));
                } finally {
                    ReferenceCountUtil.release(sslContext);
                }
            }

            insertPcapLoggingHandlerLazy(ch, "tls-unwrapped");

            ch.pipeline()
                .addLast(
                    ChannelPipelineCustomizer.HANDLER_HTTP2_PROTOCOL_NEGOTIATOR,
                    // if the server doesn't do ALPN, fall back to HTTP 1
                    new ApplicationProtocolNegotiationHandler(ApplicationProtocolNames.HTTP_1_1) {
                        @Override
                        protected void configurePipeline(ChannelHandlerContext ctx, String protocol) {
                            if (ApplicationProtocolNames.HTTP_2.equals(protocol)) {
                                ctx.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, makeFrameCodec());
                                Channel ch1 = ctx.channel();
                                initHttp2(pool, ch1, channelCustomizer, false);
                            } else if (ApplicationProtocolNames.HTTP_1_1.equals(protocol)) {
                                initHttp1(ctx.channel());
                                pool.new Http1ConnectionHolder(ch, channelCustomizer).init(false);
                            } else {
                                ctx.close();
                                throw decorate(new HttpClientException("Unknown Protocol: " + protocol));
                            }
                        }

                        @Override
                        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
                            if (evt instanceof SslHandshakeCompletionEvent event) {
                                if (!event.isSuccess()) {
                                    InitialConnectionErrorHandler.setFailureCause(ctx.channel(), event.cause());
                                }
                            }
                            super.userEventTriggered(ctx, evt);
                        }

                        @Override
                        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
                            // let the HANDLER_INITIAL_ERROR handle the failure
                            if (cause instanceof DecoderException && cause.getCause() instanceof SSLException) {
                                // unwrap DecoderException
                                cause = cause.getCause();
                            }
                            ctx.fireExceptionCaught(cause);
                        }
                    })
                .addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, pool.initialErrorHandler);

            channelCustomizer.onInitialPipelineBuilt();
        }
    }

    /**
     * Initializer for H2C connections. Will proceed with
     * {@link #initHttp2} when the upgrade is done.
     */
    private final class Http2UpgradeInitializer extends CustomizerAwareInitializer {
        private final PoolHolder pool;

        Http2UpgradeInitializer(PoolHolder pool) {
            this.pool = pool;
        }

        @Override
        protected void initChannel(Channel ch) throws Exception {
            NettyClientCustomizer connectionCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            Http2FrameCodec frameCodec = makeFrameCodec();

            HttpClientCodec sourceCodec = new HttpClientCodec(
                configuration.getMaxInitialLineLength(),
                configuration.getMaxHeaderSize(),
                configuration.getMaxChunkSize());
            Http2ClientUpgradeCodec upgradeCodec = new Http2ClientUpgradeCodec(frameCodec,
                new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) throws Exception {
                        ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, frameCodec);
                        initHttp2(pool, ch, connectionCustomizer, false);
                    }
                });
            HttpClientUpgradeHandler upgradeHandler = new HttpClientUpgradeHandler(sourceCodec, upgradeCodec, 65536);

            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, sourceCodec);
            ch.pipeline().addLast(upgradeHandler);

            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_UPGRADE_REQUEST, new ActivityHandler() {
                @Override
                public void channelActive0(ChannelHandlerContext ctx) throws Exception {
                    DefaultFullHttpRequest upgradeRequest =
                        new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/", Unpooled.EMPTY_BUFFER);

                    // Set HOST header as the remote peer may require it.
                    upgradeRequest.headers().set(HttpHeaderNames.HOST, pool.requestKey.getHost() + ':' + pool.requestKey.getPort());
                    ctx.writeAndFlush(upgradeRequest);
                    InitialConnectionErrorHandler.startSetupDeadline(ctx.channel(), setupTimeout());
                    ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_HTTP2_UPGRADE_REQUEST);
                    // read the upgrade response
                    ctx.read();
                }
            });
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, pool.initialErrorHandler);

            connectionCustomizer.onInitialPipelineBuilt();
        }
    }


    /**
     * Initializer for H2C prior-knowledge connections. Will proceed with
     * {@link #initHttp2} immediately.
     */
    private final class Http2PriorKnowledgeInitializer extends CustomizerAwareInitializer {
        private final PoolHolder pool;

        Http2PriorKnowledgeInitializer(PoolHolder pool) {
            this.pool = pool;
        }

        @Override
        protected void initChannel(Channel ch) throws Exception {
            NettyClientCustomizer connectionCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            configureProxy(ch.pipeline(), false, pool.requestKey.getHost(), pool.requestKey.getPort());
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, makeFrameCodec());
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, pool.initialErrorHandler);
            initHttp2(pool, ch, connectionCustomizer, true);

            connectionCustomizer.onInitialPipelineBuilt();
        }
    }

    private final class Http3ChannelInitializer extends ChannelOutboundHandlerAdapter {
        private final PoolHolder pool;

        private final String host;
        private final int port;
        private final long startTime;

        @Nullable
        private NettyClientCustomizer bootstrappedCustomizer;

        Http3ChannelInitializer(PoolHolder pool, String host, int port, long startTime) {
            this.pool = pool;
            this.host = host;
            this.port = port;
            this.startTime = startTime;
        }

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            InitialConnectionErrorHandler.setStartTime(ctx.channel(), startTime);
            super.handlerAdded(ctx);
        }

        // delay channel initialization until bind is complete. This is required so that we can see
        // the local address
        @Override
        public void bind(ChannelHandlerContext ctx, SocketAddress localAddress, ChannelPromise promise) throws Exception {
            ChannelPromise downstreamPromise = ctx.newPromise();
            super.bind(ctx, localAddress, downstreamPromise);
            downstreamPromise.addListener(future -> {
                if (future.isSuccess()) {
                    try {
                        initChannel(promise.channel());
                        ctx.pipeline().remove(this);
                        promise.setSuccess();
                    } catch (Exception e) {
                        promise.setFailure(e);
                    }
                } else {
                    promise.setFailure(future.cause());
                }
            });
        }

        private void initChannel(Channel ch) throws ClosedChannelException {
            NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            QuicSslContext quicSslContext = Objects.requireNonNull(sslContextWrapper.takeRetained()).quicSslContext();
            try {
                ch.pipeline()
                    .addLast(Http3.newQuicClientCodecBuilder()
                        .sslEngineProvider(c -> quicSslContext.newEngine(c.alloc(), host, port))
                        .initialMaxData(10000000)
                        .initialMaxStreamDataBidirectionalLocal(1000000)
                        .build())
                    .addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, pool.initialErrorHandler);
            } finally {
                ReferenceCountUtil.release(quicSslContext);
            }
            if (!ch.isOpen()) {
                // closed by the initialErrorHandler, because the client shut down
                throw new ClosedChannelException();
            }
            // the connection only joins the pool once the server sends its SETTINGS frame
            InitialConnectionErrorHandler.startSetupDeadline(ch, setupTimeout());

            channelCustomizer.onInitialPipelineBuilt();

            QuicChannel.newBootstrap(ch)
                .handler(new ChannelInboundHandlerAdapter() {
                    @Override
                    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
                        QuicChannel quicChannel = (QuicChannel) ctx.channel();
                        ctx.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, new Http3ClientConnectionHandler(
                            // control stream handler
                            new ChannelInboundHandlerAdapter() {
                                @Override
                                public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                                    if (msg instanceof Http3SettingsFrame) {
                                        pool.new Http3ConnectionHolder(ch, quicChannel, channelCustomizer).init();
                                    }
                                    super.channelRead(ctx, msg);
                                }

                                @Override
                                public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
                                    if (ch.pipeline().get(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR) == null) {
                                        // the connection is established already
                                        super.exceptionCaught(ctx, cause);
                                        return;
                                    }
                                    InitialConnectionErrorHandler.setFailureCause(ch, cause);
                                    ch.close();
                                }
                            },
                            null,
                            null,
                            null,
                            false
                        ));
                        ctx.pipeline().remove(this);
                    }
                })
                .remoteAddress(new InetSocketAddress(this.host, this.port))
                .localAddress(ch.localAddress())
                .connect()
                .addListener((GenericFutureListener<Future<QuicChannel>>) future -> {
                    // the datagram channel only serves this QUIC connection. Before the settings
                    // frame arrives there is no Http3ConnectionHolder to close it, so tie it to
                    // the QUIC channel here. While HANDLER_INITIAL_ERROR is still in the
                    // pipeline, closing the datagram channel also reports the failure to the pool
                    if (future.isSuccess()) {
                        future.getNow().closeFuture().addListener(f -> ch.close());
                    } else {
                        InitialConnectionErrorHandler.setFailureCause(ch, future.cause());
                        ch.close();
                    }
                });
        }
    }

    /**
     * Handle for a pooled connection. One pool handle generally corresponds to one request, and
     * once the request and response are done, the handle is {@link #release() released} and a new
     * request can claim the same connection.
     */
    public abstract static class PoolHandle {
        private static final Supplier<ResourceLeakDetector<PoolHandle>> LEAK_DETECTOR = SupplierUtil.memoized(() ->
            ResourceLeakDetectorFactory.instance().newResourceLeakDetector(PoolHandle.class));

        final boolean http2;
        final Channel channel;

        boolean released = false;

        private final ResourceLeakTracker<PoolHandle> tracker = LEAK_DETECTOR.get().track(this);

        private PoolHandle(boolean http2, Channel channel) {
            this.http2 = http2;
            this.channel = channel;
        }

        public final Channel channel() {
            return channel;
        }

        public final boolean http2() {
            return http2;
        }

        /**
         * Prevent this connection from being reused, e.g. because garbage was written because of
         * an error.
         */
        public abstract void taint();

        /**
         * Close this connection or release it back to the pool.
         */
        public void release() {
            if (released) {
                throw new IllegalStateException("Already released");
            }
            released = true;
            if (tracker != null) {
                tracker.close(this);
            }
        }

        /**
         * Whether this connection may be returned to a connection pool (i.e. should be kept
         * keepalive).
         *
         * @return Whether this connection may be reused
         */
        public abstract boolean canReturn();

        /**
         * Notify any {@link NettyClientCustomizer} that the request pipeline has been built.
         */
        public abstract void notifyRequestPipelineBuilt();

        public final void touch() {
            if (tracker != null) {
                tracker.record();
            }
        }
    }

    /**
     * This class represents one pool, and matches to exactly one
     * {@link NettyHttpClient.RequestKey} (i.e. host, port and
     * protocol are the same for one pool).
     * <p>
     * The superclass {@link Pool49} handles pool size management, this class just implements
     * the HTTP parts.
     */
    final class PoolHolder implements Pool.Listener {
        final Pool pool;

        private final NettyHttpClient.RequestKey requestKey;

        /**
         * Connections that are still in the handshake phase, i.e. that have
         * {@link #initialErrorHandler} in their pipeline. The pool does not know about them yet.
         */
        private final Set<Channel> pendingChannels = ConcurrentHashMap.newKeySet();
        /**
         * Set by {@link #shutdown()}. No new connections are opened after that.
         */
        private volatile boolean closed = false;

        /**
         * {@link ChannelHandler} that is added to a connection to report failures during
         * handshakes. It's removed once the connection is established and processes requests.
         */
        private final InitialConnectionErrorHandler initialErrorHandler = new InitialConnectionErrorHandler() {
            @Override
            public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
                super.handlerAdded(ctx);
                pendingChannels.add(ctx.channel());
                if (closed) {
                    // raced with shutdown
                    ctx.close();
                }
            }

            @Override
            public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
                super.handlerRemoved(ctx);
                pendingChannels.remove(ctx.channel());
            }

            @Override
            protected void onNewConnectionFailure(EventLoop eventLoop, long startTime, @Nullable Throwable cause) throws Exception {
                pool.onNewConnectionFailure(eventLoop, startTime, cause);
            }
        };

        PoolHolder(NettyHttpClient.RequestKey requestKey, Iterable<? extends EventExecutor> group) {
            this.requestKey = requestKey;
            this.pool = switch (configuration.getConnectionPoolConfiguration().getVersion()) {
                case V4_0 -> new Pool40(this, log, configuration.getConnectionPoolConfiguration(), (EventLoopGroup) group);
                case V4_9 -> new Pool49(this, log, configuration.getConnectionPoolConfiguration(), group);
            };
        }

        ExecutionFlow<PoolHandle> acquire(@Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler) {
            Pool.PendingRequest sink = pool.createPendingRequest(blockHint);
            sink.dispatch();
            ImperativeExecutionFlow<PoolHandle> completed = sink.flow().tryComplete();
            if (completed != null && completed.getError() != null) {
                // failed already, maybe because the event loop has terminated. That loop must not be
                // used for timeouts
                return completed;
            }
            if (preferredScheduler != null) {
                EventExecutor destPool = sink.likelyEventLoop();
                if (destPool != null) {
                    preferredScheduler.set(destPool);
                }
            }
            Optional<Duration> acquireTimeout = configuration.getConnectionPoolConfiguration().getAcquireTimeout();
            //noinspection OptionalIsPresent
            if (acquireTimeout.isPresent()) {
                return sink.flow().timeout(acquireTimeout.get(), group, (v, e) -> {
                    if (v != null) {
                        v.release();
                    }
                });
            } else {
                return sink.flow();
            }
        }

        @Override
        public Throwable wrapError(@Nullable Throwable error) {
            if (closed) {
                // the error is just a consequence, e.g. a ClosedChannelException
                return clientClosedException();
            }
            HttpClientException wrapped;
            if (error == null) {
                // no failure observed, but channel closed
                wrapped = new HttpClientException("Unknown connect error");
            } else {
                wrapped = new HttpClientException("Connect Error: " + error.getMessage(), error);
            }
            return wrapped;
        }

        @Override
        public void openNewConnection(EventLoop eventLoop) {
            if (closed) {
                // the pool reserved this connection before it shut down, and undoes the reservation
                throw clientClosedException();
            }
            long startTime = System.nanoTime();
            ChannelFuture channelFuture = openConnectionFuture(eventLoop, startTime);
            withPropagation(channelFuture, future -> {
                if (!future.isSuccess()) {
                    Channel channel = channelFuture.channel();
                    if (InitialConnectionErrorHandler.endSetup(channel)) {
                        pool.onNewConnectionFailure(eventLoop, startTime, InitialConnectionErrorHandler.getFailureCause(channel, future.cause()));
                    }
                }
            });
        }

        private ChannelFuture openConnectionFuture(EventLoop eventLoop, long startTime) {
            CustomizerAwareInitializer initializer;
            if (requestKey.isSecure()) {
                if (httpVersion.isHttp3()) {
                    Http3ChannelInitializer channelInitializer = new Http3ChannelInitializer(this, requestKey.getHost(), requestKey.getPort(), startTime);
                    Bootstrap localBootstrap = Objects.requireNonNull(udpBootstrap).clone()
                        .handler(channelInitializer)
                        .localAddress(0)
                        .group(eventLoop);
                    channelInitializer.bootstrappedCustomizer = clientCustomizer.specializeForBootstrap(localBootstrap);
                    return localBootstrap.bind();
                }

                initializer = new AdaptiveAlpnChannelInitializer(
                    this,
                    () -> buildSslContext(requestKey),
                    requestKey.getHost(),
                    requestKey.getPort()
                );
            } else {
                initializer = switch (httpVersion.getPlaintextMode()) {
                    case HTTP_1 -> new CustomizerAwareInitializer() {
                        @Override
                        protected void initChannel(Channel ch) throws Exception {
                            insertPcapLoggingHandlerLazy(ch, "outer");
                            configureProxy(ch.pipeline(), false, requestKey.getHost(), requestKey.getPort());
                            initHttp1(ch);
                            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, initialErrorHandler);
                            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_ACTIVITY_LISTENER, new ActivityHandler() {
                                @Override
                                public void channelActive0(ChannelHandlerContext ctx) throws Exception {
                                    ctx.pipeline().remove(this);
                                    NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);
                                    new Http1ConnectionHolder(ch, channelCustomizer).init(true);
                                }
                            });
                        }
                    };
                    case H2C -> new Http2UpgradeInitializer(this);
                    case H2C_PRIOR_KNOWLEDGE -> new Http2PriorKnowledgeInitializer(this);
                };
            }
            initializer.startTime = startTime;
            return doConnect(requestKey, initializer, eventLoop);
        }

        public synchronized void shutdown() {
            if (closed) {
                // a request that raced ConnectionManager.shutdown() may shut the pool down again
                return;
            }
            // before the connections close: a waiting request must not get a new connection
            pool.shutdown(ConnectionManager.this::clientClosedException);
            closed = true;
            pool.forEachConnection(c -> ((ConnectionHolder) c).channel.close());
            for (Channel pendingChannel : pendingChannels) {
                pendingChannel.close();
            }
        }

        /**
         * Close a connection that finished its setup while {@link #shutdown()} ran, and may have
         * been missed by it.
         *
         * @param holder The connection, must be registered with the pool already
         */
        private void closeIfClosed(ConnectionHolder holder) {
            if (closed) {
                holder.channel.close();
            }
        }

        /**
         * Base class for one HTTP1/HTTP2 connection.
         */
        abstract sealed class ConnectionHolder implements Pool.ResizerConnection {
            final Channel channel;
            final NettyClientCustomizer connectionCustomizer;
            /**
             * Future for the scheduled task that runs when the configured time-to-live for the
             * connection passes.
             */
            @Nullable
            ScheduledFuture<?> ttlFuture;
            volatile boolean windDownConnection = false;

            @Nullable
            private ReadTimeoutHandler readTimeoutHandler;

            ConnectionHolder(Channel channel, NettyClientCustomizer connectionCustomizer) {
                this.channel = channel;
                this.connectionCustomizer = connectionCustomizer;
            }

            /**
             * Reset the read timeout, i.e. start it from 0 again.
             */
            private void resetReadTimeout() {
                if (readTimeoutHandler != null) {
                    readTimeoutHandler.resetReadTimeout();
                }
            }

            /**
             * Add connection-level timeout-related handlers to the channel
             * (read timeout, TTL, ...).
             *
             * @param before Reference handler name, the timeout handlers will be placed before
             *               this handler.
             */
            final void addTimeoutHandlers(String before) {
                // read timeout handles timeouts *during* a request
                configuration.getReadTimeout()
                    .ifPresent(dur -> {
                        ReadTimeoutHandler readTimeoutHandler = new ReadTimeoutHandler(dur.toNanos(), TimeUnit.NANOSECONDS) {
                            @Override
                            protected void readTimedOut(ChannelHandlerContext ctx) {
                                if (hasLiveRequests()) {
                                    windDownConnection = true;
                                    fireReadTimeout(ctx);
                                    ctx.close();
                                }
                            }
                        };
                        this.readTimeoutHandler = readTimeoutHandler;
                        channel.pipeline().addBefore(before, ChannelPipelineCustomizer.HANDLER_READ_TIMEOUT, readTimeoutHandler);
                    });
                // pool idle timeout happens *outside* a request
                configuration.getConnectionPoolIdleTimeout()
                    .ifPresent(dur -> channel.pipeline().addBefore(before, ChannelPipelineCustomizer.HANDLER_IDLE_STATE, new ReadTimeoutHandler(dur.toNanos(), TimeUnit.NANOSECONDS) {
                        @Override
                        protected void readTimedOut(ChannelHandlerContext ctx) {
                            if (!hasLiveRequests()) {
                                windDownConnection = true;
                                ctx.close();
                            }
                        }
                    }));
                configuration.getConnectTtl().ifPresent(ttl ->
                    ttlFuture = channel.eventLoop().schedule(this::windDownConnection, ttl.toNanos(), TimeUnit.NANOSECONDS));
                channel.pipeline().addBefore(before, "connection-cleaner", new ChannelInboundHandlerAdapter() {
                    boolean inactiveCalled = false;

                    @Override
                    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
                        super.channelInactive(ctx);
                        if (!inactiveCalled) {
                            inactiveCalled = true;
                            onInactive();
                        }
                    }

                    @Override
                    public void handlerRemoved(ChannelHandlerContext ctx) {
                        if (!inactiveCalled) {
                            inactiveCalled = true;
                            onInactive();
                        }
                    }
                });
            }

            /**
             * End the setup of this connection. Must be called right before the connection is
             * registered with the pool.
             *
             * @param setupChannel The channel that has the {@link #initialErrorHandler}
             * @return {@code false} if this connection failed already, and must not be registered
             */
            final boolean endSetup(Channel setupChannel) {
                if (!InitialConnectionErrorHandler.endSetup(setupChannel)) {
                    channel.close();
                    return false;
                }
                setupChannel.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
                return true;
            }

            /**
             * Stop accepting new requests on this connection, but finish up the running requests
             * if possible.
             */
            void windDownConnection() {
                windDownConnection = true;
            }

            /**
             * Send the finished pool handle to the given requester, if possible.
             *
             * @param sink The request for a pool handle
             * @param ph The pool handle
             */
            final void emitPoolHandle(Pool.PendingRequest sink, PoolHandle ph) {
                if (!sink.tryComplete(ph)) {
                    ph.release();
                } else {
                    if (!configuration.getConnectionPoolConfiguration().isEnabled()) {
                        // if pooling is off, release the connection after this.
                        windDownConnection();
                    }
                }
            }

            @Override
            public final void dispatch(Pool.PendingRequest sink) {
                if (channel.eventLoop().inEventLoop()) {
                    resetReadTimeout();
                    dispatch0(sink);
                } else {
                    channel.eventLoop().execute(() -> {
                        resetReadTimeout();
                        dispatch0(sink);
                    });
                }
            }

            /**
             * <b>Called on event loop only.</b> Dispatch a stream/connection to the given pool
             * handle request.
             *
             * @param sink The request for a pool handle
             */
            abstract void dispatch0(Pool.PendingRequest sink);

            /**
             * @return {@code true} iff there are any requests running on this connection.
             */
            abstract boolean hasLiveRequests();

            /**
             * Send a read timeout exception to all requests on this connection.
             *
             * @param ctx The connection-level channel handler context to use.
             */
            abstract void fireReadTimeout(ChannelHandlerContext ctx);

            /**
             * Called when the connection becomes inactive, i.e. on disconnect.
             */
            void onInactive() {
                if (ttlFuture != null) {
                    ttlFuture.cancel(false);
                }
                windDownConnection = true;
            }
        }

        final class Http1ConnectionHolder extends ConnectionHolder {
            private final Pool.Http1PoolEntry poolEntry;
            private volatile boolean hasLiveRequest = false;

            Http1ConnectionHolder(Channel channel, NettyClientCustomizer connectionCustomizer) {
                super(channel, connectionCustomizer);
                poolEntry = pool.createHttp1PoolEntry(channel.eventLoop(), this);
            }

            void init(boolean fireInitialPipelineBuilt) {
                addTimeoutHandlers(
                    requestKey.isSecure() ?
                        ChannelPipelineCustomizer.HANDLER_SSL :
                        ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC
                );
                // behind the SslHandler, so that only application data counts, including bytes the
                // codec would skip without producing a message, e.g. line breaks
                channel.pipeline().addBefore(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, "unsolicited-bytes", new UnsolicitedDataHandler());

                if (fireInitialPipelineBuilt) {
                    connectionCustomizer.onInitialPipelineBuilt();
                }
                connectionCustomizer.onStreamPipelineBuilt();
                // messages decoded while no request is running, e.g. from bytes that arrived
                // together with the end of the previous response. The response handler of a
                // request is added after this handler
                channel.pipeline().addLast("unsolicited-messages", new UnsolicitedDataHandler());

                if (!endSetup(channel)) {
                    return;
                }
                poolEntry.onConnectionEstablished();
                closeIfClosed(this);
            }

            @Override
            boolean hasLiveRequests() {
                return hasLiveRequest;
            }

            @Override
            void fireReadTimeout(ChannelHandlerContext ctx) {
                ctx.fireExceptionCaught(ReadTimeoutException.INSTANCE);
            }

            @Override
            void dispatch0(Pool.PendingRequest sink) {
                if (!channel.isActive() || windDownConnection) {
                    // make sure the request isn't dispatched to this connection again. A
                    // connection that winds down, e.g. after a refresh, is only still available
                    // until the wind down reaches its event loop
                    windDownConnection();
                    returnPendingRequest(sink);
                    return;
                }
                hasLiveRequest = true;
                PoolHandle ph = new PoolHandle(false, channel) {
                    final ChannelHandlerContext lastContext = channel.pipeline().lastContext();

                    @Override
                    public void taint() {
                        windDownConnection = true;
                    }

                    @Override
                    public void release() {
                        super.release();
                        if (!windDownConnection) {
                            ChannelHandlerContext newLast = channel.pipeline().lastContext();
                            if (lastContext != newLast) {
                                log.warn("BUG - Handler not removed: {}", newLast);
                                taint();
                            }
                        }
                        if (!windDownConnection) {
                            hasLiveRequest = false;
                            poolEntry.markAvailable();
                        } else {
                            channel.close();
                        }
                    }

                    @Override
                    public boolean canReturn() {
                        return !windDownConnection;
                    }

                    @Override
                    public void notifyRequestPipelineBuilt() {
                        connectionCustomizer.onRequestPipelineBuilt();
                    }
                };
                emitPoolHandle(sink, ph);
            }

            private void returnPendingRequest(Pool.PendingRequest sink) {
                // failed, but the pending request may still work on another connection.
                hasLiveRequest = false;
                if (!windDownConnection) {
                    poolEntry.markAvailable();
                }
                channel.eventLoop().execute(sink::redispatch);
            }

            @Override
            void windDownConnection() {
                super.windDownConnection();
                // on the event loop: the pool entry is only changed there, and whether a request
                // is running is only settled there. A refresh winds down from another thread
                if (channel.eventLoop().inEventLoop()) {
                    windDownConnection0();
                } else {
                    channel.eventLoop().execute(this::windDownConnection0);
                }
            }

            private void windDownConnection0() {
                if (!hasLiveRequest) {
                    channel.close();
                }
                poolEntry.markUnavailable();
            }

            @Override
            void onInactive() {
                super.onInactive();
                poolEntry.onConnectionInactive();
            }

            /**
             * Closes the connection when the server sends something while no request is running.
             * Nobody asked for that data, so no timeout or size limit of a request covers it, and
             * it can leave the codec in a state where the next response cannot be read: the
             * connection must neither be read further nor be given to another request.
             */
            private final class UnsolicitedDataHandler extends ChannelInboundHandlerAdapter {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    if (hasLiveRequest) {
                        ctx.fireChannelRead(msg);
                        return;
                    }
                    ReferenceCountUtil.release(msg);
                    if (!windDownConnection && log.isDebugEnabled()) {
                        log.debug("Server sent data on HTTP/1 connection {} while no request was running, closing it", ctx.channel());
                    }
                    windDownConnection();
                }
            }
        }

        sealed class Http2ConnectionHolder extends ConnectionHolder {
            private final Pool.Http2PoolEntry poolEntry;
            private final AtomicInteger liveRequests = new AtomicInteger(0);

            Http2ConnectionHolder(Channel channel, NettyClientCustomizer customizer) {
                super(channel, customizer);
                this.poolEntry = pool.createHttp2PoolEntry(channel.eventLoop(), this);
            }

            void init() {
                addTimeoutHandlers();

                connectionCustomizer.onStreamPipelineBuilt();

                if (!endSetup(setupChannel())) {
                    return;
                }
                poolEntry.onConnectionEstablished(maxStreamCount());
                closeIfClosed(this);
            }

            /**
             * @return The channel that has the {@link #initialErrorHandler} during setup
             */
            Channel setupChannel() {
                return channel;
            }

            /**
             * @return The number of requests the pool may run on this connection concurrently
             */
            int maxStreamCount() {
                return configuration.getConnectionPoolConfiguration().getMaxConcurrentRequestsPerHttp2Connection();
            }

            void addTimeoutHandlers() {
                addTimeoutHandlers(
                    requestKey.isSecure() ?
                        ChannelPipelineCustomizer.HANDLER_SSL :
                        ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION
                );

                HttpClientConfiguration.Http2ClientConfiguration http2Configuration = configuration.getHttp2Configuration();
                if (http2Configuration != null) {
                    long read = toNanos(http2Configuration.getPingIntervalRead());
                    long write = toNanos(http2Configuration.getPingIntervalWrite());
                    long idle = toNanos(http2Configuration.getPingIntervalIdle());
                    if (read > 0 || write > 0 || idle > 0) {
                        channel.pipeline().addAfter(
                            ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION,
                            ChannelPipelineCustomizer.HANDLER_HTTP2_PING_SENDER,
                            new Http2PingSender(read, write, idle, TimeUnit.NANOSECONDS));
                    }
                }
            }

            private static long toNanos(@Nullable Duration timeout) {
                if (timeout == null) {
                    return 0;
                }
                long nanos = timeout.toNanos();
                return nanos < 0 ? 0 : nanos;
            }

            @Override
            boolean hasLiveRequests() {
                return liveRequests.get() > 0;
            }

            @Override
            void fireReadTimeout(ChannelHandlerContext ctx) {
                channel.pipeline().fireExceptionCaught(new Http2MultiplexActiveStreamsException(ReadTimeoutException.INSTANCE));
            }

            @Override
            final void dispatch0(Pool.PendingRequest sink) {
                if (!channel.isActive() || windDownConnection) {
                    // make sure the request isn't dispatched to this connection again
                    windDownConnection();

                    returnPendingRequest(sink);
                    return;
                }
                liveRequests.incrementAndGet();
                withPropagation(openStreamChannel(), (Future<Channel> future) -> {
                    if (future.isSuccess()) {
                        Channel streamChannel = future.get();
                        ChannelPipeline streamPipeline = streamChannel.pipeline();
                        streamPipeline
                            .addLast(new ChannelOutboundHandlerAdapter() {
                                @Override
                                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                                    adaptHeaders(msg);
                                    super.write(ctx, msg, promise);
                                }
                            })
                            .addLast(createFrameToHttpObjectCodec());
                        if (configuration.isDecompressionEnabled()) {
                            streamPipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_DECOMPRESSOR, new HttpContentDecompressor());
                        }
                        NettyClientCustomizer streamCustomizer = connectionCustomizer.specializeForChannel(streamChannel, NettyClientCustomizer.ChannelRole.HTTP2_STREAM);
                        PoolHandle ph = new PoolHandle(true, streamChannel) {
                            @Override
                            public void taint() {
                                // do nothing, we don't reuse stream channels
                                touch();
                            }

                            @Override
                            public void release() {
                                super.release();
                                streamChannel.close();
                                int newCount = liveRequests.decrementAndGet();
                                if (windDownConnection && newCount <= 0) {
                                    Http2ConnectionHolder.this.channel.close();
                                } else if (!windDownConnection) {
                                    poolEntry.markAvailable();
                                }
                            }

                            @Override
                            public boolean canReturn() {
                                return true;
                            }

                            @Override
                            public void notifyRequestPipelineBuilt() {
                                streamCustomizer.onRequestPipelineBuilt();
                            }
                        };
                        emitPoolHandle(sink, ph);
                    } else {
                        log.debug("Failed to open http2 stream", future.cause());
                        liveRequests.decrementAndGet();
                        // the connection refused a stream, e.g. because the QUIC stream limit of
                        // the peer is used up. Make sure the request isn't dispatched to this
                        // connection again, it would fail the same way in a busy loop
                        windDownConnection();
                        returnPendingRequest(sink);
                    }
                });
            }

            ChannelHandler createFrameToHttpObjectCodec() {
                return new Http2StreamFrameToHttpObjectCodec(false);
            }

            Future<? extends Channel> openStreamChannel() {
                return new Http2StreamChannelBootstrap(channel).open();
            }

            void adaptHeaders(Object msg) {
                if (msg instanceof Http2HeadersFrame hf) {
                    if (requestKey.isSecure()) {
                        hf.headers().scheme(HttpScheme.HTTPS.name());
                    } else {
                        hf.headers().scheme(HttpScheme.HTTP.name());
                    }
                }
            }

            private void returnPendingRequest(Pool.PendingRequest sink) {
                // failed, but the pending request may still work on another connection.
                if (!windDownConnection) {
                    poolEntry.markAvailable();
                }
                channel.eventLoop().execute(sink::redispatch);
            }

            @Override
            void windDownConnection() {
                super.windDownConnection();
                if (liveRequests.get() == 0) {
                    channel.close();
                }
                if (channel.eventLoop().inEventLoop()) {
                    poolEntry.markUnavailable();
                } else {
                    channel.eventLoop().execute(poolEntry::markUnavailable);
                }
            }

            @Override
            void onInactive() {
                super.onInactive();
                poolEntry.onConnectionInactive();
            }
        }

        final class Http3ConnectionHolder extends Http2ConnectionHolder {
            private final Channel udpChannel;
            private final QuicChannel quicChannel;

            Http3ConnectionHolder(Channel channel, QuicChannel quicChannel, NettyClientCustomizer customizer) {
                super(quicChannel, customizer);
                this.udpChannel = channel;
                this.quicChannel = quicChannel;
            }

            @Override
            void adaptHeaders(Object msg) {
                if (msg instanceof Http3HeadersFrame hf) {
                    if (requestKey.isSecure()) {
                        hf.headers().scheme(HttpScheme.HTTPS.name());
                    } else {
                        hf.headers().scheme(HttpScheme.HTTP.name());
                    }
                }
            }

            @Override
            void addTimeoutHandlers() {
                addTimeoutHandlers(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION);
            }

            @Override
            Channel setupChannel() {
                return udpChannel;
            }

            @Override
            int maxStreamCount() {
                // opening a stream beyond the QUIC stream limit of the peer fails, so do not
                // offer the pool more streams than the peer allows. At least one, so that a
                // connection without any stream is retired by the failure of the first one
                long peerAllowed = Math.max(1, quicChannel.peerAllowedStreams(QuicStreamType.BIDIRECTIONAL));
                return (int) Math.min(super.maxStreamCount(), peerAllowed);
            }

            @Override
            ChannelHandler createFrameToHttpObjectCodec() {
                return new Http3FrameToHttpObjectCodec(false);
            }

            @Override
            Future<? extends Channel> openStreamChannel() {
                return Http3.newRequestStream(quicChannel, new Http3RequestStreamInitializer() {
                    @Override
                    protected void initRequestStream(QuicStreamChannel ch) {
                        // do nothing, channel is initialized in the future handler
                    }
                });
            }

            @Override
            void onInactive() {
                super.onInactive();
                udpChannel.close();
            }
        }
    }

    private abstract static class ActivityHandler extends ChannelInboundHandlerAdapter {
        @Override
        public final void channelActive(ChannelHandlerContext ctx) throws Exception {
            ctx.fireChannelActive();
            channelActive0(ctx);
        }

        protected abstract void channelActive0(ChannelHandlerContext ctx) throws Exception;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            if (ctx.channel().isActive()) {
                channelActive0(ctx);
            }
        }
    }

    private final class ClientContextWrapper extends SslContextAutoLoader {
        private final boolean ws;

        ClientContextWrapper(boolean ws) {
            super(log);
            this.ws = ws;
        }

        @Override
        protected BeanProvider<CertificateProvider> certificateProviders() {
            return certificateProviders;
        }

        @Override
        protected SslConfiguration sslConfiguration() {
            return configuration.getSslConfiguration();
        }

        @Override
        protected boolean quic() {
            return !ws && httpVersion.isHttp3();
        }

        @Override
        protected SslContextHolder createLegacy() {
            if (quic()) {
                return new SslContextHolder(null, nettyClientSslBuilder.buildHttp3(configuration.getSslConfiguration()));
            } else {
                return new SslContextHolder(nettyClientSslBuilder.build(configuration.getSslConfiguration(), ws ? HttpVersionSelection.forLegacyVersion(io.micronaut.http.HttpVersion.HTTP_1_1) : httpVersion), null);
            }
        }

        @Override
        protected NettySslContextBuilder builder() {
            NettySslContextBuilder builder = sslFactory.builder(configuration);
            if (httpVersion.isHttp2CipherSuites()) {
                builder.http2();
            }
            if (httpVersion.isAlpn()) {
                builder.alpnProtocols(List.of(httpVersion.getAlpnSupportedProtocols()));
            } else {
                builder.alpnProtocols(null);
            }
            if (sslConfiguration() instanceof AbstractClientSslConfiguration acsc && acsc.isInsecureTrustAllCertificates()) {
                if (log.isWarnEnabled()) {
                    log.warn("HTTP Client is configured to trust all certificates ('insecure-trust-all-certificates' is set to true). Trusting all certificates is not secure and should not be used in production.");
                }
                builder.trustAll(true);
            }
            return builder;
        }
    }
}
