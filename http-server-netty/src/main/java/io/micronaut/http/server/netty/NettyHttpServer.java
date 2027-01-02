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
package io.micronaut.http.server.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.env.CachedEnvironment;
import io.micronaut.context.env.Environment;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.TypeHint;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.core.io.socket.SocketUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.context.event.HttpRequestReceivedEvent;
import io.micronaut.http.context.event.HttpRequestTerminatedEvent;
import io.micronaut.http.netty.NettySslContextBuilder;
import io.micronaut.http.netty.NettyTlsUtils;
import io.micronaut.http.netty.QuicTlsUtils;
import io.micronaut.http.netty.SslContextAutoLoader;
import io.micronaut.http.netty.SslContextHolder;
import io.micronaut.http.netty.channel.ChannelPipelineListener;
import io.micronaut.http.netty.channel.DefaultEventLoopGroupConfiguration;
import io.micronaut.http.netty.channel.EventLoopGroupConfiguration;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.micronaut.http.netty.channel.NettyChannelType;
import io.micronaut.http.netty.channel.converters.ChannelOptionFactory;
import io.micronaut.http.netty.websocket.WebSocketSessionRepository;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.exceptions.ServerStartupException;
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration;
import io.micronaut.http.server.netty.ssl.ServerSslBuilder;
import io.micronaut.http.server.util.DefaultHttpHostResolver;
import io.micronaut.http.server.util.HttpHostResolver;
import io.micronaut.http.ssl.CertificateProvider;
import io.micronaut.http.ssl.KeyExchangeGroups;
import io.micronaut.http.ssl.ServerSslConfiguration;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.ApplicationConfiguration;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.watch.BeanWatch;
import io.micronaut.context.watch.ConfigurationChange;
import io.micronaut.context.watch.ReloadingConfigurationWatcher;
import io.micronaut.runtime.context.scope.refresh.RefreshEvent;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.runtime.graceful.GracefulShutdownListener;
import io.micronaut.runtime.server.event.ServerShutdownEvent;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.web.router.Router;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFactory;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoEventLoopGroup;
import io.netty.channel.ServerChannel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.unix.DomainSocketAddress;
import io.netty.handler.codec.quic.QuicSslContext;
import io.netty.handler.ssl.SslContext;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.netty.util.NetUtil;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.internal.PlatformDependent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnixDomainSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Implements the bootstrap and configuration logic for the Netty implementation of {@link io.micronaut.runtime.server.EmbeddedServer}.
 *
 * @author Graeme Rocher
 * @see RoutingInBoundHandler
 * @since 1.0
 */
@Internal
@TypeHint(
        value = ChannelOption.class,
        accessType = {TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS, TypeHint.AccessType.ALL_DECLARED_FIELDS}
)
public class NettyHttpServer implements NettyEmbeddedServer {

    @SuppressWarnings("WeakerAccess")
    public static final String OUTBOUND_KEY = "-outbound-";

    /**
     * The default number of threads of a server-owned acceptor ("parent") event loop group.
     */
    private static final int DEFAULT_PARENT_THREADS = 1;

    /**
     * How often {@link #bindRandomWildcardPort} binds again before it keeps a random port that
     * is shadowed by a loopback listener.
     */
    private static final int MAX_RANDOM_PORT_BIND_ATTEMPTS = 10;

    /**
     * Whether random wildcard ports may be shadowed by loopback listeners, see
     * {@link #bindRandomWildcardPort}.
     */
    private static final boolean CHECK_LOOPBACK_PORT_SHADOWING = PlatformDependent.isOsx()
        || System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("bsd");

    private static final Logger LOG = LoggerFactory.getLogger(NettyHttpServer.class);
    private static final Channel[] NO_SESSIONS = new Channel[0];
    /**
     * The HTTP/3 listener that the HTTPS listener with this channel advertises.
     */
    private static final AttributeKey<@Nullable AltSvcTarget> ALT_SVC = AttributeKey.valueOf("micronaut.listener.alt-svc");
    /**
     * The TLS protocols, which decide whether the implicit HTTP/3 listener is served.
     */
    private static final String[] TLS_PROTOCOL_PROPERTIES = {
        ServerSslConfiguration.PREFIX + ".protocols",
        SslConfiguration.PREFIX + ".protocols"
    };
    /**
     * The properties a bound socket cannot follow: a change to them needs a restart.
     */
    private static final String[] BOUND_ADDRESS_PROPERTIES = {
        HttpServerConfiguration.PREFIX + ".port",
        HttpServerConfiguration.PREFIX + ".host",
        HttpServerConfiguration.PREFIX + ".dual-protocol",
        HttpServerConfiguration.PREFIX + ".ssl.port",
        HttpServerConfiguration.PREFIX + ".ssl.enabled",
        // the explicit listeners and the event loops are set up when the sockets are bound
        HttpServerConfiguration.PREFIX + ".netty.listeners",
        HttpServerConfiguration.PREFIX + ".netty.parent",
        HttpServerConfiguration.PREFIX + ".netty.worker",
        // the bootstrap options are set when the bootstraps are built, and a bound bootstrap keeps them
        HttpServerConfiguration.PREFIX + ".netty.options",
        HttpServerConfiguration.PREFIX + ".netty.child-options",
        // the QUIC codec of an HTTP/3 listener is set up on its bound channel, with these settings,
        // and the implicit HTTP/3 listener is added when the listeners are bound. The alt-svc
        // settings are not bound: a listener refresh applies them
        NettyHttpServerConfiguration.PREFIX + ".http3.enabled",
        NettyHttpServerConfiguration.PREFIX + ".http3.initial-max-data",
        NettyHttpServerConfiguration.PREFIX + ".http3.initial-max-stream-data-bidirectional-local",
        NettyHttpServerConfiguration.PREFIX + ".http3.initial-max-stream-data-bidirectional-remote",
        NettyHttpServerConfiguration.PREFIX + ".http3.initial-max-streams-bidirectional",
        SslConfiguration.PREFIX + ".port",
        SslConfiguration.PREFIX + ".enabled"
    };
    private final NettyEmbeddedServices nettyEmbeddedServices;
    private final NettyHttpServerConfiguration serverConfiguration;
    @Nullable
    private final ServerSslConfiguration sslConfiguration;
    private final Environment environment;
    private final RoutingInBoundHandler routingHandler;
    private final boolean isDefault;
    /**
     * Completes once a stop of the application context that {@link #stop()} or a failed
     * {@link #start()} runs after releasing the server's lock has finished. Only replaced while
     * holding the server's lock.
     */
    private final AtomicReference<CompletableFuture<Void>> applicationContextStopped =
        new AtomicReference<>(CompletableFuture.completedFuture(null));
    private final ApplicationContext applicationContext;
    private final ChannelGroup webSocketSessions = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    private final HttpHostResolver hostResolver;
    /**
     * The resources of the current run, or {@code null} if the server is stopped. A stop detaches
     * the run it stops, so that it never touches the resources of a later start.
     */
    private final AtomicReference<@Nullable RunState> runState = new AtomicReference<>();
    /**
     * The start in progress. Only used under the server lock, including by the protected group
     * creation hooks.
     */
    @Nullable
    private StartupState starting;
    private final Collection<ChannelPipelineListener> pipelineListeners = new ArrayList<>(2);
    private final List<NettyHttpServerConfiguration.NettyListenerConfiguration> listenerConfigurations;
    /**
     * The implicit listeners that were opened for the routes of a random port, by identity: the
     * routes match the configured port of these listeners rather than the port they are bound to.
     */
    private final Set<NettyHttpServerConfiguration.NettyListenerConfiguration> randomPortListeners = Collections.newSetFromMap(new IdentityHashMap<>(2));
    /**
     * The implicit HTTPS listener, when TLS is enabled and the listeners are not configured explicitly.
     */
    private NettyHttpServerConfiguration.@Nullable NettyListenerConfiguration implicitHttpsListener;
    /**
     * The implicit HTTP/3 listener that shares the port of {@link #implicitHttpsListener}, see
     * {@link NettyHttpServerConfiguration.Http3Settings#isEnabled()}.
     */
    private NettyHttpServerConfiguration.@Nullable NettyListenerConfiguration implicitHttp3Listener;
    private final CompositeNettyServerCustomizer rootCustomizer = new CompositeNettyServerCustomizer();

    /**
     * @param serverConfiguration                     The Netty HTTP server configuration
     * @param nettyEmbeddedServices                   The embedded server context
     * @param isDefault                               Is this the default server
     */
    @SuppressWarnings("ParameterNumber")
    public NettyHttpServer(
            NettyHttpServerConfiguration serverConfiguration,
            NettyEmbeddedServices nettyEmbeddedServices,
            boolean isDefault) {
        this.isDefault = isDefault;
        this.serverConfiguration = serverConfiguration;
        this.nettyEmbeddedServices = nettyEmbeddedServices;
        this.applicationContext = nettyEmbeddedServices.getApplicationContext();
        this.environment = applicationContext.getEnvironment();

        final ServerSslBuilder serverSslBuilder = nettyEmbeddedServices.getServerSslBuilder();
        if (serverSslBuilder != null) {
            this.sslConfiguration = serverSslBuilder.getSslConfiguration();
        } else {
            this.sslConfiguration = null;
        }
        ApplicationEventPublisher<HttpRequestTerminatedEvent> httpRequestTerminatedEventPublisher = nettyEmbeddedServices
            .getEventPublisher(HttpRequestTerminatedEvent.class);
        ApplicationEventPublisher<HttpRequestReceivedEvent> httpRequestReceivedEventPublisher = nettyEmbeddedServices
            .getEventPublisher(HttpRequestReceivedEvent.class);
        final Supplier<ExecutorService> ioExecutor = SupplierUtil.memoized(() ->
            nettyEmbeddedServices.getExecutorSelector()
                .select(TaskExecutors.BLOCKING).orElse(null)
        );
        final Supplier<Executor> requestEventExecutor = SupplierUtil.memoized(() ->
            nettyEmbeddedServices.getExecutorSelector().selectExecutor(null, serverConfiguration)
        );
        this.routingHandler = new RoutingInBoundHandler(
            serverConfiguration,
            nettyEmbeddedServices,
            ioExecutor,
            requestEventExecutor,
            httpRequestTerminatedEventPublisher,
            httpRequestReceivedEventPublisher,
            applicationContext.getConversionService()
        );
        this.hostResolver = new DefaultHttpHostResolver(serverConfiguration, () -> NettyHttpServer.this);

        this.listenerConfigurations = buildListenerConfigurations();
    }

    private List<NettyHttpServerConfiguration.NettyListenerConfiguration> buildListenerConfigurations() {
        List<NettyHttpServerConfiguration.NettyListenerConfiguration> explicit = serverConfiguration.getListeners();
        if (explicit != null) {
            if (explicit.isEmpty()) {
                throw new IllegalArgumentException("When configuring listeners explicitly, must specify at least one");
            }
            return explicit;
        } else {
            String configuredHost = serverConfiguration.getHost().orElse(null);
            List<NettyHttpServerConfiguration.NettyListenerConfiguration> implicit = new ArrayList<>(2);
            final ServerSslBuilder serverSslBuilder = nettyEmbeddedServices.getServerSslBuilder();
            if (serverSslBuilder != null && this.sslConfiguration != null && this.sslConfiguration.isEnabled()) {
                implicitHttpsListener = NettyHttpServerConfiguration.NettyListenerConfiguration.createTcp(configuredHost, sslConfiguration.getPort(), true, sslConfiguration.getKeyName(), sslConfiguration.getTrustName());
                implicit.add(implicitHttpsListener);
            } else {
                implicit.add(NettyHttpServerConfiguration.NettyListenerConfiguration.createTcp(configuredHost, getHttpPort(serverConfiguration), false, null, null));
            }
            if (isDefault && serverConfiguration.isDualProtocol()) {
                implicit.add(NettyHttpServerConfiguration.NettyListenerConfiguration.createTcp(configuredHost, getHttpPort(serverConfiguration), false, null, null));
            }
            // the PROXY protocol applies to the main listeners only, not to the management ports below
            for (NettyHttpServerConfiguration.NettyListenerConfiguration cfg : implicit) {
                cfg.setProxyProtocol(serverConfiguration.isProxyProtocol());
            }
            if (serverConfiguration.getHttp3().isEnabled()) {
                NettyHttpServerConfiguration.NettyListenerConfiguration https = implicitHttpsListener;
                ServerSslConfiguration ssl = sslConfiguration;
                if (https != null && ssl != null && !allowsTls13(ssl)) {
                    if (LOG.isWarnEnabled()) {
                        LOG.warn("HTTP/3 is enabled ({}.http3.enabled), but the TLS protocols {} do not include TLSv1.3: HTTP/3 needs TLS 1.3, so it is not served",
                            NettyHttpServerConfiguration.PREFIX, Arrays.toString(ssl.getProtocols().orElse(new String[0])));
                    }
                } else if (https != null && ssl != null) {
                    NettyHttpServerConfiguration.NettyListenerConfiguration http3 = NettyHttpServerConfiguration.NettyListenerConfiguration.createQuic(configuredHost, https.getPort(), ssl.getKeyName(), ssl.getTrustName());
                    implicitHttp3Listener = http3;
                    implicit.add(http3);
                } else {
                    LOG.warn("HTTP/3 is enabled ({}.http3.enabled), but TLS is not: HTTP/3 needs TLS, so it is not served", NettyHttpServerConfiguration.PREFIX);
                }
            }
            if (isDefault) {
                final Router router = this.nettyEmbeddedServices.getRouter();
                final Set<Integer> exposedPorts = router.getExposedPorts();
                for (int exposedPort : exposedPorts) {
                    boolean randomPort = exposedPort == -1 || exposedPort == 0;
                    if (randomPort || implicit.stream().noneMatch(cfg -> cfg.getPort() == exposedPort)) {
                        NettyHttpServerConfiguration.NettyListenerConfiguration mgmt = NettyHttpServerConfiguration.NettyListenerConfiguration.createTcp(configuredHost, exposedPort, false, null, null);
                        mgmt.setExposeDefaultRoutes(false);
                        mgmt.setSupportGracefulShutdown(false);
                        implicit.add(mgmt);
                        if (randomPort) {
                            randomPortListeners.add(mgmt);
                        }
                    }
                }
            }
            return implicit;
        }
    }

    /**
     * Get the configured http port otherwise will default the value depending on the env.
     *
     * @param serverConfiguration configuration object for the server
     * @return http port
     */
    private int getHttpPort(NettyHttpServerConfiguration serverConfiguration) {
        Integer configPort = serverConfiguration.getPort().orElse(null);
        return getHttpPort(configPort);
    }

    private int getHttpPort(@Nullable Integer configPort) {
        if (configPort != null) {
            return configPort;
        } else {
            if (environment.getActiveNames().contains(Environment.TEST)) {
                return -1;
            } else {
                return HttpServerConfiguration.DEFAULT_PORT;
            }
        }
    }

    @Override
    public boolean isKeepAlive() {
        return false;
    }

    /**
     * @return The configuration for the server
     */
    @SuppressWarnings("WeakerAccess")
    public NettyHttpServerConfiguration getServerConfiguration() {
        return serverConfiguration;
    }

    @Override
    public boolean isRunning() {
        RunState run = runState.get();
        return run != null && run.phase == RunPhase.RUNNING;
    }

    @Override
    public NettyEmbeddedServer start() {
        ServerStartupException failure = null;
        CompletableFuture<Void> contextStopped = null;
        boolean started = false;
        while (!started && failure == null) {
            CompletableFuture<Void> previousStop = currentApplicationContextStop();
            // let a stop of the application context by this server finish first, so that it does
            // not undo this start. Wait without the server's lock, the context stop stops this
            // server, which takes it
            awaitApplicationContextStop(previousStop);
            synchronized (this) {
                // if another stop started in the meantime, wait for that one too
                if (currentApplicationContextStop() == previousStop) {
                    try {
                        startInternal();
                        started = true;
                    } catch (ServerStartupException e) {
                        failure = e;
                        contextStopped = new CompletableFuture<>();
                        applicationContextStopped.set(contextStopped);
                    }
                }
            }
        }
        if (failure == null) {
            return this;
        }
        // a listener failed to bind and the server has stopped itself. The application context
        // is stopped only now that the server's lock is released: stopping the context stops
        // this server, so a concurrent context stop would otherwise wait for the server's lock
        // while holding the context's, and this thread for the context's while holding the server's
        stopApplicationContext(Objects.requireNonNull(contextStopped));
        throw failure;
    }

    @SuppressWarnings("java:S1181") // the failed start is cleaned up, then the original error is rethrown unchanged
    private void startInternal() {
        // a startup listener that starts the server again runs while this start holds the lock
        if (!isRunning() && starting == null) {
            StartupState startup = new StartupState();
            // set before the context starts: a StartupEvent listener may start this server too
            starting = startup;
            if (isDefault && !applicationContext.isRunning()) {
                try {
                    applicationContext.start();
                } catch (RuntimeException | Error e) {
                    starting = null;
                    throw e;
                }
            }
            RunState run = null;
            try {
                //suppress unused
                //done here to prevent a blocking service loader in the event loop
                EventLoopGroupConfiguration workerConfig = resolveWorkerConfiguration();
                EventLoopGroup workerGroup = createWorkerEventLoopGroup(workerConfig);
                startup.workerGroup = workerGroup;
                EventLoopGroup parentGroup = createParentEventLoopGroup();
                startup.parentGroup = parentGroup;
                Supplier<ServerBootstrap> serverBootstrap = SupplierUtil.memoized(() -> {
                    ServerBootstrap sb = createServerBootstrap();
                    processOptions(serverConfiguration.getOptions(), sb::option);
                    processOptions(serverConfiguration.getChildOptions(), sb::childOption);
                    return sb;
                });
                Supplier<Bootstrap> udpBootstrap = SupplierUtil.memoized(() -> {
                    Bootstrap ub = new Bootstrap();
                    processOptions(serverConfiguration.getOptions(), ub::option);
                    return ub;
                });
                Supplier<Bootstrap> acceptedBootstrap = SupplierUtil.memoized(() -> {
                    Bootstrap ub = new Bootstrap();
                    processOptions(serverConfiguration.getChildOptions(), ub::option);
                    return ub;
                });

                final Router router = this.nettyEmbeddedServices.getRouter();
                final boolean restrictDefaultRoutes = isDefault && (CollectionUtils.isNotEmpty(router.getExposedPorts())
                    || listenerConfigurations.stream().anyMatch(cfg -> !cfg.isExposeDefaultRoutes()));
                if (restrictDefaultRoutes) {
                    // the ports of the listeners are only known once they are bound. Until then, serve
                    // no default route on any of them, so that a listener that does not expose them
                    // never serves one while the others are being bound
                    router.applyDefaultPorts(List.of());
                }
                // copy-on-write: a concurrent getBoundPorts() or refresh iterates a snapshot while the next listener binds
                List<Listener> listeners = new CopyOnWriteArrayList<>();
                // published before the listeners are bound: they are visible as they come up
                run = startup.run(Collections.unmodifiableList(listeners));
                runState.set(run);
                NettyHttpServerConfiguration.NettyListenerConfiguration http3Listener = implicitHttp3Listener;
                int implicitHttp3Port = http3Listener == null ? -1 : http3Listener.getPort();
                try {
                    for (NettyHttpServerConfiguration.NettyListenerConfiguration listenerConfiguration : listenerConfigurations) {
                        if ((implicitHttp3Port == -1 || implicitHttp3Port == 0) && listenerConfiguration.equals(http3Listener)) {
                            // a random HTTPS port: HTTP/3 takes the UDP port with the number the HTTPS listener was bound to
                            listenerConfiguration.setPort(boundPort(listeners, implicitHttpsListener));
                        }
                        listeners.add(bind(serverBootstrap, udpBootstrap, acceptedBootstrap, listenerConfiguration, workerConfig, workerGroup, parentGroup));
                    }
                } finally {
                    if (http3Listener != null) {
                        // restore the configured port, so that a restart binds to a new random port again
                        http3Listener.setPort(implicitHttp3Port);
                    }
                }
                updateAltSvc(listeners);
                watchConfiguration(run);

                if (restrictDefaultRoutes) {
                    router.applyDefaultPorts(listeners.stream()
                            .filter(l -> l.config.isExposeDefaultRoutes())
                            .map(l -> Objects.requireNonNull(l.serverChannel).localAddress())
                            .filter(InetSocketAddress.class::isInstance)
                            .map(addr -> ((InetSocketAddress) addr).getPort())
                            .toList());
                }
                fireStartupEvents();
                runState.set(run.in(RunPhase.RUNNING));
            } catch (RuntimeException | Error e) {
                // the server is not running, so stop() would not close the listeners or release the
                // event loop groups this start created: do it now. As before, a start that fails
                // once the listeners are being bound announces the shutdown
                if (run == null) {
                    stopInternal(startup.run(List.of()), false, false, NO_SESSIONS);
                } else {
                    stopInternal(run, false, true, webSocketSessions.toArray(NO_SESSIONS));
                }
                throw e;
            } finally {
                starting = null;
            }
        }
    }

    private static int boundPort(List<Listener> listeners, NettyHttpServerConfiguration.@Nullable NettyListenerConfiguration config) {
        for (Listener listener : listeners) {
            if (listener.config == config && listener.serverChannel != null
                && listener.serverChannel.localAddress() instanceof InetSocketAddress address) {
                return address.getPort();
            }
        }
        throw new IllegalStateException("HTTPS listener is not bound");
    }

    private static boolean allowsTls13(ServerSslConfiguration ssl) {
        String[] protocols = ssl.getProtocols().orElse(null);
        return protocols == null || protocols.length == 0 || Arrays.asList(protocols).contains("TLSv1.3");
    }

    /**
     * Point each bound HTTPS listener to the HTTP/3 listener it advertises with an
     * {@code Alt-Svc} header (RFC 7838), see {@link NettyHttpServerConfiguration.Http3Settings#isAltSvc()}.
     *
     * @param listeners The bound listeners
     */
    private void updateAltSvc(List<Listener> listeners) {
        boolean enabled = serverConfiguration.getHttp3().isAltSvc();
        Set<Integer> exposedPorts = nettyEmbeddedServices.getRouter().getExposedPorts();
        for (Listener https : listeners) {
            Channel channel = https.serverChannel;
            if (channel == null || https.config.getFamily() != NettyHttpServerConfiguration.NettyListenerConfiguration.Family.TCP || !https.config.isSsl()) {
                continue;
            }
            channel.attr(ALT_SVC).set(enabled ? altSvcTarget(https, listeners, exposedPorts) : null);
        }
    }

    /**
     * Find the HTTP/3 listener that an HTTPS listener advertises: the first one that serves the
     * same routes, so that a client that switches to HTTP/3 gets the same responses.
     *
     * @param https The HTTPS listener
     * @param listeners The bound listeners
     * @param exposedPorts The ports that routes are restricted to, see {@link Router#getExposedPorts()}
     * @return The advertisement, or {@code null} if there is no such HTTP/3 listener
     */
    private @Nullable AltSvcTarget altSvcTarget(Listener https, List<Listener> listeners, Set<Integer> exposedPorts) {
        if (!(Objects.requireNonNull(https.serverChannel).localAddress() instanceof InetSocketAddress httpsAddress)) {
            return null;
        }
        int httpsPort = httpsAddress.getPort();
        // a QUIC listener on the port of the HTTPS listener first, e.g. one of several HTTPS and QUIC pairs
        Listener match = null;
        int matchPort = -1;
        for (Listener quic : listeners) {
            int quicPort = advertisablePort(https, httpsAddress, quic, exposedPorts);
            if (quicPort != -1 && (match == null || quicPort == httpsPort && matchPort != httpsPort)) {
                match = quic;
                matchPort = quicPort;
            }
        }
        if (match != null) {
            // a port mapping (container, load balancer) is configured, the bound port is not what clients see
            Integer advertisedPort = serverConfiguration.getHttp3().getAltSvcPort();
            StringBuilder value = new StringBuilder("h3=\":").append(advertisedPort == null ? matchPort : advertisedPort).append('"');
            Duration maxAge = serverConfiguration.getHttp3().getAltSvcMaxAge();
            if (maxAge != null) {
                value.append("; ma=").append(maxAge.toSeconds());
            }
            return new AltSvcTarget(value.toString(), match.contextWrapper);
        }
        return null;
    }

    /**
     * The port of a QUIC listener that an HTTPS listener can advertise.
     *
     * @param https The HTTPS listener
     * @param httpsAddress The bound address of the HTTPS listener
     * @param quic A listener
     * @param exposedPorts The ports that routes are restricted to, see {@link Router#getExposedPorts()}
     * @return The bound port of the QUIC listener, or {@code -1} if it is not a QUIC listener that serves the clients of the HTTPS listener
     */
    private static int advertisablePort(Listener https, InetSocketAddress httpsAddress, Listener quic, Set<Integer> exposedPorts) {
        if (quic.config.getFamily() != NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC
            || quic.serverChannel == null
            || !(quic.serverChannel.localAddress() instanceof InetSocketAddress quicAddress)
            || !servesClientsOf(https, httpsAddress, quic, quicAddress)) {
            return -1;
        }
        int quicPort = quicAddress.getPort();
        int httpsPort = httpsAddress.getPort();
        // the routes of a port that routes are restricted to are only served on that port
        if (quicPort != httpsPort && (exposedPorts.contains(quicPort) || exposedPorts.contains(httpsPort))) {
            return -1;
        }
        return quicPort;
    }

    /**
     * Whether the clients of an HTTPS listener get the same service from a QUIC listener: they
     * can reach its address, it serves the same default routes, and it presents the same TLS
     * identity and trust, e.g. for client certificates.
     */
    private static boolean servesClientsOf(Listener https, InetSocketAddress httpsAddress, Listener quic, InetSocketAddress quicAddress) {
        if (quic.config.isExposeDefaultRoutes() != https.config.isExposeDefaultRoutes()
            || !Objects.equals(quic.config.getKeyName(), https.config.getKeyName())
            || !Objects.equals(quic.config.getTrustName(), https.config.getTrustName())) {
            return false;
        }
        InetAddress quicHost = quicAddress.getAddress();
        InetAddress httpsHost = httpsAddress.getAddress();
        if (quicHost == null || httpsHost == null) {
            return false;
        }
        if (quicHost.isAnyLocalAddress()) {
            // an IPv6 wildcard socket is dual-stack, an IPv4 one does not serve IPv6 clients
            return quicHost instanceof Inet6Address || httpsHost instanceof Inet4Address;
        }
        return quicHost.equals(httpsHost);
    }

    /**
     * The {@code Alt-Svc} header that the HTTPS responses over HTTP/1.1 and HTTP/2 of a
     * connection carry to advertise HTTP/3, see {@link NettyHttpServerConfiguration.Http3Settings#isAltSvc()}.
     * The attribute of the listener is found once per connection, and read for each response: it
     * is set once all listeners are bound, and replaced when they are refreshed, which also
     * applies to the connections that are already open.
     *
     * @param channel The channel of the connection, or of a stream of it
     * @return Supplies the header value for each response, or {@code null} to send none
     */
    static Supplier<@Nullable String> altSvcHeader(Channel channel) {
        for (Channel c = channel; c != null; c = c.parent()) {
            if (c.hasAttr(ALT_SVC)) {
                Attribute<@Nullable AltSvcTarget> attribute = c.attr(ALT_SVC);
                return () -> {
                    // a lock-free volatile read
                    AltSvcTarget target = attribute.get();
                    return target == null ? null : target.get();
                };
            }
        }
        return () -> null;
    }

    @Nullable
    private EventLoopGroupConfiguration resolveWorkerConfiguration() {
        EventLoopGroupConfiguration workerConfig = serverConfiguration.getWorker();
        if (workerConfig == null) {
            workerConfig = nettyEmbeddedServices.getEventLoopGroupRegistry()
                    .getEventLoopGroupConfiguration(EventLoopGroupConfiguration.DEFAULT).orElse(null);
        } else {
            final String eventLoopGroupName = workerConfig.getName();
            if (!EventLoopGroupConfiguration.DEFAULT.equals(eventLoopGroupName)) {
                workerConfig = nettyEmbeddedServices.getEventLoopGroupRegistry()
                        .getEventLoopGroupConfiguration(eventLoopGroupName).orElse(workerConfig);
            }
        }
        return workerConfig;
    }

    @Override
    public NettyEmbeddedServer stop() {
        shutdownGracefullyBeforeStop();
        CompletableFuture<Void> contextStopped = null;
        synchronized (this) {
            if (stop(false)) {
                // only replaced here: the context stop calls stop() again, which stops nothing
                contextStopped = new CompletableFuture<>();
                applicationContextStopped.set(contextStopped);
            }
        }
        if (contextStopped != null) {
            // outside the server's lock, see start()
            stopApplicationContext(contextStopped);
        } else {
            // another thread is stopping the server, return once it has stopped the context too
            awaitApplicationContextStop(currentApplicationContextStop());
        }
        return this;
    }

    @Override
    public NettyEmbeddedServer stopServerOnly() {
        stop(true);
        return this;
    }

    /**
     * Stopping the server closes the connections it has accepted, cutting the requests in flight
     * on them. If graceful shutdown is enabled and stopping this server stops the application
     * context, run the graceful shutdown that the context stop would run first, so that those
     * requests can complete within the grace period. This is the path of the shutdown hook
     * registered by {@code Micronaut.run}. It must not hold the server's lock, see
     * {@link #start()}.
     */
    private void shutdownGracefullyBeforeStop() {
        // When the current thread holds the context's lock, this is the context stop calling
        // back into this server, after its ShutdownEvent has already run the graceful shutdown
        if (isDefault && isRunning() && applicationContext.isRunning() && !Thread.holdsLock(applicationContext)) {
            try {
                applicationContext.findBean(GracefulShutdownListener.class)
                    .ifPresent(GracefulShutdownListener::shutdownGracefully);
            } catch (RuntimeException e) {
                LOG.warn("Error in graceful shutdown before stopping the server: {}", e.getMessage(), e);
            }
        }
    }

    private boolean stop(boolean stopServerOnly) {
        RunState run = runState.get();
        if (run == null || run.phase != RunPhase.RUNNING) {
            return false;
        }
        // the listeners stay visible until the shutdown was announced, but only this stop owns the run
        RunState stopping = run.in(RunPhase.STOPPING);
        // only the sessions of this run: a start that follows registers its own
        Channel[] sessionsToClose = webSocketSessions.toArray(NO_SESSIONS);
        if (!runState.compareAndSet(run, stopping)) {
            return false;
        }
        stopInternal(stopping, stopServerOnly, true, sessionsToClose);
        return true;
    }

    @Nullable
    private List<Listener> activeListeners() {
        RunState run = runState.get();
        return run == null ? null : run.listeners;
    }

    @Override
    public void register(NettyServerCustomizer customizer) {
        Objects.requireNonNull(customizer, "customizer");
        rootCustomizer.add(customizer);
    }

    @Override
    @SuppressWarnings("InnerAssignmentCheck")
    public int getPort() {
        List<Listener> listenersLocal = activeListeners();

        // flags for determining failure reason
        boolean hasRandom = false;
        boolean hasUnix = false;
        if (listenersLocal == null) {
            // not started, try to infer from config
            for (NettyHttpServerConfiguration.NettyListenerConfiguration listenerCfg : listenerConfigurations) {
                switch (listenerCfg.getFamily()) {
                    case TCP, QUIC -> {
                        if (listenerCfg.getPort() == -1) {
                            hasRandom = true;
                        } else {
                            // found one \o/
                            return listenerCfg.getPort();
                        }
                    }
                    case UNIX -> hasUnix = true;
                    default -> {
                        // unknown
                    }
                }
            }
        } else {
            // started already, just use the localAddress() of each channel
            for (Listener listener : listenersLocal) {
                SocketAddress localAddress = Objects.requireNonNull(listener.serverChannel).localAddress();
                if (localAddress instanceof InetSocketAddress address) {
                    // found one \o/
                    return address.getPort();
                } else {
                    hasUnix = true;
                }
            }
        }
        // no eligible port
        if (hasRandom) {
            throw new UnsupportedOperationException("Retrieving the port from the server before it has started is not supported when binding to a random port");
        } else if (hasUnix) {
            throw new UnsupportedOperationException("Retrieving the port from the server is not supported for unix domain sockets");
        } else {
            throw new UnsupportedOperationException("Could not retrieve server port");
        }
    }

    @Override
    public String getHost() {
        return serverConfiguration.getHost()
                .orElseGet(() -> Optional.ofNullable(CachedEnvironment.getenv(Environment.HOSTNAME)).orElse(SocketUtils.LOCALHOST));
    }

    @Override
    public String getScheme() {
        return (sslConfiguration != null && sslConfiguration.isEnabled())
                ? io.micronaut.http.HttpRequest.SCHEME_HTTPS
                : io.micronaut.http.HttpRequest.SCHEME_HTTP;
    }

    @Override
    public URL getURL() {
        try {
            return new URL(getScheme() + "://" + getHost() + ':' + getPort());
        } catch (MalformedURLException e) {
            throw new ConfigurationException("Invalid server URL: " + e.getMessage(), e);
        }
    }

    @Override
    public URI getURI() {
        try {
            return new URI(getScheme() + "://" + getHost() + ':' + getPort());
        } catch (URISyntaxException e) {
            throw new ConfigurationException("Invalid server URL: " + e.getMessage(), e);
        }
    }

    @Override
    public URI getContextURI() {
        try {
            String contextPath = serverConfiguration.getContextPath();
            if (contextPath == null) {
                return getURI();
            }
            return new URI(getScheme() + "://" + getHost() + ':' + getPort() + contextPath);
        } catch (URISyntaxException e) {
            throw new ConfigurationException("Invalid server URL: " + e.getMessage(), e);
        }
    }

    @Override
    public ApplicationContext getApplicationContext() {
        return applicationContext;
    }

    @Override
    public ApplicationConfiguration getApplicationConfiguration() {
        return serverConfiguration.getApplicationConfiguration();
    }

    @Override
    public final Set<SocketAddress> getBoundAddresses() {
        RunState run = runState.get();
        // a stopping run keeps its listeners, whose channels stay active until their event loop closes them
        List<Listener> listeners = run == null || run.phase == RunPhase.STOPPING ? null : run.listeners;
        // startInternal publishes one Listener per configuration after each bind: a shorter list is still binding
        if (listeners == null || listeners.size() != listenerConfigurations.size()) {
            return Set.of();
        }
        Set<SocketAddress> addresses = new LinkedHashSet<>();
        for (Listener listener : listeners) {
            SocketAddress address = listeningAddress(listener);
            if (address == null) {
                return Set.of();
            }
            addresses.add(address);
        }
        return Collections.unmodifiableSet(addresses);
    }

    // Only a bound listening channel has its listener's address: a server socket, or the QUIC datagram channel,
    // bound whatever the server-socket flag says. A never-bound inherited fd is active on port 0. A TCP or UNIX
    // listener with accepted-fd also serves a connection from a socket of unknown address (QUIC ignores accepted-fd).
    private static @Nullable SocketAddress listeningAddress(Listener listener) {
        Channel channel = listener.serverChannel;
        if ((listener instanceof UdpListener || listener.config.getAcceptedFd() == null)
            && (channel instanceof ServerChannel || channel instanceof DatagramChannel) && channel.isActive()) {
            SocketAddress address = channel.localAddress();
            return address instanceof InetSocketAddress inet && inet.getPort() == 0 ? null : address;
        }
        return null;
    }

    @Override
    public final Set<Integer> getBoundPorts() {
        List<Listener> listeners = activeListeners();
        if (listeners == null) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(listeners.stream()
                .map(l -> Objects.requireNonNull(l.serverChannel).localAddress())
                .filter(InetSocketAddress.class::isInstance)
                .map(addr -> ((InetSocketAddress) addr).getPort())
                .collect(Collectors.<Integer, Set<Integer>>toCollection(LinkedHashSet::new)));
    }

    /**
     * @return The acceptor ("parent") event loop group in use, or {@code null} if the server has not been started
     */
    @Nullable
    EventLoopGroup getParentGroup() {
        RunState run = runState.get();
        return run == null ? null : run.parentGroup;
    }

    /**
     * @return The parent event loop group
     */
    @SuppressWarnings("WeakerAccess")
    protected EventLoopGroup createParentEventLoopGroup() {
        final NettyHttpServerConfiguration.Parent parent = serverConfiguration.getParent();
        return nettyEmbeddedServices.getEventLoopGroupRegistry()
                .getEventLoopGroup(parent != null ? parent.getName() : NettyHttpServerConfiguration.Parent.NAME)
                .orElseGet(() -> {
                    final EventLoopGroup newGroup = newEventLoopGroup(acceptorConfiguration(parent, resolveWorkerConfiguration()));
                    StartupState startup = starting;
                    if (startup != null) {
                        // tracked here: the start can fail before this hook returns to it
                        startup.parentGroup = newGroup;
                        startup.shutdownParent = true;
                    }
                    return newGroup;
                });
    }

    /**
     * Build the configuration for an acceptor ("parent") event loop group that is created and owned
     * by this server. The acceptor group only accepts incoming connections and hands them to the
     * worker group, so unless a thread count is configured explicitly it is sized to
     * {@value #DEFAULT_PARENT_THREADS} thread rather than to the worker group default of
     * {@link EventLoopGroupConfiguration#getThreadCoreRatio()} threads per core.
     *
     * <p>The acceptor group must use the same transport as the worker group: the server channel type is
     * derived from the worker configuration, and a native channel (for example epoll) cannot be
     * registered on a NIO event loop. The transport of the worker configuration is therefore used.</p>
     *
     * @param parent The configured parent event loop group settings, if any
     * @param workerConfig The resolved worker event loop group configuration, if any
     * @return The configuration to create the acceptor group from
     */
    private static EventLoopGroupConfiguration acceptorConfiguration(NettyHttpServerConfiguration.@Nullable Parent parent,
                                                                     @Nullable EventLoopGroupConfiguration workerConfig) {
        EventLoopGroupConfiguration source = parent == null ? new DefaultEventLoopGroupConfiguration() : parent;
        // an explicitly configured thread count is honoured as-is
        int threads = source.getNumThreads() != 0 ? source.getNumThreads() : DEFAULT_PARENT_THREADS;
        return new DefaultEventLoopGroupConfiguration(
            // keep a name the user configured; only the implicit acceptor group is called "parent"
            parent == null ? NettyHttpServerConfiguration.Parent.NAME : source.getName(),
            threads,
            source.getThreadCoreRatio(),
            source.getIoRatio().orElse(null),
            // the transport list below already reflects the (deprecated) native preference
            false,
            workerConfig != null ? workerConfig.getTransport() : source.getTransport(),
            source.getExecutorName().orElse(null),
            source.getShutdownQuietPeriod(),
            source.getShutdownTimeout(),
            source.isLoomCarrier()
        );
    }

    /**
     * @param workerConfig The worker configuration
     * @return The worker event loop group
     */
    @SuppressWarnings("WeakerAccess")
    protected EventLoopGroup createWorkerEventLoopGroup(@Nullable EventLoopGroupConfiguration workerConfig) {
        String configName = workerConfig != null ? workerConfig.getName() : EventLoopGroupConfiguration.DEFAULT;
        return nettyEmbeddedServices.getEventLoopGroupRegistry().getEventLoopGroup(configName)
                .orElseGet(() -> {
                    LOG.warn("The configuration for 'micronaut.server.netty.worker.{}' is deprecated. Use 'micronaut.netty.event-loops.default' configuration instead.", configName);
                    final EventLoopGroup newGroup = newEventLoopGroup(workerConfig);
                    StartupState startup = starting;
                    if (startup != null) {
                        // tracked here: the start can fail before this hook returns to it
                        startup.workerGroup = newGroup;
                        startup.shutdownWorker = true;
                    }
                    return newGroup;
                });
    }

    /**
     * @return The Netty server bootstrap
     */
    @SuppressWarnings("WeakerAccess")
    protected ServerBootstrap createServerBootstrap() {
        return new ServerBootstrap();
    }

    /**
     * Fail early when the named worker group of a listener cannot take the listener's channels,
     * e.g. a group whose transport differs from the one the listener's channels are built for.
     */
    private void checkListenerWorkers(NettyHttpServerConfiguration.NettyListenerConfiguration cfg, String groupName,
                                      EventLoopGroup listenerWorkers, @Nullable EventLoopGroupConfiguration listenerWorkerConfig) {
        NettyChannelType type = cfg.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.UNIX
            ? NettyChannelType.DOMAIN_SOCKET : NettyChannelType.CLIENT_SOCKET;
        Channel probe = nettyEmbeddedServices.getChannelInstance(type, listenerWorkerConfig);
        try {
            listenerWorkers.register(probe).syncUninterruptibly();
        } catch (Exception e) {
            throw new ConfigurationException("Listener '" + cfg.getName() + "' worker group '" + groupName + "' cannot register " + type, e);
        } finally {
            if (probe.isRegistered()) {
                probe.close().syncUninterruptibly();
            } else {
                probe.unsafe().closeForcibly();
            }
        }
    }

    /**
     * The provider of sockets that outlive this server, when there is one and the listener's transport is NIO, the
     * only one whose server channel can be built over a socket it does not own.
     */
    @Nullable
    private RetainedServerSockets retainedServerSockets(ServerBootstrap bootstrap) {
        if (!(bootstrap.config().group() instanceof IoEventLoopGroup group) || !group.isIoType(NioIoHandler.class)) {
            return null;
        }
        return applicationContext.findBean(RetainedServerSockets.class).orElse(null);
    }

    /**
     * Resolve the TLS key exchange groups before binding: the SSL context of a listener is built
     * while its channel initializes, where a failure only closes the channel.
     */
    private void validateKeyExchangeGroups(NettyHttpServerConfiguration.NettyListenerConfiguration cfg) {
        ServerSslConfiguration ssl = sslConfiguration;
        if (ssl == null || !KeyExchangeGroups.isConfigured(ssl)) {
            return;
        }
        if (cfg.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC) {
            QuicTlsUtils.keyExchangeGroups(ssl);
        } else if (cfg.isSsl()) {
            SSLContext provided = ssl.getSslContext();
            String contextName = ssl.getContextName();
            if (provided == null && contextName != null) {
                provided = applicationContext.getBean(SSLContext.class, Qualifiers.byName(contextName));
            }
            if (provided != null) {
                KeyExchangeGroups.resolve(ssl, KeyExchangeGroups.jdkSupport(provided), "JDK");
            } else {
                NettyTlsUtils.keyExchangeGroups(ssl, NettyTlsUtils.useOpenssl(ssl));
            }
        }
    }

    private EventLoopGroup listenerGroup(NettyHttpServerConfiguration.NettyListenerConfiguration listener, String name) {
        return nettyEmbeddedServices.getEventLoopGroupRegistry().getEventLoopGroup(name)
            .orElseThrow(() -> new ConfigurationException("No event loop group '" + name + "' for listener '" + listener.getName() + "'"));
    }

    private Listener bind(Supplier<ServerBootstrap> serverBootstrap, Supplier<Bootstrap> udpBootstrap, Supplier<Bootstrap> acceptedBootstrap, NettyHttpServerConfiguration.NettyListenerConfiguration cfg, @Nullable EventLoopGroupConfiguration workerConfig, EventLoopGroup workerGroup, EventLoopGroup parentGroup) {
        logBind(cfg);

        Listener listener = null;
        try {
            validateKeyExchangeGroups(cfg);
            String groupName = cfg.getEventLoopGroup();
            EventLoopGroupRegistry registry = nettyEmbeddedServices.getEventLoopGroupRegistry();
            EventLoopGroupConfiguration listenerWorkerConfig = groupName == null ? workerConfig : registry.getEventLoopGroupConfiguration(groupName)
                .orElseThrow(() -> new ConfigurationException("No event loop configuration '" + groupName + "' for listener '" + cfg.getName() + "'"));
            EventLoopGroup listenerWorkers = groupName == null ? workerGroup : listenerGroup(cfg, groupName);
            EventLoopGroup listenerParents = cfg.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC || cfg.getParentEventLoopGroup() == null
                ? parentGroup : listenerGroup(cfg, cfg.getParentEventLoopGroup());
            if (groupName != null && cfg.getFamily() != NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC) {
                checkListenerWorkers(cfg, groupName, listenerWorkers, listenerWorkerConfig);
            }
            Integer fd = cfg.getFd();
            if (cfg.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC && cfg.isProxyProtocol()) {
                throw new ConfigurationException("The PROXY protocol is not supported for QUIC (HTTP/3) listener '" + cfg.getName() + "'");
            }
            if (cfg.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC) {
                ChannelFuture future;
                listener = new UdpListener(cfg, listenerWorkers);
                Bootstrap listenerBootstrap = udpBootstrap.get().clone().group(listenerWorkers)
                    .handler(listener)
                    .channelFactory(() -> {
                        if (fd != null) {
                            return nettyEmbeddedServices.getChannelInstance(NettyChannelType.DATAGRAM_SOCKET, listenerWorkerConfig, null, fd);
                        } else {
                            return nettyEmbeddedServices.getChannelInstance(NettyChannelType.DATAGRAM_SOCKET, listenerWorkerConfig);
                        }
                    });
                int port = cfg.getPort();
                if (port == -1) {
                    port = 0;
                }
                if (cfg.isBind()) {
                    if (cfg.getHost() == null) {
                        future = listenerBootstrap.bind(port);
                    } else {
                        future = listenerBootstrap.bind(cfg.getHost(), port);
                    }
                } else {
                    future = listenerBootstrap.register();
                }
                future.syncUninterruptibly();
            } else {
                listener = new Listener(cfg, listenerWorkers);
                Listener tcpListener = listener;
                Channel parent;
                if (cfg.isServerSocket()) {
                    ChannelFuture future;
                    ServerBootstrap listenerBootstrap = serverBootstrap.get().clone().group(listenerParents, listenerWorkers)
                        // this initializer runs before the actual bind operation, so we can be sure
                        // setServerChannel has been called by the time bind runs.
                        .handler(new ChannelInitializer<Channel>() {
                            @Override
                            protected void initChannel(Channel ch) {
                                tcpListener.setServerChannel(ch);
                            }
                        })
                        .childHandler(listener);
                    switch (cfg.getFamily()) {
                        case TCP:
                            int port = cfg.getPort();
                            if (port == -1) {
                                port = 0;
                            }
                            RetainedServerSockets retainedSockets = fd == null && cfg.isBind() ? retainedServerSockets(listenerBootstrap) : null;
                            java.nio.channels.ServerSocketChannel retained = retainedSockets == null ? null : retainedSockets.serverSocket(cfg.getHost(), port);
                            listenerBootstrap.channelFactory(() -> {
                                if (retained != null) {
                                    // a socket that outlives this server: accept on it, and leave it bound when this server stops
                                    return new RetainedNioServerSocketChannel(retained);
                                } else if (fd != null) {
                                    return (ServerSocketChannel) nettyEmbeddedServices.getChannelInstance(NettyChannelType.SERVER_SOCKET, listenerWorkerConfig, null, fd);
                                } else {
                                    return (ServerSocketChannel) nettyEmbeddedServices.getChannelInstance(NettyChannelType.SERVER_SOCKET, listenerWorkerConfig);
                                }
                            });
                            if (retained != null) {
                                future = listenerBootstrap.register().syncUninterruptibly();
                                Objects.requireNonNull(retainedSockets).accepting(retained, future.channel());
                            } else if (cfg.isBind()) {
                                // a random HTTPS port must also be free for UDP, where the implicit HTTP/3 listener binds next
                                String host = cfg.getHost();
                                boolean pairedWithHttp3 = port == 0 && fd == null && cfg == implicitHttpsListener && implicitHttp3Listener != null;
                                IntPredicate udpTaken = pairedWithHttp3 ? p -> isUdpPortTaken(host, p) : p -> false;
                                if (host == null) {
                                    IntPredicate loopbackTaken = CHECK_LOOPBACK_PORT_SHADOWING ? NettyHttpServer::isLoopbackPortTaken : p -> false;
                                    future = port == 0 && fd == null ? bindRandomWildcardPort(listenerBootstrap, loopbackTaken.or(udpTaken)) : listenerBootstrap.bind(port);
                                } else if (pairedWithHttp3) {
                                    future = bindRandomPort(() -> listenerBootstrap.bind(host, 0), udpTaken);
                                } else {
                                    future = listenerBootstrap.bind(host, port);
                                }
                            } else {
                                future = listenerBootstrap.register();
                            }
                            break;
                        case UNIX:
                            listenerBootstrap.channelFactory(() -> {
                                if (fd != null) {
                                    return (ServerChannel) nettyEmbeddedServices.getChannelInstance(NettyChannelType.DOMAIN_SERVER_SOCKET, listenerWorkerConfig, null, fd);
                                } else {
                                    return (ServerChannel) nettyEmbeddedServices.getChannelInstance(NettyChannelType.DOMAIN_SERVER_SOCKET, listenerWorkerConfig);
                                }
                            });
                            if (cfg.isBind()) {
                                if (((IoEventLoopGroup) listenerBootstrap.config().group()).isIoType(NioIoHandler.class)) {
                                    // jdk UnixDomainSocketAddress
                                    future = listenerBootstrap.bind(UnixDomainSocketAddress.of(cfg.getPath()));
                                } else {
                                    // netty DomainSocketAddress (epoll/kqueue)
                                    future = listenerBootstrap.bind(DomainSocketHolder.makeDomainSocketAddress(Objects.requireNonNull(cfg.getPath())));
                                }
                            } else {
                                future = listenerBootstrap.register();
                            }
                            break;
                        default:
                            throw new UnsupportedOperationException("Unsupported family: " + cfg.getFamily());
                    }
                    future.syncUninterruptibly();
                    parent = future.channel();
                } else {
                    parent = null;
                }
                Integer acceptedFd = cfg.getAcceptedFd();
                if (acceptedFd != null) {
                    ChannelFactory<Channel> cf = switch (cfg.getFamily()) {
                        case TCP ->
                            () -> nettyEmbeddedServices.getChannelInstance(NettyChannelType.CLIENT_SOCKET, listenerWorkerConfig, parent, acceptedFd);
                        case UNIX ->
                            () -> nettyEmbeddedServices.getChannelInstance(NettyChannelType.DOMAIN_SOCKET, listenerWorkerConfig, parent, acceptedFd);
                        default ->
                            throw new UnsupportedOperationException("Unsupported family: " + cfg.getFamily());
                    };
                    if (parent == null) {
                        // if isServerSocket is false, use our connection channel as the "server channel".
                        ChannelFactory<Channel> innerFactory = cf;
                        cf = () -> {
                            Channel ch = innerFactory.newChannel();
                            tcpListener.setServerChannel(ch);
                            return ch;
                        };
                    }
                    acceptedBootstrap.get().clone().group(listenerWorkers)
                        .handler(listener)
                        .channelFactory(cf)
                        .register()
                        .syncUninterruptibly();
                }
            }
            return listener;
        } catch (Exception e) {
            if (listener != null) {
                listener.closeServerChannel();
                listener.closeConnections();
                listener.clean();
            }
            // syncUninterruptibly will rethrow a checked BindException as unchecked, so this value can be true
            @SuppressWarnings("ConstantConditions")
            final boolean isBindError = e instanceof BindException;
            if (LOG.isErrorEnabled()) {
                //noinspection ConstantConditions
                if (isBindError) {
                    LOG.error("Unable to start server. Port {} already in use.", displayAddress(cfg));
                } else {
                    LOG.error("Error starting Micronaut server: {}", e.getMessage(), e);
                }
            }
            // the start stops the listeners bound before this one
            throw new ServerStartupException("Unable to start Micronaut listener '" + cfg.getName() + "' on " + displayAddress(cfg) + " (worker group: " + cfg.getEventLoopGroup() + ", parent group: " + cfg.getParentEventLoopGroup() + ")", e);
        }
    }

    /**
     * Bind a listener to a random port on the wildcard address.
     * <p>
     * On macOS (and the BSDs), a dual-stack wildcard socket that binds port 0 can be assigned a
     * port that another socket already listens on at a loopback address, for example a Gradle
     * worker or another JVM's server bound to {@code 127.0.0.1}. Connections to
     * {@code localhost} then reach that more specific listener instead of this server, and the
     * client sees the connection closed or reset without the server ever accepting it. When
     * that happens, the listener is bound again to get a different port.
     *
     * @param bootstrap The listener bootstrap
     * @param portTaken Whether another listener shadows the given port
     * @return The bind future, already completed
     */
    static ChannelFuture bindRandomWildcardPort(ServerBootstrap bootstrap, IntPredicate portTaken) {
        return bindRandomPort(() -> bootstrap.bind(0), portTaken);
    }

    /**
     * Bind a listener to a random port, and bind again while the port it got is taken.
     *
     * @param bind Binds the listener to a random port
     * @param portTaken Whether the given port is taken elsewhere, e.g. by another listener
     * @return The bind future, already completed
     */
    static ChannelFuture bindRandomPort(Supplier<ChannelFuture> bind, IntPredicate portTaken) {
        for (int attempt = 1; ; attempt++) {
            ChannelFuture future = bind.get().syncUninterruptibly();
            if (attempt >= MAX_RANDOM_PORT_BIND_ATTEMPTS
                || !(future.channel().localAddress() instanceof InetSocketAddress address)
                || !portTaken.test(address.getPort())) {
                return future;
            }
            LOG.debug("Random port {} is already used elsewhere, binding again", address.getPort());
            future.channel().close().syncUninterruptibly();
        }
    }

    /**
     * Check whether a UDP socket can not be bound to the given port, so that the implicit HTTP/3
     * listener could not share the random port of the HTTPS listener. The probe is closed
     * before the HTTP/3 listener binds, so this narrows the window rather than closing it.
     *
     * @param host The host the HTTP/3 listener binds to, or {@code null} for the wildcard address
     * @param port The port
     * @return {@code true} if the port is taken for UDP
     */
    static boolean isUdpPortTaken(@Nullable String host, int port) {
        try (java.nio.channels.DatagramChannel probe = java.nio.channels.DatagramChannel.open()) {
            probe.bind(host == null ? new InetSocketAddress(port) : new InetSocketAddress(host, port));
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Check whether another socket listens on the given port at a loopback address. The probe
     * socket sets {@code SO_REUSEADDR}, so on the BSD socket layer it only conflicts with a
     * socket bound to exactly that address, and not with our own wildcard listener. This does
     * not hold on Linux, where our own listener conflicts with the probe, but Linux never assigns
     * a random port that is shadowed like this in the first place.
     *
     * @param port The port
     * @return {@code true} if the port is taken at {@code 127.0.0.1} or {@code ::1}
     */
    static boolean isLoopbackPortTaken(int port) {
        return isPortTaken(StandardProtocolFamily.INET, new InetSocketAddress(NetUtil.LOCALHOST4, port))
            || isPortTaken(StandardProtocolFamily.INET6, new InetSocketAddress(NetUtil.LOCALHOST6, port));
    }

    private static boolean isPortTaken(StandardProtocolFamily family, InetSocketAddress address) {
        try (java.nio.channels.ServerSocketChannel probe = java.nio.channels.ServerSocketChannel.open(family)) {
            probe.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            probe.bind(address);
            return false;
        } catch (IOException | UnsupportedOperationException e) {
            // anything but a bind failure, e.g. the protocol family is not available, does not
            // mean the port is taken
            return e instanceof BindException;
        }
    }

    private void logBind(NettyHttpServerConfiguration.NettyListenerConfiguration cfg) {
        Optional<String> applicationName = serverConfiguration.getApplicationConfiguration().getName();
        if (applicationName.isPresent()) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Binding {} server to {}", applicationName.get(), displayAddress(cfg));
            }
        } else {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Binding server to {}", displayAddress(cfg));
            }
        }
    }

    private static String displayAddress(NettyHttpServerConfiguration.NettyListenerConfiguration cfg) {
        return switch (cfg.getFamily()) {
            case TCP, QUIC -> cfg.getHost() == null ? "*:" + cfg.getPort() : cfg.getHost() + ":" + cfg.getPort();
            case UNIX -> {
                if (cfg.getPath() == null) {
                    yield cfg.getFd() == null ? "unix:accepted-fd:" + cfg.getAcceptedFd() : "unix:fd:" + cfg.getFd();
                } else {
                    if (cfg.getPath().startsWith("\0")) {
                        yield "unix:@" + cfg.getPath().substring(1);
                    } else {
                        yield "unix:" + cfg.getPath();
                    }
                }
            }
        };
    }

    public static <T> CompletionStage<T> toCompletionStage(Future<T> future) {
        CompletableFuture<T> cf = new CompletableFuture<>();
        if (future.isDone()) {
            // addListener can fail when the underlying event loop is already shut down
            if (future.isSuccess()) {
                cf.complete(future.getNow());
            } else {
                cf.completeExceptionally(future.cause());
            }
        } else {
            future.addListener((GenericFutureListener<Future<T>>) f -> {
                if (f.isSuccess()) {
                    cf.complete(f.getNow());
                } else {
                    cf.completeExceptionally(f.cause());
                }
            });
        }
        return cf;
    }

    private void fireStartupEvents() {
        applicationContext.getEventPublisher(ServerStartupEvent.class)
                .publishEvent(new ServerStartupEvent(this));
    }

    private void logShutdownErrorIfNecessary(Future<?> future) {
        if (!future.isSuccess() && LOG.isWarnEnabled()) {
            Throwable e = future.cause();
            LOG.warn("Error stopping Micronaut server: {}", e.getMessage(), e);
        }
    }

    /**
     * Stop a run that was detached from this server.
     *
     * @param run            The run
     * @param stopServerOnly Whether to wait for the event loop groups to shut down
     * @param notifyShutdown Whether to publish the shutdown event
     * @param sessionsToClose The WebSocket sessions of the run
     */
    private void stopInternal(RunState run, boolean stopServerOnly, boolean notifyShutdown, Channel[] sessionsToClose) {
        List<Future<?>> futures = new ArrayList<>(2);
        try {
            // the watch belongs to the run: it is released whether or not a later start has published
            // its own run, and before anything here can block, so that no change reaches a detached run
            BeanWatch watch = run.configurationWatch.getAndSet(null);
            if (watch != null) {
                watch.close();
            }
            // Close the listening channels first, so that the addresses they are bound to are
            // released by the time this method returns. This has to happen independently of the
            // event loop groups: those are only shut down here if this server created them, and
            // even then the listening channel would otherwise stay open for the duration of the
            // shutdown quiet period.
            List<Listener> listenersToClose = run.listeners;
            for (Listener listener : listenersToClose) {
                listener.closeServerChannel();
            }
            // Closing the listening channels only stops new connections from being accepted.
            // The connections that were accepted before still have a fully functional pipeline
            // on the worker group, which is normally shared and therefore not shut down here at
            // all, so a client holding a keep-alive connection could dispatch a brand new
            // request after this method returned. Close those connections too, so that the
            // server is quiescent once stop()/stopServerOnly() returns.
            for (Listener listener : listenersToClose) {
                listener.closeConnections();
            }
            if (run.shutdownParent) {
                EventLoopGroup parentGroup = Objects.requireNonNull(run.parentGroup);
                EventLoopGroupConfiguration parent = serverConfiguration.getParent();
                if (parent != null) {
                    long quietPeriod = parent.getShutdownQuietPeriod().toMillis();
                    long timeout = parent.getShutdownTimeout().toMillis();
                    futures.add(
                        parentGroup.shutdownGracefully(quietPeriod, timeout, TimeUnit.MILLISECONDS)
                            .addListener(this::logShutdownErrorIfNecessary)
                    );
                } else {
                    futures.add(
                        parentGroup.shutdownGracefully()
                            .addListener(this::logShutdownErrorIfNecessary)
                    );
                }
            }
            if (run.shutdownWorker) {
                futures.add(
                    Objects.requireNonNull(run.workerGroup).shutdownGracefully()
                        .addListener(this::logShutdownErrorIfNecessary)
                );
            }
            for (Channel session : sessionsToClose) {
                session.close();
            }
            if (notifyShutdown) {
                publishShutdownEvent();
            }
            for (Listener listener : listenersToClose) {
                listener.clean();
            }
            // a start that ran since this stop began has published its own run, which stays
            runState.compareAndSet(run, null);

            // If we are only stopping the server, we need to wait for the futures to complete otherwise
            // when CRaC is trying to take a snapshot it will capture objects in flow of shutting down.
            if (stopServerOnly) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Waiting for graceful shutdown to complete");
                }
                for (Future<?> future : futures) {
                    future.awaitUninterruptibly();
                }
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Done...");
                }
            }
        } catch (Throwable e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error stopping Micronaut server: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * Stop the application context if this is the default server, then let a waiting
     * {@link #start()} proceed. This must not be called while holding the server's lock: stopping
     * the context stops this server, which takes that lock.
     *
     * @param contextStopped Completed once the context is stopped
     */
    private void stopApplicationContext(CompletableFuture<Void> contextStopped) {
        try {
            if (isDefault && applicationContext.isRunning()) {
                applicationContext.stop();
            }
        } catch (Throwable e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error stopping Micronaut server: {}", e.getMessage(), e);
            }
        } finally {
            contextStopped.complete(null);
        }
    }

    private CompletableFuture<Void> currentApplicationContextStop() {
        return Objects.requireNonNull(applicationContextStopped.get());
    }

    /**
     * Wait for a stop of the application context run by {@link #stopApplicationContext}, unless
     * the current thread holds the context's lock: it is then either that stop calling back into
     * this server, from a shutdown listener or by destroying it, or a stop of the context that
     * the stop we would wait for is itself waiting on.
     *
     * @param contextStopped Completed once the context is stopped
     */
    private void awaitApplicationContextStop(CompletableFuture<Void> contextStopped) {
        // This relies on DefaultBeanContext.start()/stop() (and DefaultApplicationContext.stop())
        // being synchronized on the context instance. If they move to a private lock, or another
        // ApplicationContext implementation is used, holdsLock is false here, and a stop calling
        // back into this server would join its own pending future and hang.
        if (!Thread.holdsLock(applicationContext)) {
            contextStopped.join();
        }
    }

    private EventLoopGroup newEventLoopGroup(@Nullable EventLoopGroupConfiguration config) {
        if (config != null) {
            ExecutorService executorService = config.getExecutorName()
                    .flatMap(name -> applicationContext.findBean(ExecutorService.class, Qualifiers.byName(name))).orElse(null);
            if (executorService != null) {
                return nettyEmbeddedServices.createEventLoopGroup(
                        config,
                        executorService
                );
            } else {
                return nettyEmbeddedServices.createEventLoopGroup(
                        config
                );
            }
        } else {
            return nettyEmbeddedServices.createEventLoopGroup(
                    new DefaultEventLoopGroupConfiguration()
            );
        }
    }

    private void processOptions(Map<ChannelOption, Object> options, BiConsumer<ChannelOption, Object> biConsumer) {
        final ChannelOptionFactory channelOptionFactory = nettyEmbeddedServices.getChannelOptionFactory();
        options.forEach((option, value) -> biConsumer.accept(option,
                channelOptionFactory.convertValue(option, value, environment)));
    }

    @Override
    public void addChannel(Channel channel) {
        this.webSocketSessions.add(channel);
    }

    @Override
    public void removeChannel(Channel channel) {
        this.webSocketSessions.remove(channel);
    }

    @Override
    public ChannelGroup getChannelGroup() {
        return this.webSocketSessions;
    }

    /**
     * @return {@link io.micronaut.http.server.netty.NettyHttpServer} which implements {@link WebSocketSessionRepository}
     */
    public WebSocketSessionRepository getWebSocketSessionRepository() {
        return this;
    }

    @Override
    public boolean isClientChannel() {
        return false;
    }

    @Override
    public void doOnConnect(ChannelPipelineListener listener) {
        this.pipelineListeners.add(Objects.requireNonNull(listener, "The listener cannot be null"));
    }

    @Override
    public Set<String> getObservedConfigurationPrefixes() {
        return Set.of(HttpServerConfiguration.PREFIX, SslConfiguration.PREFIX);
    }

    @Override
    public CompletionStage<?> shutdownGracefully() {
        List<Listener> listeners = activeListeners();
        if (listeners == null) {
            return CompletableFuture.completedStage(null);
        }
        return GracefulShutdownCapable.shutdownAll(listeners.stream());
    }

    @Override
    public OptionalLong reportActiveTasks() {
        List<Listener> listeners = activeListeners();
        if (listeners == null) {
            return OptionalLong.empty();
        }
        return GracefulShutdownCapable.combineActiveTasks(listeners);
    }

    @Override
    public void onApplicationEvent(RefreshEvent event) {
        RunState run = runState.get();
        if (run != null && run.configurationWatch.get() != null) {
            // the configuration watch, which the refresh runs before this event, did the work
            return;
        }
        refreshListeners(activeListeners());
    }

    /**
     * Watches the server's configuration prefixes: anything under them rebuilds the pipelines, so that
     * SSL settings, timeouts and logging apply; the port and the host cannot change under bound sockets. A change
     * that touches them answers that it needs a restart, after the rest of it was applied. The watch is held
     * by the run, whose stop closes it.
     *
     * @param run The run that owns the watch
     */
    private void watchConfiguration(RunState run) {
        if (!(applicationContext instanceof WatchableBeanContext watchable)) {
            return;
        }
        ReloadingConfigurationWatcher watcher = change -> {
            // a refresh of everything names no key: it rebuilds the pipelines, as the refresh endpoint always has
            List<String> boundKeys = change.all() ? List.of() : change.changed().stream()
                .filter(key -> ConfigurationChange.ofKeys(Set.of(key)).touchesAny(BOUND_ADDRESS_PROPERTIES)
                    // whether the implicit HTTP/3 listener can be served at all depends on TLS 1.3
                    || implicitHttp3Listener != null && ConfigurationChange.ofKeys(Set.of(key)).touchesAny(TLS_PROTOCOL_PROPERTIES))
                .sorted()
                .toList();
            if (!isCurrent(run)) {
                // a callback of a watch that a stop, and possibly a later start, has already replaced
                return ReloadingConfigurationWatcher.Outcome.IGNORED;
            }
            if (boundKeys.isEmpty()) {
                applyConfigurationChange(change, run.listeners);
                return ReloadingConfigurationWatcher.Outcome.APPLIED;
            }
            if (boundKeys.size() < change.changed().size()) {
                // the rest of the change still reaches new connections now
                try {
                    applyConfigurationChange(change, run.listeners);
                } catch (RuntimeException e) {
                    LOG.warn("Failed to apply the configuration change to the running server: {}", e.getMessage(), e);
                }
            }
            LOG.warn("The running server cannot apply the change of {}: it takes effect when the server is restarted", boundKeys);
            return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
        };
        BeanWatch serverWatch = watchable.configuration(HttpServerConfiguration.PREFIX).watchReloading(watcher);
        BeanWatch sslWatch = watchable.configuration(SslConfiguration.PREFIX).watchReloading(watcher);
        run.configurationWatch.set(new BeanWatch() {
            @Override
            public void close() {
                serverWatch.close();
                sslWatch.close();
            }

            @Override
            public boolean isActive() {
                return serverWatch.isActive() || sslWatch.isActive();
            }
        });
    }

    @SuppressWarnings("java:S1181") // logged as the enclosing stop always has, but the run is still released
    private void publishShutdownEvent() {
        try {
            applicationContext.getEventPublisher(ServerShutdownEvent.class).publishEvent(new ServerShutdownEvent(this));
        } catch (Throwable e) {
            LOG.error("Error stopping Micronaut server: {}", e.getMessage(), e);
        }
    }

    private boolean isCurrent(RunState run) {
        RunState current = runState.get();
        return current != null && current.listeners == run.listeners;
    }

    private void applyConfigurationChange(ConfigurationChange change, List<Listener> listeners) {
        ServerSslBuilder sslBuilder = nettyEmbeddedServices.getServerSslBuilder();
        if (sslBuilder != null && (change.all() || change.touches(SslConfiguration.PREFIX) || change.touches(ServerSslConfiguration.PREFIX))) {
            // before the pipelines are rebuilt, and not after, as the legacy listener used to: a store file
            // replaced in place keeps its path, and must be read again
            sslBuilder.invalidate();
        }
        // only the listeners of the run that owns the watch: a restart since the callback began has its own watch
        refreshListeners(listeners);
    }

    private void refreshListeners(@Nullable List<Listener> listeners) {
        // rebuild the NettyHttpServerInitializer in the server bootstrap to apply changes: re-configuration
        // to HTTPS settings, read-timeouts, logging etc.; configuration properties are refreshed already
        if (listeners != null) {
            for (Listener listener : listeners) {
                listener.refresh();
            }
            // e.g. a changed max age, see BOUND_ADDRESS_PROPERTIES
            updateAltSvc(listeners);
        }
    }

    final void triggerPipelineListeners(ChannelPipeline pipeline) {
        for (ChannelPipelineListener pipelineListener : pipelineListeners) {
            pipelineListener.onConnect(pipeline);
        }
    }

    private HttpPipelineBuilder createPipelineBuilder(NettyServerCustomizer customizer, boolean quic) {
        Objects.requireNonNull(customizer, "customizer");
        return new HttpPipelineBuilder(NettyHttpServer.this, nettyEmbeddedServices, sslConfiguration, routingHandler, hostResolver, customizer, quic);
    }

    /**
     * Builds Embedded Channel.
     *
     * @param ssl whether to enable SSL
     * @return The embedded channel with our server handlers
     */
    @Internal
    public EmbeddedChannel buildEmbeddedChannel(boolean ssl) {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelDuplexHandler() {
            // work around https://github.com/netty/netty/pull/13730

            boolean reading = false;
            @Nullable
            ChannelPromise closePromise;

            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                reading = true;
                ctx.fireChannelRead(msg);
                reading = false;
                ChannelPromise closePromise = this.closePromise;
                if (closePromise != null) {
                    this.closePromise = null;
                    ctx.close(closePromise);
                }
            }

            @Override
            public void close(ChannelHandlerContext ctx, ChannelPromise promise) throws Exception {
                if (reading) {
                    closePromise = promise;
                } else {
                    ctx.close(promise);
                }
            }
        });
        buildEmbeddedChannel(channel, ssl);
        return channel;
    }

    /**
     * Builds Embedded Channel.
     *
     * @param prototype The embedded channel to add our handlers to
     * @param ssl whether to enable SSL
     */
    @Internal
    public void buildEmbeddedChannel(EmbeddedChannel prototype, boolean ssl) {
        HttpPipelineBuilder builder = createPipelineBuilder(rootCustomizer, false);
        SslContextHolder sslContextHolder = ssl ? createLegacySslContextHolder(false) : null;
        builder.new ConnectionPipeline(prototype, sslContextHolder).initChannel();
    }

    @Nullable
    static Predicate<String> inclusionPredicate(NettyHttpServerConfiguration.AccessLogger config) {
        List<String> exclusions = config.getExclusions();
        if (CollectionUtils.isEmpty(exclusions)) {
            return null;
        } else {
            // Don't do this inside the predicate to avoid compiling every request
            List<Pattern> patterns = exclusions.stream().map(Pattern::compile).toList();
            return uri -> patterns.stream().noneMatch(pattern -> pattern.matcher(uri).matches());
        }
    }

    private SslContextHolder createLegacySslContextHolder(boolean quic) {
        SslContext sslContext = nettyEmbeddedServices.getServerSslBuilder() != null && !quic ? nettyEmbeddedServices.getServerSslBuilder().build().orElse(null) : null;
        QuicSslContext quicSslContext = quic ? Objects.requireNonNull(nettyEmbeddedServices.getServerSslBuilder()).buildQuic().orElse(null) : null;
        return new SslContextHolder(sslContext, quicSslContext);
    }

    /**
     * How far a run has come.
     */
    private enum RunPhase {
        /**
         * The listeners are being bound, or the startup events are published.
         */
        STARTING,
        RUNNING,
        /**
         * A stop owns the run. The listeners are visible until the shutdown was announced.
         */
        STOPPING
    }

    /**
     * The resources of one run of the server.
     *
     * @param workerGroup    The worker group, if created
     * @param parentGroup    The acceptor group, if created
     * @param shutdownWorker Whether the server created the worker group, and shuts it down
     * @param shutdownParent Whether the server created the acceptor group, and shuts it down
     * @param listeners      The listeners of the run
     * @param phase          How far the run has come
     * @param configurationWatch The holder of the run's configuration watch, shared by every phase of
     *                       the run: a change under the server's prefixes rebuilds the pipelines, and a
     *                       change to what the sockets are bound to answers that only a restart applies it
     */
    private record RunState(
        @Nullable EventLoopGroup workerGroup,
        @Nullable EventLoopGroup parentGroup,
        boolean shutdownWorker,
        boolean shutdownParent,
        List<Listener> listeners,
        RunPhase phase,
        AtomicReference<@Nullable BeanWatch> configurationWatch
    ) {
        RunState in(RunPhase next) {
            return new RunState(workerGroup, parentGroup, shutdownWorker, shutdownParent, listeners, next, configurationWatch);
        }
    }

    /**
     * Tracks the event loop groups of a start as the protected hooks create them, so that a start
     * that fails releases them.
     */
    private static final class StartupState {
        @Nullable EventLoopGroup workerGroup;
        @Nullable EventLoopGroup parentGroup;
        boolean shutdownWorker;
        boolean shutdownParent;
        final AtomicReference<@Nullable BeanWatch> configurationWatch = new AtomicReference<>();

        RunState run(List<Listener> listeners) {
            return new RunState(workerGroup, parentGroup, shutdownWorker, shutdownParent, listeners, RunPhase.STARTING, configurationWatch);
        }
    }

    private class Listener extends ChannelInitializer<Channel> implements GracefulShutdownCapable {
        @Nullable
        Channel serverChannel;
        @Nullable
        NettyServerCustomizer listenerCustomizer;
        NettyHttpServerConfiguration.NettyListenerConfiguration config;
        final SslContextAutoLoader contextWrapper = new SslContextAutoLoader(LOG) {
            @Override
            protected BeanProvider<CertificateProvider> certificateProviders() {
                return nettyEmbeddedServices.getCertificateProviders();
            }

            @Override
            protected SslConfiguration sslConfiguration() {
                return Objects.requireNonNull(sslConfiguration);
            }

            @Override
            protected boolean quic() {
                return config.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC;
            }

            @Override
            protected SslContextHolder createLegacy() {
                return createLegacySslContextHolder(quic());
            }

            @Override
            protected @Nullable SSLContext providedSslContext() {
                ServerSslConfiguration ssl = Objects.requireNonNull(sslConfiguration);
                SSLContext provided = ssl.getSslContext();
                String contextName = ssl.getContextName();
                if (provided == null && contextName != null) {
                    provided = applicationContext.getBean(SSLContext.class, Qualifiers.byName(contextName));
                }
                return provided;
            }

            @Override
            protected NettySslContextBuilder builder() {
                NettySslContextBuilder builder = nettyEmbeddedServices.getSslFactory().serverBuilder(config);
                if (serverConfiguration.getHttpVersion() == HttpVersion.HTTP_2_0) {
                    builder.http2();
                }
                return builder;
            }
        };

        @Nullable
        volatile HttpPipelineBuilder httpPipelineBuilder;

        final Set<HttpPipelineBuilder.ConnectionPipeline> activeConnections = ConcurrentHashMap.newKeySet();

        final EventLoopGroup listenerWorkers;

        private boolean cleaned;

        Listener(NettyHttpServerConfiguration.NettyListenerConfiguration config, EventLoopGroup listenerWorkers) {
            this.config = config;
            this.listenerWorkers = listenerWorkers;
        }

        /**
         * Release the SSL context of this listener for good: a refresh that was already under way when
         * the run stopped must not load it again.
         */
        synchronized void clean() {
            cleaned = true;
            contextWrapper.clear();
        }

        /**
         * Close the channel this listener accepts connections on and wait for the close to
         * complete, so that the address it is bound to is free again once this method returns.
         */
        void closeServerChannel() {
            Channel channel = serverChannel;
            if (channel == null) {
                return;
            }
            ChannelFuture closeFuture = channel.close()
                .addListener(NettyHttpServer.this::logShutdownErrorIfNecessary);
            EventLoop eventLoop = channel.eventLoop();
            if (eventLoop.inEventLoop()) {
                // waiting on the event loop of the channel itself would deadlock
                return;
            }
            long timeout = closeWaitMillis();
            if (!closeFuture.awaitUninterruptibly(timeout, TimeUnit.MILLISECONDS)) {
                LOG.warn("Listener channel {} did not close within {}ms, continuing shutdown", channel, timeout);
                return;
            }
            // Completing the close future is not the last step: the event loop still has to
            // deregister the channel from its selector before the socket is given up. Wait for a
            // round trip through the event loop so that this has happened before the caller (or
            // the event loop group shutdown that follows) moves on.
            if (!eventLoop.isShuttingDown() && !eventLoop.submit(() -> { }).awaitUninterruptibly(timeout, TimeUnit.MILLISECONDS)) {
                LOG.warn("Event loop {} did not deregister listener channel {} within {}ms, continuing shutdown", eventLoop, channel, timeout);
            }
        }

        /**
         * Close the connections this listener has accepted and wait for them to be closed, so
         * that no further request can be dispatched on any of them once this method returns.
         * <p>This is the abrupt counterpart of {@link #shutdownGracefully()}: a caller that wants
         * in-flight requests to complete first triggers the graceful shutdown and waits for it
         * before stopping the server, in which case there is nothing left for this method to
         * close.
         */
        void closeConnections() {
            // One deadline for everything below, since it all proceeds concurrently on the loops.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(closeWaitMillis());
            // A connection accepted just before the listener channel was closed may still be queued
            // for registration with its worker event loop. Its initChannel has not run then, so it
            // is not in activeConnections yet, and it would come up after this pass and stay usable
            // when the worker group is shared and therefore not shut down. A round trip through
            // every worker loop runs those queued registrations first.
            EventLoopGroup workers = listenerWorkers;
            if (workers != null) {
                List<Future<?>> roundTrips = new ArrayList<>();
                for (EventExecutor loop : workers) {
                    // the current loop would deadlock, and a loop that is going away has nothing queued for us
                    if (!loop.inEventLoop() && !loop.isShuttingDown()) {
                        roundTrips.add(loop.submit(() -> { }));
                    }
                }
                for (Future<?> roundTrip : roundTrips) {
                    if (!awaitUntil(roundTrip, deadline)) {
                        LOG.warn("Worker event loop did not run queued connection registrations within {}ms, continuing shutdown", closeWaitMillis());
                        break;
                    }
                }
            }
            List<ChannelFuture> closeFutures = new ArrayList<>();
            for (HttpPipelineBuilder.ConnectionPipeline connection : activeConnections) {
                Channel channel = connection.channel;
                ChannelFuture closeFuture = channel.close()
                    .addListener(NettyHttpServer.this::logShutdownErrorIfNecessary);
                // waiting on the event loop of the channel itself would deadlock
                if (!channel.eventLoop().inEventLoop()) {
                    closeFutures.add(closeFuture);
                }
            }
            for (ChannelFuture closeFuture : closeFutures) {
                if (!awaitUntil(closeFuture, deadline)) {
                    LOG.warn("Connection {} did not close within {}ms, continuing shutdown", closeFuture.channel(), closeWaitMillis());
                    break;
                }
            }
        }

        private static boolean awaitUntil(Future<?> future, long deadlineNanos) {
            long remaining = deadlineNanos - System.nanoTime();
            return remaining > 0 && future.awaitUninterruptibly(remaining, TimeUnit.NANOSECONDS);
        }

        /**
         * How long {@link #closeServerChannel()} and {@link #closeConnections()} wait for a close
         * to complete. Stopping the server must never block indefinitely on a channel that does
         * not close, for example because its event loop is busy or blocked; after this long the
         * shutdown continues and the event loop group shutdown that follows closes whatever is
         * left. Uses the acceptor event loop group's shutdown timeout, which is what bounds the
         * rest of the shutdown too.
         */
        private long closeWaitMillis() {
            EventLoopGroupConfiguration parent = serverConfiguration.getParent();
            Duration timeout = parent != null ? parent.getShutdownTimeout() : Duration.ofSeconds(EventLoopGroupConfiguration.DEFAULT_SHUTDOWN_TIMEOUT);
            return Math.max(1, timeout.toMillis());
        }

        synchronized void refresh() {
            if (cleaned) {
                return;
            }
            boolean quic = config.getFamily() == NettyHttpServerConfiguration.NettyListenerConfiguration.Family.QUIC;
            httpPipelineBuilder = createPipelineBuilder(Objects.requireNonNull(listenerCustomizer), quic);
            if (config.isSsl() || quic) {
                contextWrapper.autoLoad(config.getKeyName(), config.getTrustName());
            }
        }

        void setServerChannel(Channel serverChannel) {
            this.serverChannel = serverChannel;
            // the requests read it from their connection's listener: the port alone does not tell
            // the listener (QUIC, UNIX domain sockets, listeners on one port and different addresses)
            serverChannel.attr(NettyHttpRequest.LISTENER_EXPOSES_DEFAULT_ROUTES).set(config.isExposeDefaultRoutes());
            if (randomPortListeners.contains(config)) {
                serverChannel.attr(NettyHttpRequest.LISTENER_RANDOM_PORT).set(config.getPort());
            }
            // present before the listener accepts connections, so that its connections find it and
            // follow the advertisement that is set once all listeners are bound
            serverChannel.attr(ALT_SVC).set(null);
            this.listenerCustomizer = rootCustomizer.specializeForChannel(serverChannel, NettyServerCustomizer.ChannelRole.LISTENER);
            refresh();
        }

        @Override
        protected void initChannel(Channel ch) throws Exception {
            SslContextHolder contextHolder = contextWrapper.takeRetained();
            if (contextHolder == null && config.isSsl()) {
                // never serve plaintext on a TLS listener while its SSL context is pending or failed
                LOG.warn("Closing connection on TLS listener {}: SSL context not available", serverChannel);
                ch.close();
                return;
            }
            HttpPipelineBuilder.ConnectionPipeline cp = Objects.requireNonNull(httpPipelineBuilder).new ConnectionPipeline(ch, contextHolder, config.isProxyProtocol());
            activeConnections.add(cp);
            ch.closeFuture().addListener((ChannelFutureListener) future -> activeConnections.remove(cp));
            cp.initChannel();
        }

        @Override
        public CompletionStage<?> shutdownGracefully() {
            if (!config.isSupportGracefulShutdown()) {
                return CompletableFuture.completedFuture(null);
            }

            Stream<CompletionStage<?>> close;
            if (serverChannel instanceof DatagramChannel) {
                // HTTP/3 still needs the channel to send the goaway
                close = Stream.empty();
            } else {
                close = Stream.of(toCompletionStage(Objects.requireNonNull(serverChannel).close()));
            }
            return GracefulShutdownCapable.allOf(Stream.concat(
                close,
                activeConnections.stream().map(HttpPipelineBuilder.ConnectionPipeline::shutdownGracefully)
            ));
        }

        @Override
        public OptionalLong reportActiveTasks() {
            if (config.isSupportGracefulShutdown()) {
                return GracefulShutdownCapable.combineActiveTasks(activeConnections);
            } else {
                return OptionalLong.empty();
            }
        }
    }

    private class UdpListener extends Listener {
        UdpListener(NettyHttpServerConfiguration.NettyListenerConfiguration config, EventLoopGroup listenerWorkers) {
            super(config, listenerWorkers);
        }

        @Override
        protected void initChannel(Channel ch) throws Exception {
            // udp does not have connection channels
            setServerChannel(ch);
            // each QUIC connection takes the SSL context that is current when it is accepted: a
            // context that loads after the bind, e.g. from an asynchronous certificate provider,
            // and a rotated certificate both apply to new connections
            HttpPipelineBuilder.ConnectionPipeline cp = Objects.requireNonNull(httpPipelineBuilder).new ConnectionPipeline(ch, contextWrapper::takeRetained);
            activeConnections.add(cp);
            ch.closeFuture().addListener((ChannelFutureListener) future -> activeConnections.remove(cp));
            cp.initHttp3Channel();
        }
    }

    private static final class DomainSocketHolder {
        private static SocketAddress makeDomainSocketAddress(String path) {
            try {
                return new DomainSocketAddress(path);
            } catch (NoClassDefFoundError e) {
                throw new UnsupportedOperationException("Netty domain socket support not on classpath", e);
            }
        }
    }

    /**
     * The advertisement of an HTTP/3 listener.
     *
     * @param header The {@code Alt-Svc} header value
     * @param contexts The SSL contexts of the HTTP/3 listener
     */
    private record AltSvcTarget(String header, SslContextAutoLoader contexts) implements Supplier<@Nullable String> {
        @Override
        public @Nullable String get() {
            // advertise HTTP/3 only once it can accept connections
            return contexts.isAvailable() ? header : null;
        }
    }
}
