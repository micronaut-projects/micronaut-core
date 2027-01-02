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

import io.micronaut.http.client.exceptions.ResponseClosedException;
import io.micronaut.http.netty.compression.NettyZlibCodecFactory;
import io.micronaut.http.client.netty.websocket.NettyWebSocketClientHandler;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.reflect.InstantiationUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpProxyMode;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.exceptions.UnprocessedRequestException;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientExceptionUtils;
import io.micronaut.http.client.netty.ssl.ClientSslBuilder;
import io.micronaut.http.client.netty.ssl.NettyClientSslBuilder;
import io.micronaut.http.client.netty.ssl.NettyClientSslFactory;
import io.micronaut.http.netty.AbstractCompositeCustomizer;
import io.micronaut.http.netty.NettySslContextBuilder;
import io.micronaut.http.netty.SslContextAutoLoader;
import io.micronaut.http.netty.SslContextHolder;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.netty.http2.Http2ConnectionWindow;
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.CertificateProvider;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.websocket.exceptions.WebSocketSessionException;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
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
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.MultithreadEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.ChannelInputShutdownEvent;
import io.netty.channel.socket.ChannelOutputShutdownEvent;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpClientUpgradeHandler;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpScheme;
import io.netty.handler.codec.http.HttpStatusClass;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.Http2ClientUpgradeCodec;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2FrameCodec;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2FrameLogger;
import io.netty.handler.codec.http2.Http2GoAwayFrame;
import io.netty.handler.codec.http2.Http2HeadersFrame;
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
import io.netty.handler.codec.quic.Quic;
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
import io.netty.handler.ssl.SslCloseCompletionEvent;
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
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ResourceLeakDetector;
import io.netty.util.ResourceLeakDetectorFactory;
import io.netty.util.ResourceLeakTracker;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import io.netty.util.concurrent.ScheduledFuture;
import io.netty.util.internal.ThreadExecutorMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Connection manager for {@link DefaultHttpClient}. This class manages the lifecycle of netty
 * channels (wrapped in {@link PoolHandle}s), including pooling and timeouts.<br>
 * Note: This class is public for use in micronaut-oracle-cloud.
 */
@Internal
public class ConnectionManager {

    /**
     * The maximum number of policy and HTTP/3 alternative lookups that run at once: a lookup blocks on the JDK
     * resolver, so one that is slow must not hold up the lookups of other origins, which a single thread would.
     */
    static final int MAX_RESOLUTION_THREADS = 8;
    /**
     * The maximum number of address policy lookups that wait for a worker. A connection beyond it fails
     * at once, so that a burst of slow lookups cannot queue connections without limit.
     */
    static final int MAX_PENDING_RESOLUTIONS = 64;
    /**
     * How long an address policy lookup waits for a worker when neither the acquire timeout of the
     * pool nor the connect timeout is set to a positive duration: the connect timeout of Netty.
     */
    static final Duration DEFAULT_LOOKUP_QUEUE_WAIT = Duration.ofSeconds(30);
    /**
     * When the client sends this many RST_STREAM frames on one HTTP/2 connection within
     * {@link #HTTP2_RESET_WINDOW_NANOS}, the connection is retired: new requests go to another
     * connection, and the requests still running on it may finish. Servers close connections
     * that send too many resets (rapid reset protection, netty's server default is 200 per
     * 30s), which would fail all other requests on the shared connection. The budget is chosen
     * for netty's defaults and leaves room for the resets of the streams that are still running
     * when the connection is retired (netty's default MAX_CONCURRENT_STREAMS is 100).
     */
    private static final int HTTP2_RESET_BUDGET = 50;
    private static final long HTTP2_RESET_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final String HANDLER_CONNECTION_CLEANER = "connection-cleaner";
    private static final String HANDLER_UNSOLICITED_BYTES = "unsolicited-bytes";
    private static final String HANDLER_UNSOLICITED_MESSAGES = "unsolicited-messages";
    private static final String HANDLER_ALT_SVC = "alt-svc";
    /**
     * Rewrites the requests of a connection to an HTTP proxy in the forward mode, see
     * {@link ForwardProxyRequestHandler}.
     */
    private static final String HANDLER_HTTP_PROXY_FORWARD = "http-proxy-forward";
    private static final String WEBSOCKET_OPEN_ERROR = "Error opening WebSocket client session: ";
    /**
     * The state of a QUIC connection to an {@code Alt-Svc} alternative.
     */
    private static final AttributeKey<AltSvcState> ALT_SVC_STATE = AttributeKey.valueOf(ConnectionManager.class, "ALT_SVC_STATE");
    /**
     * How long a request waits for the QUIC connection to an {@code Alt-Svc} alternative before it
     * falls back to TCP, when no connect timeout is configured.
     */
    private static final Duration DEFAULT_ALT_SVC_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    /**
     * The handlers an idle HTTP/1.1 connection may carry to be offered to {@link RetainedClientConnections}: those this
     * class adds, and no others, such as a customizer's, a proxy's or a capture's.
     */
    private static final Set<String> RETAINABLE_HANDLERS = Set.of(
        TransportWriteTracker.NAME,
        ChannelPipelineCustomizer.HANDLER_SSL,
        ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC,
        ChannelPipelineCustomizer.HANDLER_HTTP_DECODER,
        ChannelPipelineCustomizer.HANDLER_READ_TIMEOUT,
        HANDLER_CONNECTION_CLEANER,
        HANDLER_UNSOLICITED_BYTES,
        HANDLER_UNSOLICITED_MESSAGES,
        ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE
    );
    /**
     * How long a client waits, when it starts, for the connections it takes back from {@link RetainedClientConnections}
     * to be pooled.
     */
    private static final long ADOPTION_TIMEOUT_MILLIS = 2000;
    /**
     * How often a graceful shutdown checks whether the requests of the client are done and its
     * connections are closed, see {@link #shutdownGracefully()}.
     */
    private static final long DRAIN_CHECK_INTERVAL_MILLIS = 50;

    final NettyClientCustomizer clientCustomizer;

    private final HttpVersionSelection httpVersion;
    private final Logger log;
    private final Map<NettyHttpClient.RequestKey, PoolHolder> pools = new ConcurrentHashMap<>();
    /**
     * The HTTP/3 alternatives that origins advertised, or {@code null} when {@code Alt-Svc} is
     * not followed.
     */
    @Nullable
    private final AltSvcCache altSvcCache;
    /**
     * The pools of the HTTP/3 connections to {@code Alt-Svc} alternatives, at most one per
     * origin.
     */
    private final Map<NettyHttpClient.RequestKey, PoolHolder> altSvcPools;
    private final ClientSslBuilder nettyClientSslBuilder;
    private final NettyClientSslFactory sslFactory;
    private final BeanProvider<CertificateProvider> certificateProviders;

    private EventLoopGroup group;
    private final boolean shutdownGroup;

    private final AddressResolverGroup<?> resolverGroup;
    /**
     * Whether {@link #resolverGroup} checks every new connection against the
     * {@link HttpClientConfiguration#getAddressPolicy() address policy}.
     */
    private final boolean addressPolicy;
    /**
     * Runs policy and HTTP/3 alternative lookups, see {@link #MAX_RESOLUTION_THREADS}. It is shut down by
     * {@link #shutdown()} and made again by {@link #start()}.
     */
    private final AtomicReference<ResolutionExecutor> resolutionExecutor = new AtomicReference<>();
    /**
     * The {@link HttpClientConfiguration#getDnsResolutionMode() DNS resolution mode} {@link #resolverGroup} was made
     * from, or {@code null} if the group was given to the builder, such as a named {@link AddressResolverGroup} bean.
     * Such a group cannot be compared with another client's, so the client keeps no connections.
     */
    private final HttpClientConfiguration.@Nullable DnsResolutionMode resolverGroupMode;

    private final AtomicBoolean running = new AtomicBoolean(false);
    /**
     * The graceful shutdown in progress, see {@link #shutdownGracefully()}, or {@code null}. It
     * completes when the requests are done and the connections are closed, or when the client
     * stops.
     */
    private final AtomicReference<@Nullable CompletableFuture<@Nullable Void>> drain = new AtomicReference<>();
    /**
     * The exchanges of this client that are not done, see {@link #trackRequest}.
     */
    private final AtomicInteger activeRequests = new AtomicInteger();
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
     * The QUIC contexts for the connections to {@code Alt-Svc} alternatives, loaded on first use
     * under {@link #wsContextLock}.
     */
    private final SslContextAutoLoader sslContextWrapperQuic;
    /**
     * The TLS context of the connection to an HTTP proxy, loaded when
     * {@link HttpClientConfiguration#getProxySslConfiguration()} is enabled.
     */
    private final SslContextAutoLoader sslContextWrapperProxy;
    /**
     * Lock that guards the lazy initialization of {@link #sslContextWrapperWs}. Without mutual
     * exclusion, concurrent first-time websocket connections can each trigger
     * {@link SslContextAutoLoader#autoLoad()}, and the resulting generation conflict can leave the
     * loader without a context.
     */
    private final Object wsContextLock;
    private boolean wsContextLoaded;
    private boolean quicContextLoaded;
    private final NettyZlibCodecFactory zlibCodecFactory;
    @Nullable
    private final String informationalServiceId;
    @Nullable
    private final RetainedClientConnections retainedConnections;
    /**
     * The identity of this client's configuration among the clients that may take back each other's idle connections,
     * or {@code null} when its connections are not offered to {@link #retainedConnections}. Recomputed by
     * {@link #refresh()}, since the connections opened after it are made with the configuration's new values.
     */
    @Nullable
    private volatile String retainedClient;

    /**
     * Copy constructor used by the test suite to patch this manager.
     *
     * @param from Original connection manager
     */
    ConnectionManager(ConnectionManager from) {
        this.zlibCodecFactory = from.zlibCodecFactory;
        this.httpVersion = from.httpVersion;
        this.log = from.log;
        this.group = from.group;
        this.shutdownGroup = from.shutdownGroup;
        this.addressPolicy = from.addressPolicy;
        // the policy group of the copy runs its lookups on the executor of the copy
        this.resolverGroup = from.resolverGroup instanceof PolicyAddressResolverGroup guarded
            ? new PolicyAddressResolverGroup(guarded.delegate(), guarded.policy(), this::lookupExecutor, guarded.maxQueueWait())
            : from.resolverGroup;
        this.resolutionExecutor.set(newResolutionExecutor());
        this.resolverGroupMode = from.resolverGroupMode;
        this.threadFactory = from.threadFactory;
        this.socketChannelFactory = from.socketChannelFactory;
        this.udpChannelFactory = from.udpChannelFactory;
        this.bootstrap = from.bootstrap;
        this.udpBootstrap = from.udpBootstrap;
        this.configuration = from.configuration;
        this.clientCustomizer = from.clientCustomizer;
        this.informationalServiceId = from.informationalServiceId;
        this.retainedConnections = from.retainedConnections;
        this.retainedClient = from.retainedClient;
        this.nettyClientSslBuilder = from.nettyClientSslBuilder;
        this.sslFactory = from.sslFactory;
        this.certificateProviders = from.certificateProviders;
        this.sslContextWrapper = from.sslContextWrapper;
        this.sslContextWrapperWs = from.sslContextWrapperWs;
        this.sslContextWrapperQuic = from.sslContextWrapperQuic;
        this.altSvcCache = from.altSvcCache;
        this.altSvcPools = new ConcurrentHashMap<>();
        this.sslContextWrapperProxy = from.sslContextWrapperProxy;
        this.wsContextLock = from.wsContextLock;
        synchronized (wsContextLock) {
            this.wsContextLoaded = from.wsContextLoaded;
            this.quicContextLoaded = from.quicContextLoaded;
        }
        this.running.set(from.running.get());
    }

    ConnectionManager(
        Logger log,
        HttpClientConfiguration configuration,
        NettyHttpClientBuilder builder) {

        this.zlibCodecFactory = builder.zlibCodecFactory;
        this.httpVersion = builder.explicitHttpVersion == null ? HttpVersionSelection.forClientConfiguration(configuration) : builder.explicitHttpVersion;
        this.log = log;
        HttpClientAddressPolicy policy = configuration.getAddressPolicy();
        if (policy != null) {
            requireDirectResolvedConnections(configuration, httpVersion, builder.resolverGroup != null);
        }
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
        this.sslContextWrapper = new ClientContextWrapper(false, false);
        this.sslContextWrapperWs = new ClientContextWrapper(true, false);
        this.sslContextWrapperQuic = new ClientContextWrapper(false, true);
        this.sslContextWrapperProxy = new ProxyContextWrapper();
        this.wsContextLock = new Object();
        this.altSvcCache = followsAltSvc() ? new AltSvcCache(configuration.isFollowAltSvcOtherHosts(), this::retireAltSvcPool) : null;
        this.altSvcPools = new ConcurrentHashMap<>();

        if (builder.eventLoopGroup != null) {
            group = builder.eventLoopGroup;
            shutdownGroup = false;
        } else {
            group = createEventLoopGroup(configuration, threadFactory);
            shutdownGroup = true;
        }

        AddressResolverGroup<?> resolver = builder.resolverGroup == null ? getResolver(configuration.getDnsResolutionMode()) : builder.resolverGroup;
        this.addressPolicy = policy != null;
        this.resolverGroup = policy == null ? resolver : new PolicyAddressResolverGroup(
            resolver, policy, this::lookupExecutor, maxLookupQueueWait(configuration));
        resolutionExecutor.set(newResolutionExecutor());
        this.resolverGroupMode = builder.resolverGroup == null ? configuration.getDnsResolutionMode() : null;
        // A retained connection could have been opened without this policy.
        this.retainedConnections = policy == null ? builder.retainedConnections : null;

        // also computes retainedClient
        refresh();

        String client = retainedClient;
        if (retainedConnections != null && client != null) {
            adoptRetained(retainedConnections, client);
        }
    }

    /**
     * The identity of this client's configuration, when its idle connections may outlive it: they run on event loops
     * it does not shut down, carry no handler of a customizer, a capture or HTTP/3, and their TLS sessions were made
     * from the configuration's values alone, without certificate providers, an address resolver group of its own or
     * other objects that cannot be compared. The DNS resolution mode the client's group is made from is part of it.
     * A pool that picks the loops of its connections itself cannot take them back, and a connection whose lifetime is
     * limited would start it again. The identity includes a {@link ConnectionSettingsDigest keyed digest} of the TLS
     * settings, so that a client only takes back connections whose remote was verified as it would verify it.
     */
    @Nullable
    private String retainedClient(RetainedClientConnections retained) {
        if (shutdownGroup || httpVersion.isHttp3() || altSvcCache != null || configuration.getPcapLoggingPathPattern() != null
            || configuration.getConnectTtl().isPresent()
            // a direct connection must not serve a client that goes through a proxy, nor the reverse
            || configuration.getProxyAddress().isPresent() || configuration.getProxySelector().isPresent()
            || configuration.getProxySslConfiguration().isPresent()
            || configuration.getConnectionPoolConfiguration().getVersion() != HttpClientConfiguration.ConnectionPoolConfiguration.PoolVersion.V4_9
            || !customizersEmpty() || resolverGroupMode == null
            || !retained.isRetainable(Arrays.asList(configuration, nettyClientSslBuilder, sslFactory, socketChannelFactory))) {
            return null;
        }
        String settings = ConnectionSettingsDigest.of(configuration, retained.identityMac());
        if (settings == null) {
            return null;
        }
        return informationalServiceId + '|' + configuration.getClass().getName() + '|' + resolverGroupMode
            + '|' + httpVersion.getPlaintextMode()
            + '|' + String.join(",", httpVersion.getAlpnSupportedProtocols()) + '|' + settings;
    }

    private boolean customizersEmpty() {
        return clientCustomizer instanceof AbstractCompositeCustomizer<?, ?> composite && composite.isEmpty();
    }

    /**
     * Pools the connections kept for this client's configuration, each on its event loop, as connections opened ahead
     * of the first requests, and waits for them unless the caller runs on an event loop.
     */
    private void adoptRetained(RetainedClientConnections retained, String client) {
        boolean onEventLoop = ThreadExecutorMap.currentExecutor() != null;
        List<Future<?>> adopting = new ArrayList<>();
        for (Map.Entry<Object, EventLoop> entry : retained.retained(client)) {
            EventLoop eventLoop = entry.getValue();
            PoolHolder pool = pools.computeIfAbsent((NettyHttpClient.RequestKey) entry.getKey(), rk -> createPool(rk, group));
            if (pool.pool.openConnection(eventLoop) && !onEventLoop && !eventLoop.inEventLoop()) {
                // runs after the opening the pool queued on that loop
                adopting.add(eventLoop.submit(() -> { }));
            }
        }
        for (Future<?> future : adopting) {
            future.awaitUninterruptibly(ADOPTION_TIMEOUT_MILLIS);
        }
    }

    final void refresh() {
        if (httpVersion.isHttp3() && proxySslConfiguration() != null) {
            throw new ConfigurationException("TLS to the HTTP proxy (proxy-ssl) is not supported with HTTP/3, which does not connect through a proxy");
        }
        // a connection opened from now on, until the new identity is known, is not offered
        retainedClient = null;
        if (httpVersion.isHttp3() || configuration.getSslConfiguration().isEnabled()) {
            sslContextWrapper.autoLoad();
        } else {
            sslContextWrapper.clear();
        }
        synchronized (wsContextLock) {
            sslContextWrapperWs.clear();
            wsContextLoaded = false;
            sslContextWrapperQuic.clear();
            quicContextLoaded = false;
        }
        if (proxySslConfiguration() != null) {
            sslContextWrapperProxy.autoLoad();
        } else {
            sslContextWrapperProxy.clear();
        }
        initBootstrap();
        RetainedClientConnections retained = retainedConnections;
        // after the new TLS context: a connection that records this identity is made with that context
        retainedClient = retained == null ? null : retainedClient(retained);
        running.set(true);
        for (PoolHolder pool : allPools()) {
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
     * @return The event loop group the connections of this manager run on
     */
    EventLoopGroup eventLoopGroup() {
        return group;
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
     * Returns the group that resolves the addresses of this client, for tests.
     *
     * @return the resolver group
     */
    AddressResolverGroup<?> getResolverGroup() {
        return resolverGroup;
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
        for (PoolHolder pool : allPools()) {
            pool.pool.forEachConnection(c -> channels.add(((PoolHolder.ConnectionHolder) c).channel));
        }
        return channels;
    }

    /**
     * For testing.
     *
     * @return Number of per-host connection pools currently registered
     */
    @SuppressWarnings("unused")
    final int poolCount() {
        return pools.size();
    }

    /**
     * For testing.
     *
     * @return The live map of per-host connection pools
     */
    @SuppressWarnings("unused")
    final Map<NettyHttpClient.RequestKey, PoolHolder> pools() {
        return pools;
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
        for (PoolHolder pool : allPools()) {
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
            drain.set(null);
            if (lookupExecutor().isShutdown()) {
                resolutionExecutor.set(newResolutionExecutor());
            }
            // only need to start new group if it's managed by us
            if (shutdownGroup) {
                group = createEventLoopGroup(configuration, threadFactory);
                initBootstrap(); // rebuild bootstrap with new group
            }
        }
    }

    /**
     * Rejects the settings that would let a connection bypass the address policy: a proxy, HTTP/3 or
     * Alt-Svc alternatives, or a transport that resolves the host itself.
     */
    private static void requireDirectResolvedConnections(HttpClientConfiguration configuration, HttpVersionSelection httpVersion, boolean customResolver) {
        if (configuration.getProxySelector().isPresent() || configuration.getProxyAddress().isPresent()
            || configuration.getProxyType() != Proxy.Type.DIRECT) {
            throw new ConfigurationException("An HTTP client address policy cannot be used with a proxy: remove proxy-type, proxy-address and proxy-selector");
        }
        if (httpVersion.isHttp3()) {
            throw new ConfigurationException("An HTTP client address policy cannot be used with HTTP/3: remove h3 from alpn-modes");
        }
        if (configuration.isFollowAltSvc()) {
            throw new ConfigurationException("An HTTP client address policy cannot be used with Alt-Svc: disable follow-alt-svc");
        }
        if (!customResolver && configuration.getDnsResolutionMode() == HttpClientConfiguration.DnsResolutionMode.NOOP) {
            throw new ConfigurationException("An HTTP client address policy requires DNS resolution: use a dns-resolution-mode other than NOOP or an address-resolver-group-name");
        }
    }

    /**
     * How long an address policy lookup may wait for a worker: the acquire timeout of the pool, after
     * which the request gives up, else the connect timeout, else {@link #DEFAULT_LOOKUP_QUEUE_WAIT}.
     * A timeout of zero or less disables that timeout, but the wait for a worker keeps the default
     * limit, so that a queue of slow lookups always drains.
     */
    static Duration maxLookupQueueWait(HttpClientConfiguration configuration) {
        return configuration.getConnectionPoolConfiguration().getAcquireTimeout()
            .filter(ConnectionManager::isPositive)
            .or(() -> configuration.getConnectTimeout().filter(ConnectionManager::isPositive))
            .orElse(DEFAULT_LOOKUP_QUEUE_WAIT);
    }

    private static boolean isPositive(Duration timeout) {
        return !timeout.isNegative() && !timeout.isZero();
    }

    private boolean hasAddressPolicy() {
        return addressPolicy;
    }

    private ResolutionExecutor newResolutionExecutor() {
        return hasAddressPolicy() ? ResolutionExecutor.forConnections() : ResolutionExecutor.forAlternatives();
    }

    final ResolutionExecutor lookupExecutor() {
        return Objects.requireNonNull(resolutionExecutor.get());
    }

    private void initBootstrap() {
        Bootstrap newBootstrap = new Bootstrap()
            .channelFactory(socketChannelFactory)
            .option(ChannelOption.TCP_NODELAY, true)
            .option(ChannelOption.SO_KEEPALIVE, true);
        this.bootstrap = newBootstrap;
        if (httpVersion.isHttp3() || altSvcCache != null) {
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
     * @return The failure for a request that waits for a connection when the client closes. A new
     * instance each time, because the exception carries state of its request
     */
    private static UnprocessedRequestException closedWhileWaiting() {
        return new UnprocessedRequestException(UnprocessedRequestException.Reason.POOL_ACQUIRE, "The client was closed while the request waited for a connection", null);
    }

    /**
     * @see DefaultHttpClient#stop()
     */
    public final void shutdown() {
        if (running.compareAndSet(true, false)) {

            List<Future<?>> retaining = new ArrayList<>();
            for (PoolHolder pool : allPools()) {
                pool.shutdown(retaining);
            }
            if (!retaining.isEmpty() && ThreadExecutorMap.currentExecutor() == null) {
                // offered before this client is gone, so that the next one finds them
                for (Future<?> future : retaining) {
                    future.awaitUninterruptibly(ADOPTION_TIMEOUT_MILLIS);
                }
            }
            pools.clear();
            altSvcPools.clear();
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
                sslContextWrapperQuic.clear();
                quicContextLoaded = false;
            }
            sslContextWrapperProxy.clear();
            AddressResolverGroup<?> delegate = resolverGroup;
            if (resolverGroup instanceof PolicyAddressResolverGroup guarded) {
                guarded.close();
                delegate = guarded.delegate();
            }
            if (resolverGroupMode == HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN) {
                // Only the round-robin group is allocated by this client. The DEFAULT and NOOP groups are
                // Netty singletons shared with other clients, and a group given to the builder belongs to its owner
                delegate.close();
            }
            // the lookup executor is created by this client, see start()
            lookupExecutor().shutdown();
            CompletableFuture<@Nullable Void> draining = drain.get();
            if (draining != null) {
                // nothing is left to wait for
                draining.complete(null);
            }
        }
    }

    /**
     * Shut this client down gracefully: let the exchanges in progress finish, and close each
     * connection once no request is left for it, instead of keeping it in the pool. Idle
     * connections close right away.
     * <p>New requests are still served while the graceful shutdown is in progress, e.g. those
     * that requests of the server make as it shuts down gracefully itself, but a connection is
     * closed as soon as no request waits for it. A streamed response whose headers have arrived
     * does not hold the shutdown, see {@link #trackRequest}. The client stays usable until
     * {@link #shutdown()}, which closes what is still open.
     *
     * @return A stage that completes once no exchange is in progress, or once the client stops.
     * It never completes exceptionally
     * @see DefaultHttpClient#stop()
     * @since 5.3.0
     */
    public final CompletionStage<?> shutdownGracefully() {
        if (!running.get()) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<@Nullable Void> created = new CompletableFuture<>();
        CompletableFuture<@Nullable Void> existing = drain.compareAndExchange(null, created);
        if (existing != null) {
            return existing;
        }
        if (log.isDebugEnabled()) {
            log.debug("Shutting down HTTP client gracefully");
        }
        List<ConnectionManager> self = List.of(this);
        drainAll(() -> self, created, log);
        return created;
    }

    /**
     * The number of exchanges of this client that are not done, to report the progress of a
     * {@link #shutdownGracefully() graceful shutdown}, see {@link #trackRequest}.
     *
     * @return The number of active exchanges
     * @since 5.3.0
     */
    public final OptionalLong reportActiveTasks() {
        if (!running.get()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(activeRequests.get());
    }

    /**
     * Shuts the given clients down gracefully together: each step
     * {@link #drainStep() winds down} the connections of every client that no request waits
     * for, and the shutdown completes once all of them are idle in the same step. A client that
     * was idle in an earlier step keeps being wound down, since it may serve a new request until
     * the others are done.
     * <p>The steps run on a timer of their own rather than on the event loops of the clients,
     * which may shut down meanwhile.
     *
     * @param clients Supplies the clients for each step, so that clients created meanwhile are
     *                included
     * @param future  Completed once the clients are idle, or the stop of the clients completes it
     * @param log     Where to report an unexpected failure
     */
    static void drainAll(Supplier<? extends Collection<ConnectionManager>> clients, CompletableFuture<@Nullable Void> future, Logger log) {
        if (future.isDone()) {
            return;
        }
        boolean idle = true;
        try {
            for (ConnectionManager client : clients.get()) {
                // every client takes the step, even once another one is found busy
                if (!client.drainStep()) {
                    idle = false;
                }
            }
        } catch (RuntimeException e) {
            // GracefulShutdownCapable: never fail, the stop that follows closes what is left
            log.warn("Error in graceful shutdown of HTTP client", e);
            future.complete(null);
            return;
        }
        if (idle) {
            if (log.isDebugEnabled()) {
                log.debug("HTTP client shut down gracefully");
            }
            future.complete(null);
            return;
        }
        CompletableFuture.delayedExecutor(DRAIN_CHECK_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
            .execute(() -> drainAll(clients, future, log));
    }

    /**
     * One step of a graceful shutdown: {@link #windDownIdlePools() winds down} the connections
     * that no request waits for.
     *
     * @return {@code true} if this client is idle: none of its exchanges is in progress. A client
     * that stopped, or whose event loops shut down, is idle too
     */
    final boolean drainStep() {
        if (!running.get() || group.isShuttingDown()) {
            return true;
        }
        windDownIdlePools();
        return activeRequests.get() == 0;
    }

    /**
     * Counts an exchange as active while the given flow is not done, so that a
     * {@link #shutdownGracefully() graceful shutdown} waits for it. The flow covers the exchange
     * from the selection of its server, through the client filters and the wait for a connection,
     * until the response is read: until its body is read for a full response, or until its
     * headers arrive for a streamed one. A stream that the application keeps open, such as server
     * sent events, does not hold the shutdown, since nothing but the stop would end it.
     *
     * @param flow      The flow of the exchange, or of a step that leads to it
     * @param onDiscard Releases a result that arrives after the exchange was cancelled
     * @param <T>       The result type
     * @return The flow to continue with
     */
    final <T> ExecutionFlow<T> trackRequest(ExecutionFlow<T> flow, Consumer<? super T> onDiscard) {
        if (flow.tryComplete() != null) {
            return flow;
        }
        activeRequests.incrementAndGet();
        AtomicBoolean done = new AtomicBoolean();
        Runnable finish = () -> {
            if (done.compareAndSet(false, true)) {
                activeRequests.decrementAndGet();
            }
        };
        DelayedExecutionFlow<T> tracked = DelayedExecutionFlow.create();
        tracked.onCancel(() -> {
            flow.cancel();
            finish.run();
        });
        flow.onComplete((value, error) -> {
            try {
                if (tracked.isCancelled()) {
                    if (error == null) {
                        onDiscard.accept(value);
                    }
                } else if (error != null) {
                    tracked.completeExceptionally(error);
                } else {
                    // the next step of the exchange starts in here, before this one stops being counted
                    tracked.complete(value);
                }
            } finally {
                finish.run();
            }
        });
        return tracked;
    }

    /**
     * Winds down the connections of every pool that has no request waiting for a connection, so
     * that they close once their running requests are done. Idle connections close right away.
     */
    private void windDownIdlePools() {
        // the idle HTTP/1 connections that shutdown() offers to RetainedClientConnections stay
        // open, for the next client to take them back
        boolean retain = retainedClient != null && customizersEmpty();
        for (PoolHolder holder : pools.values()) {
            if (holder.pool.pendingRequestCount() > 0) {
                continue;
            }
            holder.pool.forEachConnection(c -> {
                PoolHolder.ConnectionHolder connection = (PoolHolder.ConnectionHolder) c;
                if (retain && connection instanceof PoolHolder.Http1ConnectionHolder && !connection.hasLiveRequests()) {
                    return;
                }
                // a connection that is wound down while a request is dispatched to it hands the
                // request back to the pool, which gives it another connection
                if (!connection.windDownConnection) {
                    connection.windDownConnection();
                }
            });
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
        // resolved once per connection: the initializer sets the pipeline up for this same proxy,
        // even if a proxy selector would answer differently by then
        Proxy proxy = resolveProxy(requestKey.isSecure(), host, port);
        channelInitializer.proxy = proxy;
        if (isForwarding(proxy)) {
            // the connection goes to the proxy itself, whose address is resolved as that of a target
            if (resolverGroup == NoopAddressResolverGroup.INSTANCE) {
                // the no-op resolver leaves the address to the transport, which does not resolve
                // it: resolve the proxy with the JDK, like the DEFAULT mode, on the event loop of
                // the connection
                localBootstrap.resolver(DefaultAddressResolverGroup.INSTANCE);
            }
            localBootstrap.remoteAddress(proxy.address());
        } else {
            if (proxy.type() != Proxy.Type.DIRECT) {
                // the proxy handler connects to the proxy, and the proxy resolves the target
                localBootstrap.resolver(NoopAddressResolverGroup.INSTANCE);
            }
            localBootstrap.remoteAddress(host, port);
        }
        localBootstrap.handler(channelInitializer)
            .group(eventLoop);
        channelInitializer.bootstrappedCustomizer = clientCustomizer.specializeForBootstrap(localBootstrap);
        if (hasAddressPolicy()) {
            // Validate even literals. A bootstrap customizer cannot substitute a different
            // destination or resolver after the client selects its policy.
            localBootstrap.remoteAddress(InetSocketAddress.createUnresolved(host, port)).resolver(resolverGroup);
        }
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
        return connect(requestKey, blockHint, preferredScheduler, true);
    }

    /**
     * Get a connection for non-websocket http client methods.
     *
     * @param requestKey         The remote to connect to
     * @param blockHint          Optional information about what threads are blocked for this
     *                           connection request
     * @param preferredScheduler Reference to set to the preferred scheduler (for timeouts) as soon
     *                           as it becomes available
     * @param allowAlternative   Whether the connection may go to an {@code Alt-Svc} alternative
     *                           over HTTP/3. Not for a request that asks to switch protocols,
     *                           which needs an HTTP/1.1 connection
     * @return A mono that will complete once the channel is ready for transmission
     */
    final ExecutionFlow<PoolHandle> connect(NettyHttpClient.RequestKey requestKey, @Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler, boolean allowAlternative) {
        // allowAlternative is false exactly for a request that asks to switch protocols
        HttpClientException unsupported = checkForwarding(requestKey, allowAlternative ? ForwardingUse.REQUEST : ForwardingUse.UPGRADE);
        if (unsupported != null) {
            return ExecutionFlow.error(unsupported);
        }
        AltSvcCache.Route route = allowAlternative ? altSvcRoute(requestKey) : null;
        if (route != null) {
            return connectAlternative(route, blockHint, preferredScheduler);
        }
        return connect(pools, requestKey, rk -> createPool(rk, group), blockHint, preferredScheduler);
    }

    /**
     * The HTTP/3 alternative to send a request to the given origin to, if {@code Alt-Svc} is
     * followed and the origin advertised one. Not used through a proxy, which only relays TCP.
     */
    private AltSvcCache.@Nullable Route altSvcRoute(NettyHttpClient.RequestKey requestKey) {
        if (altSvcCache == null || !requestKey.isSecure()) {
            return null;
        }
        AltSvcCache.Route route = altSvcCache.lookup(requestKey);
        if (route == null || configuration.resolveProxy(true, requestKey.getHost(), requestKey.getPort()).type() != Proxy.Type.DIRECT) {
            return null;
        }
        return route;
    }

    /**
     * Gets a connection to an {@code Alt-Svc} alternative. When the QUIC connection fails, the
     * alternative is marked as broken and the request is sent to the origin over TCP instead,
     * as are the requests that waited for the pool of the alternative when it was retired. A
     * request that could not get a connection of a working alternative in time, e.g. because
     * its streams are all in use, is sent over TCP too, without marking the alternative broken.
     */
    private ExecutionFlow<PoolHandle> connectAlternative(AltSvcCache.Route route, @Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler) {
        AltSvcCache cache = Objects.requireNonNull(altSvcCache);
        if (!cache.isCurrent(route)) {
            // the route was looked up before the origin advertised another alternative, or the alternative
            // was marked broken: it must not retire the pool of the current one, the request goes over TCP
            return connect(pools, route.origin(), rk -> createPool(rk, group), blockHint, preferredScheduler);
        }
        PoolHolder existing = altSvcPools.get(route.origin());
        if (existing != null && !route.equals(existing.altSvcRoute)) {
            // the origin advertised another alternative since the pool was made: the pool is stale
            retireAltSvcPool(Objects.requireNonNull(existing.altSvcRoute));
            existing = null;
        }
        if (existing == null && altSvcPools.size() >= AltSvcCache.MAX_ORIGINS) {
            // the cache retires the pools of the alternatives it drops, so this only limits the
            // pools of retirements that race new requests
            return connect(pools, route.origin(), rk -> createPool(rk, group), blockHint, preferredScheduler);
        }
        // the pool is created only while the route is still the one of the origin: a response that
        // replaced it retires its pool before this request could insert a new one
        return connect(altSvcPools, route.origin(), origin -> cache.isCurrent(route) ? new PoolHolder(origin, route, group) : null, blockHint, preferredScheduler)
            .onErrorResume(e -> {
                boolean retired = e.getCause() instanceof AltSvcRetiredException;
                // only a failure of the QUIC connection itself, see PoolHolder#connectionFailed
                boolean connectFailure = e.getCause() instanceof AltSvcConnectException;
                // the acquire timeout, or a pool limit: the alternative may well work
                boolean acquireFailure = e instanceof TimeoutException
                    || e instanceof UnprocessedRequestException ure && ure.getReason() == UnprocessedRequestException.Reason.POOL_ACQUIRE;
                if (!running.get() || !retired && !connectFailure && !acquireFailure) {
                    return ExecutionFlow.error(e);
                }
                if (connectFailure) {
                    if (log.isDebugEnabled()) {
                        log.debug("Failed to connect to the HTTP/3 alternative {}:{} of {}, falling back to TCP", route.host(), route.port(), route.origin().getHost(), e);
                    }
                    cache.markBroken(route);
                }
                return connect(pools, route.origin(), rk -> createPool(rk, group), blockHint, preferredScheduler);
            });
    }

    /**
     * Whether {@code Alt-Svc} advertisements can be followed: it is enabled, the client does not
     * already use HTTP/3 for every request, QUIC is available, and the TLS configuration has no
     * hostname verifier, which the QUIC handshake would not apply.
     */
    private boolean followsAltSvc() {
        if (!configuration.isFollowAltSvc() || httpVersion.isHttp3()) {
            return false;
        }
        if (configuration.getSslConfiguration() instanceof AbstractClientSslConfiguration acsc && acsc.getHostnameVerifier() != null) {
            log.warn("Not following Alt-Svc to HTTP/3: the configured hostname verifier is only applied to TCP connections");
            return false;
        }
        if (configuration.getDnsResolutionMode() == HttpClientConfiguration.DnsResolutionMode.NOOP) {
            log.warn("Not following Alt-Svc to HTTP/3: the dns-resolution-mode NOOP does not resolve the addresses of QUIC connections");
            return false;
        }
        boolean quicAvailable;
        try {
            quicAvailable = Quic.isAvailable();
        } catch (LinkageError e) {
            quicAvailable = false;
        }
        if (!quicAvailable) {
            log.warn("Not following Alt-Svc to HTTP/3: the netty QUIC codec is not available");
        }
        return quicAvailable;
    }

    /**
     * The failure of a request whose alternative is no longer used: it is sent over TCP.
     *
     * @param route The route of the alternative
     * @return The failure
     */
    private static UnprocessedRequestException alternativeRetired(AltSvcCache.Route route) {
        return new UnprocessedRequestException(UnprocessedRequestException.Reason.POOL_ACQUIRE,
            "The HTTP/3 alternative " + route.host() + ":" + route.port() + " is no longer used", new AltSvcRetiredException());
    }

    /**
     * Retires the pool of an alternative that is no longer used: requests that wait for it are
     * sent over TCP instead, and its connections close once their requests are done.
     *
     * @param route The route of the alternative
     */
    private void retireAltSvcPool(AltSvcCache.Route route) {
        PoolHolder pool = altSvcPools.get(route.origin());
        if (pool != null && route.equals(pool.altSvcRoute) && altSvcPools.remove(route.origin(), pool)) {
            // before the sweep: a connection that is established after it closes itself
            pool.retired = true;
            pool.pool.shutdown(() -> alternativeRetired(route));
            pool.pool.forEachConnection(c -> ((PoolHolder.ConnectionHolder) c).windDownConnection());
        }
    }

    private <K> ExecutionFlow<PoolHandle> connect(Map<K, PoolHolder> poolMap, K key, Function<K, @Nullable PoolHolder> poolFactory, @Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler) {
        while (true) {
            if (!running.get()) {
                // a request that raced shutdown() must not create a pool that is never shut down
                return ExecutionFlow.error(closedWhileWaiting());
            }
            @Nullable PoolHolder holder = poolMap.computeIfAbsent(key, poolFactory);
            if (holder == null) {
                // the factory declined: the alternative was replaced or retired before its pool was created
                return ExecutionFlow.error(new UnprocessedRequestException(UnprocessedRequestException.Reason.POOL_ACQUIRE,
                    "The HTTP/3 alternative is no longer used", new AltSvcRetiredException()));
            }
            if (!running.get()) {
                // shutdown() ran after the check above and may have missed this pool
                poolMap.remove(key, holder);
                holder.shutdown();
                return ExecutionFlow.error(closedWhileWaiting());
            }
            ExecutionFlow<PoolHandle> flow = holder.acquire(blockHint, preferredScheduler);
            if (flow != null) {
                return flow;
            }
            // the pool retired concurrently because it became unused. Make sure it's gone from
            // the map and try again with a fresh pool.
            poolMap.remove(key, holder);
        }
    }

    /**
     * @return The pools to origins and to their {@code Alt-Svc} alternatives
     */
    private Iterable<PoolHolder> allPools() {
        if (altSvcPools.isEmpty()) {
            return pools.values();
        }
        List<PoolHolder> all = new ArrayList<>(pools.values());
        all.addAll(altSvcPools.values());
        return all;
    }

    /**
     * The QUIC contexts for the connections to {@code Alt-Svc} alternatives, loaded on first use.
     */
    @Nullable
    private SslContextHolder takeQuicContext() {
        synchronized (wsContextLock) {
            if (!quicContextLoaded) {
                quicContextLoaded = true;
                sslContextWrapperQuic.autoLoad();
            }
            return sslContextWrapperQuic.takeRetained();
        }
    }

    /**
     * Builds an {@link SslContext} for the given WebSocket URI if necessary.
     *
     * @return The {@link SslContext} instance, or {@code null} for a {@code ws} URI. Never
     * {@code null} for a {@code wss} URI, that fails instead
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
                // also behind a proxy: the CONNECT or SOCKS tunnel does not terminate TLS for us,
                // so without an SslHandler the upgrade request would go out in plaintext
                if (sslCtx == null) {
                    throw decorate(new HttpClientException("Cannot send WSS request. SSL context is unavailable"));
                }
                return sslCtx;
            } else {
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
     * @return A flow that completes empty once the channel pipeline is set up. If the flow is
     * cancelled before that, the channel is closed
     */
    final ExecutionFlow<@Nullable Void> connectForWebsocket(NettyHttpClient.RequestKey requestKey, NettyWebSocketClientHandler<?> handler) {
        HttpClientException unsupported = checkForwarding(requestKey, ForwardingUse.WEBSOCKET);
        if (unsupported != null) {
            // a local failure, like one of the pipeline setup: not a connect failure of the instance
            return ExecutionFlow.error(new WebSocketSessionException(WEBSOCKET_OPEN_ERROR + unsupported.getMessage(), unsupported));
        }
        DelayedExecutionFlow<@Nullable Void> initial = DelayedExecutionFlow.create();

        ChannelFuture connectFuture = doConnect(requestKey, new CustomizerAwareInitializer() {
            @Override
            protected void initChannel(Channel ch) {
                addLogHandler(ch);

                try {
                    configureProxy(ch.pipeline(), proxy, false);
                    SslContext sslContext = buildWebsocketSslContext(requestKey);
                    if (sslContext != null) {
                        try {
                            addSslHandler(ch.pipeline(), ChannelPipelineCustomizer.HANDLER_SSL, sslContext.newHandler(ch.alloc(), requestKey.getHost(), requestKey.getPort()));
                        } finally {
                            ReferenceCountUtil.release(sslContext);
                        }
                    }
                } catch (Throwable e) {
                    // report the failure instead of letting the channel close with a generic error
                    initial.tryCompleteExceptionally(new WebSocketSessionException(WEBSOCKET_OPEN_ERROR + describe(e), e));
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
                        ch.pipeline().addLast(zlibCodecFactory.newWebSocketClientCompressionHandler(handler.maxFramePayloadLength()));
                    }
                    ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_MICRONAUT_WEBSOCKET_CLIENT, handler);
                    Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION).onInitialPipelineBuilt();
                    // a cancelled connect closes the channel instead of completing
                    if (!initial.isCancelled() && initial.tryComplete(null)) {
                        return;
                    }
                } catch (Throwable e) {
                    initial.tryCompleteExceptionally(new WebSocketSessionException(WEBSOCKET_OPEN_ERROR + describe(e), e));
                }
                // failed
                ch.close();
            }
        }, group);
        withPropagation(connectFuture, future -> {
            if (!future.isSuccess()) {
                initial.tryCompleteExceptionally(future.cause());
            }
        });

        return initial;
    }

    private Proxy resolveProxy(boolean secure, String host, int port) {
        Proxy proxy = configuration.resolveProxy(secure, host, port);
        if (hasAddressPolicy() && proxy.type() != Proxy.Type.DIRECT) {
            throw new ConfigurationException("An HTTP client address policy cannot be enforced through a proxy");
        }
        return proxy;
    }

    /**
     * Adds the handlers of the proxy that the connection goes through, if any.
     *
     * @param pipeline    The pipeline
     * @param proxy       The proxy, as resolved by {@link #doConnect}
     * @param forwardable Whether the connection can be forwarded by an HTTP proxy in the forward
     *                    mode: a plaintext HTTP/1.1 connection that is not for a websocket. When it
     *                    cannot, but the proxy is one, the setup fails: the request was checked
     *                    against an earlier answer of the proxy selector
     */
    private void configureProxy(ChannelPipeline pipeline, Proxy proxy, boolean forwardable) {
        if (Proxy.NO_PROXY.equals(proxy)) {
            return;
        }
        if (isForwarding(proxy) && !forwardable) {
            throw decorate(new HttpClientException("Cannot open this connection through an HTTP proxy in the forward proxy mode, which only supports http requests over HTTP/1.1. The proxy selector chose the proxy after the request was checked against another choice"));
        }
        Proxy.Type proxyType = proxy.type();
        SocketAddress proxyAddress = proxy.address();
        String username = configuration.getProxyUsername().orElse(null);
        String password = configuration.getProxyPassword().orElse(null);

        if (proxyAddress instanceof InetSocketAddress isa) {
            if (proxyType == Proxy.Type.HTTP) {
                addProxySslHandler(pipeline, isa);
            }
            if (isForwarding(proxy)) {
                // the connection goes to the proxy itself, see doConnect. The requests are
                // rewritten once the HTTP codec is in place, see addForwardProxyHandler
                return;
            }
            if (isa.isUnresolved()) {
                proxyAddress = new InetSocketAddress(isa.getHostString(), isa.getPort());
            }
        } else if (isForwarding(proxy)) {
            return;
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

    /**
     * @param proxy The proxy that a target is connected to through
     * @return Whether requests are forwarded to this proxy, as opposed to tunnelled through it
     * with {@code CONNECT}: it is an HTTP proxy, and the {@link HttpClientConfiguration#getProxyMode() proxy mode}
     * is {@link HttpProxyMode#FORWARD}
     */
    private boolean isForwarding(Proxy proxy) {
        return proxy.type() == Proxy.Type.HTTP && configuration.getProxyMode() == HttpProxyMode.FORWARD;
    }

    /**
     * Checks that a request to the given target can be sent, when it goes through an HTTP proxy
     * in the forward mode: the forward mode only supports {@code http} requests over HTTP/1.1
     * that do not switch protocols. A target that the proxy selector connects to directly or
     * through a SOCKS proxy is not affected. An {@code https} request of an HTTP/3 client is not
     * checked here: opening its connection fails when any proxy applies.
     *
     * @param requestKey The target
     * @param use        What the connection is for
     * @return The failure of the request, or {@code null} if it can be sent
     */
    private @Nullable HttpClientException checkForwarding(NettyHttpClient.RequestKey requestKey, ForwardingUse use) {
        if (configuration.getProxyMode() != HttpProxyMode.FORWARD
            // sent over QUIC: opening the connection fails if a proxy applies, in either proxy mode
            || requestKey.isSecure() && httpVersion.isHttp3() && use != ForwardingUse.WEBSOCKET
            || !isForwarding(configuration.resolveProxy(requestKey.isSecure(), requestKey.getHost(), requestKey.getPort()))) {
            return null;
        }
        String what;
        if (use == ForwardingUse.WEBSOCKET) {
            what = "Cannot open a " + (requestKey.isSecure() ? "wss" : "ws") + " websocket";
        } else if (requestKey.isSecure()) {
            what = "Cannot send an https request";
        } else if (use == ForwardingUse.UPGRADE) {
            what = "Cannot send a request that asks to switch protocols";
        } else if (httpVersion.getPlaintextMode() != HttpVersionSelection.PlaintextMode.HTTP_1) {
            what = "Cannot send an http request over HTTP/2 without TLS (" + httpVersion.getPlaintextMode() + ")";
        } else {
            return null;
        }
        return decorate(new HttpClientException(what + " through an HTTP proxy in the forward proxy mode, which only supports http requests over HTTP/1.1. Use the tunnel proxy mode instead"));
    }

    /**
     * What a connection is for, see {@link #checkForwarding}.
     */
    private enum ForwardingUse {
        /**
         * A request.
         */
        REQUEST,
        /**
         * A request that asks to switch protocols.
         */
        UPGRADE,
        /**
         * A websocket.
         */
        WEBSOCKET,
    }

    /**
     * Adds the {@link ForwardProxyRequestHandler} to a plaintext HTTP/1.1 connection, when it
     * goes to an HTTP proxy in the forward mode. Must be called after the HTTP codec is added.
     *
     * @param pipeline   The pipeline
     * @param requestKey The target
     * @param proxy      The proxy, as resolved by {@link #doConnect}
     */
    private void addForwardProxyHandler(ChannelPipeline pipeline, NettyHttpClient.RequestKey requestKey, Proxy proxy) {
        if (requestKey.isSecure() || !isForwarding(proxy)) {
            return;
        }
        String username = configuration.getProxyUsername().orElse(null);
        String password = configuration.getProxyPassword().orElse(null);
        String authorization = null;
        if (StringUtils.isNotEmpty(username) && StringUtils.isNotEmpty(password)) {
            // like the CONNECT request of the HttpProxyHandler
            authorization = "Basic " + Base64.getEncoder().encodeToString((username + ':' + password).getBytes(StandardCharsets.UTF_8));
        }
        pipeline.addAfter(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, HANDLER_HTTP_PROXY_FORWARD,
            new ForwardProxyRequestHandler(ForwardProxyRequestHandler.origin(requestKey), authorization));
    }

    /**
     * @return The TLS configuration of the connection to an HTTP proxy, or {@code null} when the
     * client connects to the proxy in plaintext
     */
    @Nullable
    private SslConfiguration proxySslConfiguration() {
        return configuration.getProxySslConfiguration().filter(SslConfiguration::isEnabled).orElse(null);
    }

    /**
     * Adds the TLS handler of the connection to an HTTP proxy, when one is configured, ahead of
     * the proxy handler, so that the {@code CONNECT} request and everything tunnelled after it
     * travel inside it.
     *
     * @param pipeline     The pipeline
     * @param proxyAddress The address of the proxy, which the proxy certificate is checked against
     */
    private void addProxySslHandler(ChannelPipeline pipeline, InetSocketAddress proxyAddress) {
        SslConfiguration proxySsl = proxySslConfiguration();
        if (proxySsl == null) {
            return;
        }
        SslContextHolder holder = sslContextWrapperProxy.takeRetained();
        if (holder == null) {
            throw decorate(new HttpClientException("Cannot connect to the proxy over TLS. The proxy SSL context is unavailable"));
        }
        try {
            SslContext sslContext = Objects.requireNonNull(holder.sslContext());
            SslHandler sslHandler = sslContext.newHandler(pipeline.channel().alloc(), proxyAddress.getHostString(), proxyAddress.getPort());
            addSslHandler(pipeline, ChannelPipelineCustomizer.HANDLER_HTTP_PROXY_SSL, sslHandler, proxySsl);
            // the handlers of the target TLS, such as ALPN and the host name verifier, only wait
            // for the handshake with the target
            pipeline.addLast(new ProxyHandshakeEventFilter());
        } finally {
            holder.release();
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

    private Http2Settings initialSettings() {
        Http2Settings defaultSettings = Http2Settings.defaultSettings();
        // we don't handle pushed streams. Http2MultiplexHandler does not create a channel for them
        // and never releases their frames
        defaultSettings.pushEnabled(false);

        HttpClientConfiguration.Http2ClientConfiguration http2Configuration = configuration.getHttp2Configuration();
        defaultSettings.maxHeaderListSize(http2Configuration == null
            ? HttpClientConfiguration.Http2ClientConfiguration.DEFAULT_MAX_HEADER_LIST_SIZE
            : http2Configuration.getMaxHeaderListSize());
        // Boxed on both arms: a conditional that mixes int and Integer is an int, and would unbox a
        // configuration that leaves the window unset rather than leave the protocol default in place.
        Integer initialWindowSize = http2Configuration == null
            ? Integer.valueOf(HttpClientConfiguration.Http2ClientConfiguration.DEFAULT_INITIAL_WINDOW_SIZE)
            : http2Configuration.getInitialWindowSize();
        if (initialWindowSize != null) {
            defaultSettings.initialWindowSize(initialWindowSize);
        }
        return defaultSettings;
    }

    /**
     * Add the frame codec and, right after it, the handler that raises the receive window of the
     * connection as a whole. {@code SETTINGS_INITIAL_WINDOW_SIZE} only sets the window of each
     * stream; the connection window starts at the protocol default and is raised with a
     * {@code WINDOW_UPDATE} on stream 0.
     *
     * @param pipeline   The pipeline to add to
     * @param frameCodec The frame codec, built by {@link #makeFrameCodec()}
     */
    private void addFrameCodec(ChannelPipeline pipeline, Http2FrameCodec frameCodec) {
        HttpClientConfiguration.Http2ClientConfiguration http2Configuration = configuration.getHttp2Configuration();
        pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_CONNECTION, frameCodec);
        pipeline.addLast(new Http2ConnectionWindow(frameCodec, Http2ConnectionWindow.effectiveWindowSize(
            initialSettings(),
            http2Configuration == null ? null : http2Configuration.getInitialConnectionWindowSize())));
    }

    private Http2FrameCodec makeFrameCodec() {
        Http2FrameCodecBuilder builder = Http2FrameCodecBuilder.forClient()
            .initialSettings(initialSettings());

        configuration.getLogLevel().ifPresent(logLevel -> {
            try {
                final LogLevel nettyLevel = toNettyLogLevel(logLevel);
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

    private static SslHandler configureSslHandler(SslHandler sslHandler, SslConfiguration ssl) {
        sslHandler.setHandshakeTimeoutMillis(ssl.getHandshakeTimeout().toMillis());
        SSLEngine engine = sslHandler.engine();
        SSLParameters params = engine.getSSLParameters();
        // set it either way: the engine of a client context may already check the host name
        params.setEndpointIdentificationAlgorithm(
            !(ssl instanceof AbstractClientSslConfiguration acsc) || acsc.isEndpointIdentification() ? "HTTPS" : null);
        engine.setSSLParameters(params);
        return sslHandler;
    }

    private void addSslHandler(ChannelPipeline pipeline, @Nullable String name, SslHandler sslHandler) {
        addSslHandler(pipeline, name, sslHandler, configuration.getSslConfiguration());
    }

    private static void addSslHandler(ChannelPipeline pipeline, @Nullable String name, SslHandler sslHandler, SslConfiguration ssl) {
        pipeline.addLast(name, configureSslHandler(sslHandler, ssl));
        if (ssl instanceof AbstractClientSslConfiguration acsc && acsc.getHostnameVerifier() != null) {
            pipeline.addLast(new HostnameVerifierHandler(acsc.getHostnameVerifier(), sslHandler.engine()));
        }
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
            pipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_DECODER, new ResponseContentDecompressor(zlibCodecFactory));
        }
    }

    private void addLogHandler(Channel ch) {
        configuration.getLogLevel().ifPresent(logLevel -> {
            try {
                final LogLevel nettyLevel = toNettyLogLevel(logLevel);
                ch.pipeline().addLast(new LoggingHandler(NettyHttpClient.class, nettyLevel));
            } catch (IllegalArgumentException e) {
                throw decorate(new HttpClientException("Unsupported log level: " + logLevel));
            }
        });
    }

    /**
     * @param logLevel The Micronaut log level
     * @return The Netty log level
     * @throws IllegalArgumentException If Netty has no such level
     */
    static LogLevel toNettyLogLevel(io.micronaut.logging.LogLevel logLevel) {
        return switch (logLevel) {
            case TRACE -> LogLevel.TRACE;
            case DEBUG -> LogLevel.DEBUG;
            case INFO -> LogLevel.INFO;
            case WARN -> LogLevel.WARN;
            case ERROR -> LogLevel.ERROR;
            default -> throw new IllegalArgumentException("Unsupported log level: " + logLevel);
        };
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
            SocketAddress localAddress = qsc.parent().localSocketAddress();
            if (localAddress != null) {
                path = path.replace("{localAddress}", resolveIfNecessary(localAddress));
            }
            SocketAddress remoteAddress = qsc.parent().remoteSocketAddress();
            if (remoteAddress != null) {
                path = path.replace("{remoteAddress}", resolveIfNecessary(remoteAddress));
            }
        }
        path = path.replace("{random}", Long.toHexString(ThreadLocalRandom.current().nextLong()));
        path = path.replace("{timestamp}", Instant.now().toString());

        path = path.replace(':', '_'); // for windows

        log.warn("Logging *full* request data, as configured. This will contain sensitive information! Path: '{}'", path);

        try {
            PcapWriteHandler.Builder builder = PcapWriteHandler.builder();

            if (udpBootstrap != null && ch instanceof QuicStreamChannel qsc
                && qsc.parent().localSocketAddress() instanceof InetSocketAddress localAddress
                && qsc.parent().remoteSocketAddress() instanceof InetSocketAddress remoteAddress) {
                builder.forceTcpChannel(localAddress, remoteAddress, true);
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
                    ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
                    connectionHolder.init(null); // server settings not known yet with prior knowledge
                    ctx.pipeline().remove(ctx.name());
                }
            });
        } else {
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_HTTP2_SETTINGS, new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    if (msg instanceof Http2SettingsFrame settingsFrame) {
                        ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_HTTP2_SETTINGS);
                        ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
                        connectionHolder.init(settingsFrame.settings());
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
                if (msg instanceof Http2SettingsFrame settingsFrame) {
                    connectionHolder.onRemoteSettings(settingsFrame.settings());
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
         * The proxy the connection goes through, set by {@link #doConnect}.
         */
        Proxy proxy = Proxy.NO_PROXY;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            // before the pipeline is built, so that the tracker stays first
            TransportWriteTracker.addFirst(ctx.pipeline());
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
        @Nullable
        private final String retainedIdentity;

        AdaptiveAlpnChannelInitializer(PoolHolder pool,
                                       Supplier<@Nullable SslContext> sslContext,
                                       String host,
                                       int port,
                                       @Nullable String retainedIdentity) {
            this.pool = pool;
            this.sslContext = sslContext;
            this.host = host;
            this.port = port;
            this.retainedIdentity = retainedIdentity;
        }

        /**
         * @param ch The channel
         */
        @Override
        protected void initChannel(Channel ch) {
            NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            configureProxy(ch.pipeline(), proxy, false);

            SslContext sslContext = this.sslContext.get();
            if (sslContext != null) {
                try {
                    addSslHandler(ch.pipeline(), ChannelPipelineCustomizer.HANDLER_SSL, sslContext.newHandler(ch.alloc(), host, port));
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
                            // the first SslHandler is the one of the proxy, when TLS to the proxy is on
                            if (ctx.pipeline().get(ChannelPipelineCustomizer.HANDLER_SSL) instanceof SslHandler targetSsl) {
                                protocol = Objects.requireNonNullElse(targetSsl.applicationProtocol(), ApplicationProtocolNames.HTTP_1_1);
                            }
                            if (ApplicationProtocolNames.HTTP_2.equals(protocol)) {
                                addFrameCodec(ctx.pipeline(), makeFrameCodec());
                                Channel ch1 = ctx.channel();
                                initHttp2(pool, ch1, channelCustomizer, false);
                            } else if (ApplicationProtocolNames.HTTP_1_1.equals(protocol)) {
                                initHttp1(ctx.channel());
                                pool.new Http1ConnectionHolder(ch, channelCustomizer, retainedIdentity).init(false);
                                ctx.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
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

            configureProxy(ch.pipeline(), proxy, false);

            Http2FrameCodec frameCodec = makeFrameCodec();

            HttpClientCodec sourceCodec = new HttpClientCodec(
                configuration.getMaxInitialLineLength(),
                configuration.getMaxHeaderSize(),
                configuration.getMaxChunkSize());
            Http2ClientUpgradeCodec upgradeCodec = new Http2ClientUpgradeCodec(frameCodec,
                new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel ch) throws Exception {
                        addFrameCodec(ch.pipeline(), frameCodec);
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

            configureProxy(ch.pipeline(), proxy, false);
            addFrameCodec(ch.pipeline(), makeFrameCodec());
            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR, pool.initialErrorHandler);
            initHttp2(pool, ch, connectionCustomizer, true);

            connectionCustomizer.onInitialPipelineBuilt();
        }
    }

    private final class Http3ChannelInitializer extends ChannelOutboundHandlerAdapter {
        private final PoolHolder pool;

        /**
         * The host the TLS handshake authenticates.
         */
        private final String host;
        private final int port;
        /**
         * The address to connect to: the origin, or its {@code Alt-Svc} alternative.
         */
        private final String remoteHost;
        private final int remotePort;
        private final Supplier<@Nullable SslContextHolder> contexts;
        /**
         * How long the connection may take to be established before it is closed, or
         * {@code null} for no limit.
         */
        @Nullable
        private final Duration establishTimeout;

        @Nullable
        private NettyClientCustomizer bootstrappedCustomizer;

        Http3ChannelInitializer(PoolHolder pool, String host, int port) {
            this(pool, host, port, host, port, sslContextWrapper::takeRetained, null);
        }

        Http3ChannelInitializer(PoolHolder pool, String host, int port, String remoteHost, int remotePort, Supplier<@Nullable SslContextHolder> contexts, @Nullable Duration establishTimeout) {
            this.pool = pool;
            this.host = host;
            this.port = port;
            this.remoteHost = remoteHost;
            this.remotePort = remotePort;
            this.contexts = contexts;
            this.establishTimeout = establishTimeout;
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

        private void initChannel(Channel ch) {
            NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);

            insertPcapLoggingHandlerLazy(ch, "outer");

            SslContextHolder contextHolder = contexts.get();
            if (contextHolder == null) {
                throw decorate(new HttpClientException("Cannot send HTTP/3 request. The QUIC SSL context is unavailable"));
            }
            QuicSslContext quicSslContext = Objects.requireNonNull(contextHolder.quicSslContext());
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

            channelCustomizer.onInitialPipelineBuilt();

            if (establishTimeout != null) {
                // a QUIC handshake gets no answer from an address that does not serve QUIC. Close
                // the datagram channel, which reports the failure to the pool, rather than
                // keeping it open
                schedule(ch.eventLoop(), () -> {
                    if (ch.pipeline().get(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR) != null) {
                        InitialConnectionErrorHandler.setFailureCause(ch, new ConnectTimeoutException("QUIC connection to " + remoteHost + ":" + remotePort + " was not established within " + establishTimeout.toMillis() + "ms"));
                        ch.close();
                    }
                }, establishTimeout);
            }

            // a resolver of the event loop of the channel: the DNS group requires an event loop, and the
            // resolver of the group is owned by the group, which closes it
            //noinspection AutoCloseableResource
            AddressResolver<? extends SocketAddress> resolver = resolverGroup.getResolver(ch.eventLoop());
            // the lookup of a name blocks for the JDK resolver, so the resolution is started on a worker, not on
            // the event loop, which also runs the QUIC fallback timer. The DNS resolver moves its queries to its loop
            Runnable lookup = () -> {
                Future<? extends SocketAddress> resolution = resolver.resolve(InetSocketAddress.createUnresolved(remoteHost, remotePort));
                resolution.addListener(f -> ch.eventLoop().execute(() -> {
                    if (!resolution.isSuccess()) {
                        InitialConnectionErrorHandler.setFailureCause(ch, resolution.cause());
                        ch.close();
                        return;
                    }
                    SocketAddress address = resolution.getNow();
                    if (address instanceof InetSocketAddress isa && isa.isUnresolved()) {
                        if (establishTimeout != null) {
                            // a resolver that leaves the resolution to the transport. The datagram
                            // transport does not resolve, and resolving here would block the event
                            // loop on a name that an Alt-Svc header chose
                            InitialConnectionErrorHandler.setFailureCause(ch, new UnknownHostException("The resolver of the client did not resolve the HTTP/3 alternative " + remoteHost));
                            ch.close();
                            return;
                        }
                        // h3-only mode: the host comes from the configuration of the client
                        address = new InetSocketAddress(remoteHost, remotePort);
                    }
                    connectQuic(ch, address, channelCustomizer);
                }));
            };
            try {
                lookupExecutor().execute(lookup);
            } catch (RejectedExecutionException e) {
                // the lookups are bounded, see MAX_RESOLUTION_THREADS: the alternative fails as one that does not connect
                InitialConnectionErrorHandler.setFailureCause(ch, e);
                ch.close();
            }
        }

        /**
         * Runs a task on an event loop of the client after a delay.
         */
        private static void schedule(EventExecutor executor, Runnable task, Duration delay) {
            executor.schedule(task, delay.toNanos(), TimeUnit.NANOSECONDS);
        }

        private void connectQuic(Channel ch, SocketAddress remoteAddress, NettyClientCustomizer channelCustomizer) {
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
                                        SSLEngine engine = quicChannel.sslEngine();
                                        String protocol = engine == null ? null : engine.getApplicationProtocol();
                                        if (establishTimeout != null && !AltSvcCache.PROTOCOL_HTTP_3.equals(protocol)) {
                                            // an alternative must speak the advertised protocol, RFC 7838 section 2.4
                                            InitialConnectionErrorHandler.setFailureCause(ch, new HttpClientException("The HTTP/3 alternative " + remoteHost + ":" + remotePort + " negotiated protocol '" + protocol + "' instead of 'h3'"));
                                            ReferenceCountUtil.release(msg);
                                            ch.close();
                                            return;
                                        }
                                        ch.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
                                        quicChannel.attr(ALT_SVC_STATE).set(AltSvcState.ESTABLISHED);
                                        pool.new Http3ConnectionHolder(ch, quicChannel, channelCustomizer).init(null);
                                    }
                                    super.channelRead(ctx, msg);
                                }

                                @Override
                                public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
                                    ch.pipeline().remove(ChannelPipelineCustomizer.HANDLER_INITIAL_ERROR);
                                    ch.close();
                                    pool.connectionFailed(ctx.channel().eventLoop(), cause);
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
                .remoteAddress(remoteAddress)
                .localAddress(ch.localAddress())
                .connect()
                .addListener((GenericFutureListener<Future<QuicChannel>>) future -> {
                    // the datagram channel only serves this QUIC connection. Before the settings
                    // frame arrives there is no Http3ConnectionHolder to close it, so tie it to
                    // the QUIC channel here. While HANDLER_INITIAL_ERROR is still in the
                    // pipeline, closing the datagram channel also reports the failure to the pool
                    if (future.isSuccess()) {
                        QuicChannel quicChannel = future.getNow();
                        quicChannel.closeFuture().addListener(f -> {
                            AltSvcCache.Route route = pool.altSvcRoute;
                            if (route != null && altSvcCache != null && quicChannel.attr(ALT_SVC_STATE).get() == AltSvcState.ESTABLISHED) {
                                // an alternative whose connection closed before it served any
                                // response would fail every request until its max age runs out
                                altSvcCache.markBroken(route);
                            }
                            ch.close();
                        });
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
        /**
         * The response handler installed once in the pipeline of {@link #channel} as
         * {@link ChannelPipelineCustomizer#HANDLER_MICRONAUT_HTTP_RESPONSE}, shared by all
         * requests on it.
         */
        final Http1ResponseHandler responseHandler;
        /**
         * The {@link TransportWriteTracker} of the connection, found once per connection rather
         * than once per request.
         */
        @Nullable
        final TransportWriteTracker writeTracker;

        boolean released = false;

        private final ResourceLeakTracker<PoolHandle> tracker = LEAK_DETECTOR.get().track(this);

        PoolHandle(boolean http2, Channel channel, Http1ResponseHandler responseHandler, @Nullable TransportWriteTracker writeTracker) {
            this.http2 = http2;
            this.channel = channel;
            this.responseHandler = responseHandler;
            this.writeTracker = writeTracker;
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
         * The {@code Alt-Svc} alternative this pool connects to over HTTP/3 instead of the
         * origin, or {@code null} for a pool of connections to the origin.
         */
        private final AltSvcCache.@Nullable Route altSvcRoute;
        /**
         * Reads the {@code Alt-Svc} header fields of the responses of the origin, or
         * {@code null} when they are not followed.
         */
        @Nullable
        private final AltSvcObserver altSvcObserver;
        /**
         * Set by {@link #shutdown(List)}.
         */
        private volatile boolean shutDown;
        /**
         * Set by {@link #retireAltSvcPool(AltSvcCache.Route)} before the connections are swept, so
         * that a connection that is established after the sweep is closed too.
         */
        private volatile boolean retired;

        /**
         * {@link ChannelHandler} that is added to a connection to report failures during
         * handshakes. It's removed once the connection is established and processes requests.
         */
        private final InitialConnectionErrorHandler initialErrorHandler = new InitialConnectionErrorHandler() {
            @Override
            protected void onNewConnectionFailure(EventLoop eventLoop, @Nullable Throwable cause) throws Exception {
                connectionFailed(eventLoop, cause);
            }
        };

        PoolHolder(NettyHttpClient.RequestKey requestKey, Iterable<? extends EventExecutor> group) {
            this(requestKey, null, group);
        }

        PoolHolder(NettyHttpClient.RequestKey requestKey, AltSvcCache.@Nullable Route altSvcRoute, Iterable<? extends EventExecutor> group) {
            this.requestKey = requestKey;
            this.altSvcRoute = altSvcRoute;
            this.altSvcObserver = altSvcCache != null && requestKey.isSecure() ? new AltSvcObserver(altSvcCache, requestKey, altSvcRoute) : null;
            this.pool = switch (configuration.getConnectionPoolConfiguration().getVersion()) {
                case V4_0 -> new Pool40(this, log, configuration.getConnectionPoolConfiguration(), (EventLoopGroup) group);
                case V4_9 -> new Pool49(this, log, configuration.getConnectionPoolConfiguration(), group);
            };
        }

        /**
         * @return How long a QUIC connection to an alternative may take to be established: the
         * connect timeout, but no more than {@link #DEFAULT_ALT_SVC_CONNECT_TIMEOUT}, because the
         * requests that try an alternative on a network that drops UDP wait that long before they
         * fall back to TCP. A connect timeout of zero disables the timeout of TCP connections, but an
         * alternative that does not answer always needs a limit, so the default applies then
         */
        private Duration altSvcConnectTimeout() {
            return configuration.getConnectTimeout()
                .filter(timeout -> !timeout.isNegative() && !timeout.isZero() && timeout.compareTo(DEFAULT_ALT_SVC_CONNECT_TIMEOUT) < 0)
                .orElse(DEFAULT_ALT_SVC_CONNECT_TIMEOUT);
        }

        /**
         * Acquire a connection from this pool.
         *
         * @param blockHint          Optional information about what threads are blocked for this
         *                           connection request
         * @param preferredScheduler Reference to set to the preferred scheduler
         * @return The flow that completes with the connection, or {@code null} if this pool has
         * been retired and a new pool must be used instead
         */
        @Nullable
        ExecutionFlow<PoolHandle> acquire(@Nullable BlockHint blockHint, @Nullable AtomicReference<ScheduledExecutorService> preferredScheduler) {
            Pool.PendingRequest sink = pool.createPendingRequest(blockHint);
            if (sink == null) {
                return null;
            }
            sink.dispatch();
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
            return NettyHttpClient.connectError(error);
        }

        /**
         * Reports that a new connection could not be established. The failure of a QUIC
         * connection to an {@code Alt-Svc} alternative is wrapped in an
         * {@link AltSvcConnectException}, so that only it marks the alternative broken, and not
         * other failures that the pool reports the same way.
         *
         * @param eventLoop The event loop of the connection
         * @param cause     The failure, if known
         */
        void connectionFailed(EventLoop eventLoop, @Nullable Throwable cause) throws Exception {
            pool.onNewConnectionFailure(eventLoop, altSvcRoute == null ? cause : new AltSvcConnectException(cause));
        }

        @Override
        public void onPoolRetired() {
            // two-arg remove, so that a newer pool for the same key is not removed
            if (altSvcRoute != null) {
                altSvcPools.remove(requestKey, this);
            } else {
                pools.remove(requestKey, this);
            }
        }

        @Override
        public void openNewConnection(EventLoop eventLoop) {
            if (shutDown) {
                // the pool reserved this connection before it shut down: it fails one waiting
                // request with this error and undoes the reservation
                throw closedWhileWaiting();
            }
            String client = retainedClient;
            if (client != null) {
                Channel retained = Objects.requireNonNull(retainedConnections).adopt(client, requestKey, eventLoop);
                if (retained != null) {
                    if (eventLoop.inEventLoop()) {
                        adoptOrConnect(retained, eventLoop, client);
                    } else {
                        eventLoop.execute(() -> adoptOrConnect(retained, eventLoop, client));
                    }
                    return;
                }
            }
            connectNew(eventLoop);
        }

        /**
         * Pools an idle connection of a client of the same configuration, which {@link RetainedClientConnections} kept
         * with the transport's handlers only, after adding this client's: the connection the pool asked for. A
         * connection closed meanwhile is replaced by a new one, and so is one whose identity is no longer the
         * client's: a {@link ConnectionManager#refresh()} since it was taken back changed the settings that its
         * handshake would have been held to.
         *
         * @param identity The identity under which the connection was kept, which it keeps in this pool
         */
        private void adoptOrConnect(Channel channel, EventLoop eventLoop, String identity) {
            if (!channel.isActive() || channel.eventLoop() != eventLoop || !identity.equals(retainedClient)) {
                channel.close();
                connectNew(eventLoop);
                return;
            }
            TransportWriteTracker.addFirst(channel.pipeline());
            initHttp1(channel);
            new Http1ConnectionHolder(channel, clientCustomizer.specializeForChannel(channel, NettyClientCustomizer.ChannelRole.CONNECTION), identity).init(true);
        }

        private void connectNew(EventLoop eventLoop) {
            ChannelFuture channelFuture = openConnectionFuture(eventLoop);
            withPropagation(channelFuture, future -> {
                if (!future.isSuccess()) {
                    connectionFailed(eventLoop, future.cause());
                }
            });
        }

        private ChannelFuture openConnectionFuture(EventLoop eventLoop) {
            // the identity of the settings the connection is made with, read before its TLS context
            String identity = retainedClient;
            CustomizerAwareInitializer initializer;
            if (requestKey.isSecure()) {
                if (httpVersion.isHttp3() || altSvcRoute != null) {
                    // QUIC cannot be tunneled through an HTTP or SOCKS proxy. Fail instead of connecting
                    // directly. An Alt-Svc route is only picked when no proxy applies.
                    if (altSvcRoute == null && configuration.resolveProxy(true, requestKey.getHost(), requestKey.getPort()).type() != Proxy.Type.DIRECT) {
                        throw decorate(new HttpClientException("HTTP/3 is not supported through a proxy, but a proxy is configured for " + requestKey.getHost() + ":" + requestKey.getPort()));
                    }
                    Http3ChannelInitializer channelInitializer = altSvcRoute == null ?
                        new Http3ChannelInitializer(this, requestKey.getHost(), requestKey.getPort()) :
                        new Http3ChannelInitializer(this, requestKey.getHost(), requestKey.getPort(),
                            altSvcRoute.host(), altSvcRoute.port(), ConnectionManager.this::takeQuicContext, altSvcConnectTimeout());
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
                    requestKey.getPort(),
                    identity
                );
            } else {
                initializer = switch (httpVersion.getPlaintextMode()) {
                    case HTTP_1 -> new CustomizerAwareInitializer() {
                        @Override
                        protected void initChannel(Channel ch) throws Exception {
                            insertPcapLoggingHandlerLazy(ch, "outer");
                            configureProxy(ch.pipeline(), proxy, true);
                            initHttp1(ch);
                            addForwardProxyHandler(ch.pipeline(), requestKey, proxy);
                            ch.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_ACTIVITY_LISTENER, new ActivityHandler() {
                                @Override
                                public void channelActive0(ChannelHandlerContext ctx) throws Exception {
                                    ctx.pipeline().remove(this);
                                    NettyClientCustomizer channelCustomizer = Objects.requireNonNull(bootstrappedCustomizer).specializeForChannel(ch, NettyClientCustomizer.ChannelRole.CONNECTION);
                                    new Http1ConnectionHolder(ch, channelCustomizer, identity).init(true);
                                }
                            });
                        }
                    };
                    case H2C -> new Http2UpgradeInitializer(this);
                    case H2C_PRIOR_KNOWLEDGE -> new Http2PriorKnowledgeInitializer(this);
                };
            }
            return doConnect(requestKey, initializer, eventLoop);
        }

        public void shutdown() {
            shutdown(new ArrayList<>());
        }

        /**
         * Closes a connection that was established after {@link #shutdown(List)}, e.g. one that
         * was still connecting: it is not among the connections that were closed, and no request
         * is left to use it.
         *
         * @param holder The established connection
         */
        private void closeIfShutDown(ConnectionHolder holder) {
            if (shutDown || retired) {
                holder.windDownConnection();
            }
        }

        /**
         * Closes the connections, or offers the idle ones to {@link RetainedClientConnections}.
         *
         * @param retaining Receives the tasks that offer them, on their event loops
         */
        synchronized void shutdown(List<Future<?>> retaining) {
            if (shutDown) {
                // a request that raced ConnectionManager.shutdown() may shut the pool down again
                return;
            }
            shutDown = true;
            // before the connections close: a waiting request must not get a new connection
            pool.shutdown(ConnectionManager::closedWhileWaiting);
            boolean retain = retainedClient != null && customizersEmpty();
            pool.forEachConnection(c -> {
                if (retain && c instanceof Http1ConnectionHolder http1) {
                    Future<?> offered = http1.retainOrClose();
                    if (offered != null) {
                        retaining.add(offered);
                    }
                } else {
                    ((ConnectionHolder) c).channel.close();
                }
            });
        }

        /**
         * Base class for one HTTP1/HTTP2 connection.
         */
        abstract sealed class ConnectionHolder implements Pool.ResizerConnection {
            final Channel channel;
            /**
             * The event loop of the channel, taken once: it is the same for the life of the connection.
             */
            final EventLoop eventLoop;
            final NettyClientCustomizer connectionCustomizer;
            /**
             * Future for the scheduled task that runs when the configured time-to-live for the
             * connection passes.
             */
            @Nullable
            ScheduledFuture<?> ttlFuture;
            volatile boolean windDownConnection = false;
            /**
             * {@link io.netty.util.concurrent.Ticker} time at which the last request on this
             * connection finished, or the connection was established if there was no request yet.
             * Used for the pool idle timeout.
             */
            private volatile long idleSince;
            /**
             * The next scheduled pool idle timeout check.
             */
            @Nullable
            private ScheduledFuture<?> idleFuture;

            @Nullable
            private ReadTimeoutHandler readTimeoutHandler;
            @Nullable
            private TransportWriteTracker writeTracker;
            /**
             * Set after {@link #writeTracker}, so that a thread that sees it also sees the tracker.
             */
            private volatile boolean writeTrackerFound;

            ConnectionHolder(Channel channel, NettyClientCustomizer connectionCustomizer) {
                this.channel = channel;
                // the event loop belongs to the group of the channel, which closes it
                //noinspection AutoCloseableResource
                this.eventLoop = channel.eventLoop();
                this.connectionCustomizer = connectionCustomizer;
            }

            /**
             * The {@link TransportWriteTracker} of this connection. It stays in the pipeline for
             * the lifetime of the connection, so it is looked up for the first request only.
             *
             * @param requestChannel The channel of a request on this connection
             * @return The tracker, or {@code null} if the connection has none
             */
            @Nullable
            final TransportWriteTracker writeTracker(Channel requestChannel) {
                if (!writeTrackerFound) {
                    writeTracker = TransportWriteTracker.find(requestChannel);
                    writeTrackerFound = true;
                }
                return writeTracker;
            }

            /**
             * Whether the connection's request is customized at all: without a customizer there is
             * nothing to track for {@link NettyClientCustomizer#onRequestPipelineBuilt()}. Checked
             * per request, since customizers may be added to the client later.
             *
             * @return {@code true} if the customizer of this connection has no members
             */
            final boolean connectionCustomizerEmpty() {
                return connectionCustomizer instanceof AbstractCompositeCustomizer<?, ?> composite && composite.isEmpty();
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
                // read timeout handles timeouts *during* a request. The requests of an HTTP/2
                // connection have one each, on their streams, see StreamReadTimeoutHandler
                configuration.getReadTimeout()
                    .filter(dur -> this instanceof Http1ConnectionHolder)
                    .ifPresent(dur -> {
                        ReadTimeoutHandler readTimeoutHandler = new ReadTimeoutHandler(dur.toNanos(), TimeUnit.NANOSECONDS) {
                            @Override
                            protected void readTimedOut(ChannelHandlerContext ctx) {
                                if (hasLiveRequests() && ctx.channel().attr(RequestReadIdleTimeoutHandler.SUSPENDS_CONNECTION_READ_TIMEOUT).get() == null) { // unless an exchange suspends it
                                    windDownConnection = true;
                                    ctx.fireExceptionCaught(ReadTimeoutException.INSTANCE);
                                    ctx.close();
                                }
                            }
                        };
                        this.readTimeoutHandler = readTimeoutHandler;
                        channel.pipeline().addBefore(before, ChannelPipelineCustomizer.HANDLER_READ_TIMEOUT, readTimeoutHandler);
                    });
                // pool idle timeout happens *outside* a request. It counts from the end of the last
                // request and not from the last read: reads between requests, e.g. HTTP/2 pings, do
                // not make the connection any less idle
                configuration.getConnectionPoolIdleTimeout()
                    .filter(Duration::isPositive)
                    .ifPresent(dur -> {
                        // same minimum as netty's idle handlers, so that a tiny timeout does not
                        // keep the event loop busy with checks while a request is running
                        long timeoutNanos = Math.max(dur.toNanos(), TimeUnit.MILLISECONDS.toNanos(1));
                        markIdle();
                        scheduleIdleCheck(timeoutNanos, timeoutNanos);
                    });
                configuration.getConnectTtl().ifPresent(ttl ->
                    ttlFuture = eventLoop.schedule(this::windDownConnection, ttl.toNanos(), TimeUnit.NANOSECONDS));
                channel.pipeline().addBefore(before, HANDLER_CONNECTION_CLEANER, new ChannelInboundHandlerAdapter() {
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
             * Record that a running request on this connection finished. Must be called before the
             * request is no longer counted by {@link #hasLiveRequests()}.
             */
            final void markIdle() {
                idleSince = eventLoop.ticker().nanoTime();
            }

            private void scheduleIdleCheck(long timeoutNanos, long delayNanos) {
                idleFuture = eventLoop.schedule(() -> checkIdle(timeoutNanos), delayNanos, TimeUnit.NANOSECONDS);
            }

            /**
             * <b>Called on event loop only.</b> Close this connection if it has been idle for the
             * pool idle timeout, otherwise check again when it could expire next. There is one such
             * task per connection, so that requests do not need to schedule or cancel anything.
             *
             * @param timeoutNanos The pool idle timeout
             */
            private void checkIdle(long timeoutNanos) {
                if (!channel.isOpen()) {
                    return;
                }
                long delayNanos = timeoutNanos;
                if (!hasLiveRequests()) {
                    delayNanos -= eventLoop.ticker().nanoTime() - idleSince;
                    if (delayNanos <= 0) {
                        windDownConnection();
                        return;
                    }
                }
                scheduleIdleCheck(timeoutNanos, delayNanos);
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
                if (eventLoop.inEventLoop()) {
                    resetReadTimeout();
                    dispatch0(sink);
                } else {
                    eventLoop.execute(() -> {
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
             * Called when the connection becomes inactive, i.e. on disconnect.
             */
            void onInactive() {
                if (ttlFuture != null) {
                    ttlFuture.cancel(false);
                }
                if (idleFuture != null) {
                    idleFuture.cancel(false);
                }
                windDownConnection = true;
            }
        }

        final class Http1ConnectionHolder extends ConnectionHolder {
            private final Pool.Http1PoolEntry poolEntry;
            private final Http1ResponseHandler responseHandler = new Http1ResponseHandler();
            private final boolean allowMissingCloseNotify =
                configuration.getSslConfiguration() instanceof AbstractClientSslConfiguration ssl && ssl.isAllowMissingCloseNotify();
            private volatile boolean hasLiveRequest = false;
            /**
             * The identity of the settings this connection was made with, or under which it was taken back, or
             * {@code null} if it may not be offered.
             */
            @Nullable
            private final String retainedIdentity;
            /**
             * Whether the bytes of a read are being decoded. Event loop only.
             */
            private boolean readInProgress = false;
            /**
             * A request that was given this connection while a read was in progress, typically by
             * the end of the previous response. It starts when the read completes, see
             * {@link UnsolicitedBytesHandler}. Event loop only.
             */
            private Pool.@Nullable PendingRequest dispatchAfterRead;

            Http1ConnectionHolder(Channel channel, NettyClientCustomizer connectionCustomizer, @Nullable String retainedIdentity) {
                super(channel, connectionCustomizer);
                this.retainedIdentity = retainedIdentity;
                poolEntry = pool.createHttp1PoolEntry(eventLoop, this);
            }

            void init(boolean fireInitialPipelineBuilt) {
                // a failed write must not close the connection right away: the server may have
                // answered before it stopped reading the request, and the response is still to be
                // read, see Http1ResponseHandler.outputShutdown. Netty shuts down the output of
                // the connection instead, which UnsolicitedBytesHandler takes out of the pool
                channel.config().setAutoClose(false);

                addTimeoutHandlers(
                    requestKey.isSecure() ?
                        ChannelPipelineCustomizer.HANDLER_SSL :
                        ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC
                );
                // behind the SslHandler, so that only application data counts, including bytes the
                // codec would skip without producing a message, e.g. line breaks
                channel.pipeline().addBefore(ChannelPipelineCustomizer.HANDLER_HTTP_CLIENT_CODEC, HANDLER_UNSOLICITED_BYTES, new UnsolicitedBytesHandler());

                if (fireInitialPipelineBuilt) {
                    connectionCustomizer.onInitialPipelineBuilt();
                }
                connectionCustomizer.onStreamPipelineBuilt();
                // messages decoded while no request is running, e.g. from bytes that arrived
                // together with the end of the previous response. The response handler of a
                // request is added after this handler
                channel.pipeline().addLast(HANDLER_UNSOLICITED_MESSAGES, new UnsolicitedDataHandler());
                if (altSvcObserver != null) {
                    channel.pipeline().addLast(HANDLER_ALT_SVC, altSvcObserver);
                }

                // stays for the lifetime of the connection, after any handlers the customizers added
                channel.pipeline().addLast(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE, responseHandler);

                poolEntry.onConnectionEstablished();
                closeIfShutDown(this);
            }

            @Override
            boolean hasLiveRequests() {
                return hasLiveRequest;
            }

            @Override
            void dispatch0(Pool.PendingRequest sink) {
                if (readInProgress) {
                    // the codec may still decode more messages from this read, e.g. a response the
                    // server sent without a request. They must reach the unsolicited data handlers,
                    // not the handler of this request, so this request starts once the read is done
                    assert dispatchAfterRead == null : "HTTP/1 connection dispatched twice";
                    dispatchAfterRead = sink;
                    return;
                }
                if (!channel.isActive() || windDownConnection) {
                    // make sure the request isn't dispatched to this connection again. A
                    // connection that winds down, e.g. after a refresh, is only still available
                    // until the wind down reaches its event loop
                    windDownConnection();
                    returnPendingRequest(sink);
                    return;
                }
                hasLiveRequest = true;
                PoolHandle ph = new PoolHandle(false, channel, responseHandler, writeTracker(channel)) {
                    final ChannelHandlerContext lastContext = channel.pipeline().lastContext();
                    /**
                     * Handlers that customizers added in {@link NettyClientCustomizer#onRequestPipelineBuilt()}.
                     * They belong to this request only, and are removed when it completes, so that
                     * they don't collide with the handlers added for the next request on this
                     * connection.
                     */
                    @Nullable
                    List<ChannelHandlerContext> requestHandlers;

                    @Override
                    public void taint() {
                        windDownConnection = true;
                    }

                    @Override
                    public void release() {
                        super.release();
                        if (!windDownConnection) {
                            removeRequestHandlers();
                            ChannelHandlerContext newLast = channel.pipeline().lastContext();
                            if (lastContext != newLast) {
                                log.warn("BUG - Handler not removed: {}", newLast);
                                taint();
                            }
                        }
                        if (!windDownConnection) {
                            markIdle();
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
                        if (connectionCustomizerEmpty()) {
                            // no customizer that could add handlers
                            return;
                        }
                        ChannelPipeline pipeline = channel.pipeline();
                        Set<String> before = new HashSet<>(pipeline.names());
                        connectionCustomizer.onRequestPipelineBuilt();
                        for (String name : pipeline.names()) {
                            if (!before.contains(name)) {
                                ChannelHandlerContext added = pipeline.context(name);
                                if (added != null) {
                                    if (requestHandlers == null) {
                                        requestHandlers = new ArrayList<>(1);
                                    }
                                    requestHandlers.add(added);
                                }
                            }
                        }
                    }

                    private void removeRequestHandlers() {
                        if (requestHandlers == null) {
                            return;
                        }
                        ChannelPipeline pipeline = channel.pipeline();
                        for (ChannelHandlerContext added : requestHandlers) {
                            if (!added.isRemoved()) {
                                pipeline.remove(added.handler());
                            }
                        }
                        requestHandlers = null;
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
                eventLoop.execute(sink::redispatch);
            }

            @Override
            void windDownConnection() {
                super.windDownConnection();
                // on the event loop: the pool entry is only changed there, and whether a request
                // is running is only settled there. A refresh winds down from another thread
                if (!eventLoop.inEventLoop()) {
                    eventLoop.execute(this::windDownConnection);
                    return;
                }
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
             * As the client shuts down: offers the connection to {@link RetainedClientConnections} if it is idle and
             * carries only this class's handlers, which are taken off first, or closes it.
             *
             * @return The task that does it on the connection's event loop, or {@code null} if it is closed already
             */
            @Nullable
            Future<?> retainOrClose() {
                try {
                    return eventLoop.submit(() -> {
                        // offered only under the identity it was made with, if that is still the client's
                        String client = retainedClient;
                        if (hasLiveRequest || windDownConnection || client == null || !client.equals(retainedIdentity)
                            || !channel.isActive() || !detachHandlers()
                            || !Objects.requireNonNull(retainedConnections).retain(client, requestKey, channel)) {
                            channel.close();
                        }
                    });
                } catch (RejectedExecutionException e) {
                    channel.close();
                    return null;
                }
            }

            /**
             * Takes this client's handlers off the pipeline, but the transport's and TLS's: the connection leaves the
             * pool as its cleaner goes.
             *
             * @return {@code false}, with nothing taken off, if the pipeline holds a handler of another
             */
            private boolean detachHandlers() {
                ChannelPipeline pipeline = channel.pipeline();
                List<String> names = pipeline.names();
                for (String name : names) {
                    ChannelHandler handler = pipeline.get(name);
                    if (handler != null && !RETAINABLE_HANDLERS.contains(name) && handler.getClass() != LoggingHandler.class) {
                        return false;
                    }
                }
                channel.config().setAutoClose(true);
                for (String name : names) {
                    if (!TransportWriteTracker.NAME.equals(name) && !ChannelPipelineCustomizer.HANDLER_SSL.equals(name) && pipeline.context(name) != null) {
                        pipeline.remove(name);
                    }
                }
                return true;
            }

            /**
             * Closes the connection when the server sends something while no request is running.
             * Nobody asked for that data, so no timeout or size limit of a request covers it, and
             * it can leave the codec in a state where the next response cannot be read: the
             * connection must neither be read further nor be given to another request.
             */
            private class UnsolicitedDataHandler extends ChannelInboundHandlerAdapter {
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

            /**
             * The {@link UnsolicitedDataHandler} in front of the codec, which also tracks the reads,
             * so that a request given this connection during a read only starts after it, see
             * {@link #dispatch0}, fails a response body that the end of the TLS connection cuts
             * off, before the codec sees that end, and takes a connection that can no longer be
             * written out of the pool.
             */
            private final class UnsolicitedBytesHandler extends UnsolicitedDataHandler {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    readInProgress = true;
                    super.channelRead(ctx, msg);
                }

                @Override
                public void channelReadComplete(ChannelHandlerContext ctx) {
                    ctx.fireChannelReadComplete();
                    readInProgress = false;
                    dispatchDeferred();
                }

                @Override
                public void channelInactive(ChannelHandlerContext ctx) {
                    readInProgress = false;
                    dispatchDeferred();
                    ctx.fireChannelInactive();
                }

                @Override
                public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
                    if (evt instanceof ChannelOutputShutdownEvent) {
                        // a write failed: no other request can use the connection. This closes it
                        // unless a request is running, which may still get its response
                        windDownConnection();
                        // the request learns of the failure from its own writes, but not of that
                        // of a part of them which the TLS handler wrote
                        TransportWriteTracker tracker = writeTracker(channel);
                        Throwable failure = tracker == null ? null : tracker.lastWriteFailure();
                        responseHandler.outputShutdown(failure != null ? failure :
                            new ResponseClosedException("Connection closed while the request was written, before the response was received", false));
                    }
                    // A body without Content-Length or chunked encoding ends with the connection,
                    // and only the close_notify tells a complete body from one that was cut off
                    // (RFC 9112 section 9.8). The connection ends with a failed close event of the
                    // SslHandler, or, with ChannelOption.ALLOW_HALF_CLOSURE, with the shutdown of
                    // its input. On either, the codec would end the body successfully next.
                    // With TLS to a proxy, the close event may be the one of the proxy connection,
                    // so the state of the TLS connection to the server decides
                    boolean ended = evt instanceof ChannelInputShutdownEvent
                        || evt instanceof SslCloseCompletionEvent closeEvent && !closeEvent.isSuccess();
                    if (ended && !allowMissingCloseNotify
                        && ctx.pipeline().get(ChannelPipelineCustomizer.HANDLER_SSL) instanceof SslHandler sslHandler
                        && !sslHandler.sslCloseFuture().isSuccess()) {
                        responseHandler.tlsCutOff();
                    }
                    ctx.fireUserEventTriggered(evt);
                }

                private void dispatchDeferred() {
                    Pool.@Nullable PendingRequest sink = dispatchAfterRead;
                    if (sink == null) {
                        return;
                    }
                    dispatchAfterRead = null;
                    if (windDownConnection) {
                        // e.g. the rest of the read was a response nobody asked for
                        returnPendingRequest(sink);
                    } else {
                        dispatch0(sink);
                    }
                }
            }
        }

        sealed class Http2ConnectionHolder extends ConnectionHolder implements StreamReadTimeoutHandler.Connection {
            private final Pool.Http2PoolEntry poolEntry;
            private final AtomicInteger liveRequests = new AtomicInteger(0);
            private final Http2StreamLimit streamLimit = new Http2StreamLimit(configuration.getConnectionPoolConfiguration().getMaxConcurrentRequestsPerHttp2Connection());
            /**
             * Ring buffer of the send times of the last {@link #HTTP2_RESET_BUDGET} RST_STREAM
             * frames, including the current one. Only accessed on the event loop.
             */
            private long @Nullable [] resetTimes;
            private int resetIndex;

            Http2ConnectionHolder(Channel channel, NettyClientCustomizer customizer) {
                super(channel, customizer);
                this.poolEntry = pool.createHttp2PoolEntry(eventLoop, this);
            }

            void init(@Nullable Http2Settings remoteSettings) {
                addTimeoutHandlers();

                connectionCustomizer.onStreamPipelineBuilt();

                poolEntry.onConnectionEstablished(maxStreamCount(remoteSettings));
                closeIfShutDown(this);
            }

            void onRemoteSettings(Http2Settings remoteSettings) {
                poolEntry.updateMaxStreamCount(maxStreamCount(remoteSettings));
            }

            /**
             * @param remoteSettings The settings received from the peer, or {@code null} if none
             *                       have been received yet
             * @return The number of requests the pool may run on this connection concurrently
             */
            int maxStreamCount(@Nullable Http2Settings remoteSettings) {
                return streamLimit.update(remoteSettings);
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
            public int liveRequests() {
                return liveRequests.get();
            }

            @Override
            public void closeAfterReadTimeout() {
                windDownConnection = true;
                channel.close();
            }

            /**
             * Called on the event loop when the client resets a stream of this connection, i.e.
             * closes it before the exchange is complete, e.g. because the exchange was abandoned,
             * cancelled or timed out. If this is the {@link #HTTP2_RESET_BUDGET}th reset within
             * the window, retire this connection: stop dispatching new requests to it, close it
             * once the running requests are done, and let the pool open a replacement if it needs
             * one. This makes it less likely that the server's reset limit is reached while other
             * requests use the connection.
             * <p>
             * The additional RST_STREAM frames that netty sends for each DATA frame that arrives
             * after a stream was reset are not counted on purpose: there can be dozens for one
             * abandoned response, and netty servers don't count them either.
             */
            void onStreamReset() {
                long now = eventLoop.ticker().nanoTime();
                long[] times = resetTimes;
                if (times == null) {
                    times = new long[HTTP2_RESET_BUDGET];
                    Arrays.fill(times, now - HTTP2_RESET_WINDOW_NANOS);
                    resetTimes = times;
                }
                times[resetIndex] = now;
                resetIndex = (resetIndex + 1) % times.length;
                // the oldest of the last HTTP2_RESET_BUDGET resets, including this one
                long oldest = times[resetIndex];
                // Pool40 (deprecated) counts a connection toward the limits until it is closed. New
                // requests would have to wait for the running ones, so keep the connection there
                if (now - oldest < HTTP2_RESET_WINDOW_NANOS && !windDownConnection && pool instanceof Pool49) {
                    log.debug("Sent {} HTTP/2 stream resets on connection {} within {}s, retiring it", HTTP2_RESET_BUDGET, channel, TimeUnit.NANOSECONDS.toSeconds(HTTP2_RESET_WINDOW_NANOS));
                    windDownConnection();
                }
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
                        configuration.getReadTimeout().ifPresent(timeout ->
                            streamPipeline.addLast(ChannelPipelineCustomizer.HANDLER_READ_TIMEOUT, new StreamReadTimeoutHandler(timeout, this)));
                        StreamResetHandler resetHandler = new StreamResetHandler();
                        streamPipeline
                            .addLast(resetHandler)
                            .addLast(new ChannelOutboundHandlerAdapter() {
                                @Override
                                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                                    adaptHeaders(msg);
                                    super.write(ctx, msg, promise);
                                }
                            })
                            .addLast(createFrameToHttpObjectCodec());
                        if (configuration.isDecompressionEnabled()) {
                            streamPipeline.addLast(ChannelPipelineCustomizer.HANDLER_HTTP_DECOMPRESSOR, new ResponseContentDecompressor(zlibCodecFactory));
                        }
                        NettyClientCustomizer streamCustomizer = connectionCustomizer.specializeForChannel(streamChannel, NettyClientCustomizer.ChannelRole.HTTP2_STREAM);
                        // after the customizer, so that handlers it appended see the response first
                        if (altSvcObserver != null) {
                            streamPipeline.addLast(HANDLER_ALT_SVC, altSvcObserver);
                        }
                        Http1ResponseHandler responseHandler = new Http1ResponseHandler();
                        streamPipeline.addLast(ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE, responseHandler);
                        PoolHandle ph = new PoolHandle(true, streamChannel, responseHandler, writeTracker(streamChannel)) {
                            private boolean tainted;

                            @Override
                            public void taint() {
                                // we don't reuse stream channels, but closing one before the
                                // exchange is complete resets the stream
                                tainted = true;
                                touch();
                            }

                            @Override
                            public void release() {
                                super.release();
                                streamChannel.close();
                                markIdle();
                                int newCount = liveRequests.decrementAndGet();
                                // only count resets that the server counts too: not if the server
                                // reset the stream first, or if the request was never written (the
                                // stream has no id then)
                                if (tainted && !resetHandler.isResetReceived() &&
                                    streamChannel instanceof Http2StreamChannel http2Stream && Http2CodecUtil.isStreamIdValid(http2Stream.stream().id())) {
                                    // may wind down this connection
                                    onStreamReset();
                                }
                                if (windDownConnection && newCount <= 0) {
                                    Http2ConnectionHolder.this.channel.close();
                                } else if (!windDownConnection) {
                                    // netty only closes the stream after the final frame has been
                                    // delivered, i.e. after this returns, so defer freeing the slot
                                    Http2ConnectionHolder.this.eventLoop.execute(poolEntry::markAvailable);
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
                        markIdle();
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
                // the request head, not the trailers: pseudo-headers are not allowed in trailers
                if (msg instanceof Http2HeadersFrame hf && hf.headers().method() != null) {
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
                eventLoop.execute(sink::redispatch);
            }

            @Override
            void windDownConnection() {
                super.windDownConnection();
                if (!eventLoop.inEventLoop()) {
                    // dispatch0 checks the wind-down and counts its request on the event loop:
                    // checking the live requests here, between those two steps, would close the
                    // connection under a request that was just dispatched to it
                    eventLoop.execute(this::windDownConnection);
                    return;
                }
                if (liveRequests.get() == 0) {
                    channel.close();
                }
                poolEntry.markUnavailable();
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
                // the request head, not the trailers: pseudo-headers are not allowed in trailers
                if (msg instanceof Http3HeadersFrame hf && hf.headers().method() != null) {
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
            int maxStreamCount(@Nullable Http2Settings remoteSettings) {
                // opening a stream beyond the QUIC stream limit of the peer fails, so do not
                // offer the pool more streams than the peer allows. At least one, so that a
                // connection without any stream is retired by the failure of the first one
                long peerAllowed = Math.max(1, quicChannel.peerAllowedStreams(QuicStreamType.BIDIRECTIONAL));
                return (int) Math.min(super.maxStreamCount(remoteSettings), peerAllowed);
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

    /**
     * Passes the {@code Alt-Svc} header fields of the responses of an origin to the
     * {@link AltSvcCache}. Responses without them leave the known alternatives as they are, and
     * so do responses to requests for another host, e.g. a virtual host named by an explicit
     * {@code Host} header. A {@code 421} from an alternative evicts it (RFC 7838 section 6).
     */
    @ChannelHandler.Sharable
    private static final class AltSvcObserver extends ChannelDuplexHandler {
        /**
         * Whether the request that is running on the channel (an HTTP/1.1 connection or an
         * HTTP/2 or HTTP/3 stream) is for another host than the origin.
         */
        private static final AttributeKey<Boolean> OTHER_HOST = AttributeKey.valueOf(AltSvcObserver.class, "OTHER_HOST");
        private static final long NO_AGE = 0;

        private final AltSvcCache cache;
        private final NettyHttpClient.RequestKey origin;
        private final AltSvcCache.@Nullable Route route;

        AltSvcObserver(AltSvcCache cache, NettyHttpClient.RequestKey origin, AltSvcCache.@Nullable Route route) {
            this.cache = cache;
            this.origin = origin;
            this.route = route;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof HttpRequest request) {
                String host = request.headers().get(HttpHeaderNames.HOST);
                ctx.channel().attr(OTHER_HOST).set(host != null && !origin.getHost().equalsIgnoreCase(hostOf(host)));
                if (route != null) {
                    // RFC 7838 section 5: the alternative that carries the request
                    // an IPv6 address is enclosed in brackets, as in the Host header
                    String altHost = route.host().indexOf(':') >= 0 ? "[" + route.host() + "]" : route.host();
                    request.headers().set("Alt-Used", altHost + ":" + route.port());
                }
            }
            super.write(ctx, msg, promise);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof HttpResponse response && response.status().codeClass() != HttpStatusClass.INFORMATIONAL) {
                if (route != null && ctx.channel().parent() != null) {
                    Attribute<AltSvcState> state = ctx.channel().parent().attr(ALT_SVC_STATE);
                    if (state.compareAndSet(AltSvcState.ESTABLISHED, AltSvcState.RESPONDED)) {
                        cache.confirm(route);
                    }
                }
                if (response.status().code() == HttpResponseStatus.MISDIRECTED_REQUEST.code()) {
                    if (route != null) {
                        cache.evict(route);
                    }
                } else if (!isOtherHost(ctx)) {
                    List<String> values = response.headers().getAll(AltSvcCache.HEADER_NAME);
                    if (!values.isEmpty()) {
                        cache.update(origin, values, age(response));
                    }
                }
            }
            ctx.fireChannelRead(msg);
        }

        /**
         * @return Whether the request on this channel was for another virtual host. The attribute
         * is unset before the first request on a channel
         */
        private static boolean isOtherHost(ChannelHandlerContext ctx) {
            return ctx.channel().hasAttr(OTHER_HOST) && ctx.channel().attr(OTHER_HOST).get();
        }

        private static long age(HttpResponse response) {
            String age = response.headers().get(HttpHeaderNames.AGE);
            if (age == null) {
                return NO_AGE;
            }
            try {
                return Math.max(NO_AGE, Long.parseLong(age.trim()));
            } catch (NumberFormatException e) {
                return NO_AGE;
            }
        }

        /**
         * @return The host of a {@code Host} header value, without port and IPv6 brackets
         */
        private static String hostOf(String hostHeader) {
            String host = hostHeader.trim();
            if (host.startsWith("[")) {
                int end = host.indexOf(']');
                return end < 0 ? host : host.substring(1, end);
            }
            int colon = host.indexOf(':');
            return colon < 0 ? host : host.substring(0, colon);
        }
    }

    /**
     * How far a QUIC connection to an {@code Alt-Svc} alternative got.
     */
    private enum AltSvcState {
        /**
         * The HTTP/3 settings arrived.
         */
        ESTABLISHED,
        /**
         * A response arrived.
         */
        RESPONDED
    }

    /**
     * The cause of the failure of a request that waited for the pool of an {@code Alt-Svc}
     * alternative when the alternative was retired. The request is sent over TCP instead.
     */
    private static final class AltSvcRetiredException extends RuntimeException {
        AltSvcRetiredException() {
            super("The HTTP/3 alternative is no longer used", null, false, false);
        }
    }

    /**
     * The failure of the QUIC connection to an {@code Alt-Svc} alternative, which marks the
     * alternative broken. The request is sent over TCP instead.
     */
    private static final class AltSvcConnectException extends RuntimeException {
        AltSvcConnectException(@Nullable Throwable cause) {
            super(cause == null ? "The QUIC connection to the HTTP/3 alternative failed" : "The QUIC connection to the HTTP/3 alternative failed: " + cause.getMessage(), cause, false, false);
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
        /**
         * Whether this wrapper holds the QUIC contexts of the {@code Alt-Svc} alternatives.
         */
        private final boolean altSvc;

        ClientContextWrapper(boolean ws, boolean altSvc) {
            super(log);
            this.ws = ws;
            this.altSvc = altSvc;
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
            return altSvc || !ws && httpVersion.isHttp3();
        }

        @Override
        protected SslContextHolder createLegacy() {
            if (quic()) {
                return new SslContextHolder(null, altSvc
                    // an alternative must speak the protocol it advertised, RFC 7838 section 2.4
                    ? nettyClientSslBuilder.buildHttp3(configuration.getSslConfiguration(), AltSvcCache.PROTOCOL_HTTP_3)
                    : nettyClientSslBuilder.buildHttp3(configuration.getSslConfiguration()));
            } else {
                return new SslContextHolder(nettyClientSslBuilder.build(configuration.getSslConfiguration(), ws ? HttpVersionSelection.forLegacyVersion(io.micronaut.http.HttpVersion.HTTP_1_1) : httpVersion), null);
            }
        }

        @Override
        protected NettySslContextBuilder builder() {
            NettySslContextBuilder builder = sslFactory.builder(configuration);
            if (altSvc) {
                builder.http3ApplicationProtocols(List.of(AltSvcCache.PROTOCOL_HTTP_3));
            }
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

    /**
     * Loads the TLS context of the connection to an HTTP proxy from
     * {@link HttpClientConfiguration#getProxySslConfiguration()}. The proxy only speaks
     * HTTP/1.1 for the {@code CONNECT} request, so no ALPN is offered.
     */
    private final class ProxyContextWrapper extends SslContextAutoLoader {
        ProxyContextWrapper() {
            super(log);
        }

        @Override
        protected BeanProvider<CertificateProvider> certificateProviders() {
            return certificateProviders;
        }

        @Override
        protected SslConfiguration sslConfiguration() {
            return Objects.requireNonNull(proxySslConfiguration());
        }

        @Override
        protected boolean quic() {
            return false;
        }

        @Override
        protected SslContextHolder createLegacy() {
            return new SslContextHolder(nettyClientSslBuilder.build(sslConfiguration(), HttpVersionSelection.forLegacyVersion(io.micronaut.http.HttpVersion.HTTP_1_1)), null);
        }

        @Override
        protected NettySslContextBuilder builder() {
            NettySslContextBuilder builder = sslFactory.builder(configuration).alpnProtocols(null);
            if (sslConfiguration() instanceof AbstractClientSslConfiguration acsc && acsc.isInsecureTrustAllCertificates()) {
                if (log.isWarnEnabled()) {
                    log.warn("HTTP Client is configured to trust all proxy certificates ('proxy-ssl.insecure-trust-all-certificates' is set to true). Trusting all certificates is not secure and should not be used in production.");
                }
                builder.trustAll(true);
            }
            return builder;
        }
    }

    /**
     * Sits after the TLS handler of the connection to the proxy, and stops its successful
     * handshake event, so that the handlers of the target TLS only see the handshake with the
     * target. A failed handshake goes on, to fail the connection.
     */
    private static final class ProxyHandshakeEventFilter extends ChannelInboundHandlerAdapter {
        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
            if (evt instanceof SslHandshakeCompletionEvent event && event.isSuccess()) {
                ctx.pipeline().remove(this);
                return;
            }
            super.userEventTriggered(ctx, evt);
        }
    }

    /**
     * Primary connections can wait for a worker in a bounded queue. HTTP/3 alternatives
     * instead fall back to the origin immediately if all workers are busy. Shutting down fails
     * the connections whose lookups are still queued.
     */
    static final class ResolutionExecutor {
        private final ThreadPoolExecutor executor;

        private ResolutionExecutor(int coreThreads, BlockingQueue<Runnable> queue) {
            executor = new ThreadPoolExecutor(coreThreads, MAX_RESOLUTION_THREADS, 60, TimeUnit.SECONDS, queue, runnable -> {
                Thread thread = new Thread(runnable, "micronaut-http-resolver");
                thread.setDaemon(true);
                return thread;
            });
            executor.allowCoreThreadTimeOut(true);
        }

        /**
         * @return An executor for address policy lookups, where a connection waits for a free worker
         */
        static ResolutionExecutor forConnections() {
            return new ResolutionExecutor(MAX_RESOLUTION_THREADS, new ArrayBlockingQueue<>(MAX_PENDING_RESOLUTIONS));
        }

        /**
         * @return An executor for HTTP/3 alternative lookups, which rejects a lookup when every worker is busy
         */
        static ResolutionExecutor forAlternatives() {
            return new ResolutionExecutor(0, new SynchronousQueue<>());
        }

        void execute(Runnable task) {
            executor.execute(task);
        }

        boolean isShutdown() {
            return executor.isShutdown();
        }

        int queuedLookups() {
            return executor.getQueue().size();
        }

        /**
         * @param task A task passed to {@link #execute(Runnable)}
         * @return Whether the task was still waiting for a worker and is now removed from the queue
         */
        boolean remove(Runnable task) {
            return executor.remove(task);
        }

        void shutdown() {
            for (Runnable discarded : executor.shutdownNow()) {
                if (discarded instanceof PolicyAddressResolverGroup.PendingLookup lookup) {
                    lookup.abandon();
                }
            }
        }
    }
}
