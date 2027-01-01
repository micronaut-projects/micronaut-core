/*
 * Copyright 2017-2020 original authors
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

import io.micronaut.http.netty.compression.DefaultNettyZlibCodecFactory;
import io.micronaut.http.netty.compression.NettyZlibCodecFactory;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.PropertyResolverDelegate;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.env.PropertySourcePropertyResolver;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.FilterMatcher;
import io.micronaut.http.bind.DefaultRequestBinderRegistry;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.IsolatedHttpClientConfiguration;
import io.micronaut.http.client.internal.ReadOnlyMessageBodyHandlerRegistry;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.LoadBalancer;
import io.micronaut.http.client.LoadBalancerResolver;
import io.micronaut.http.client.ProxyHttpClient;
import io.micronaut.http.client.ProxyHttpClientRegistry;
import io.micronaut.http.client.AsyncProxyHttpClient;
import io.micronaut.http.client.AsyncRawHttpClient;
import io.micronaut.http.client.AsyncStreamingHttpClient;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawHttpClientRegistry;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.http.client.StreamingHttpClient;
import io.micronaut.http.client.StreamingHttpClientRegistry;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.filter.ClientFilterResolutionContext;
import io.micronaut.http.client.limit.PermitHandOff;
import io.micronaut.http.client.netty.ssl.ClientSslBuilder;
import io.micronaut.http.client.netty.ssl.NettyClientSslFactory;
import io.micronaut.http.client.sse.SseClient;
import io.micronaut.http.client.sse.SseClientRegistry;
import io.micronaut.http.codec.MediaTypeCodec;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import io.micronaut.http.filter.HttpClientFilterResolver;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.netty.channel.ChannelPipelineListener;
import io.micronaut.http.netty.channel.DefaultEventLoopGroupConfiguration;
import io.micronaut.http.netty.channel.EventLoopGroupConfiguration;
import io.micronaut.http.netty.channel.EventLoopGroupFactory;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.micronaut.http.netty.channel.NettyChannelType;
import io.micronaut.http.ssl.CertificateProvider;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.inject.InjectionPoint;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.json.JsonFeatures;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.body.CustomizableJsonHandler;
import io.micronaut.json.codec.MapperMediaTypeCodec;
import io.micronaut.runtime.context.scope.refresh.RefreshEvent;
import io.micronaut.runtime.context.scope.refresh.RefreshEventListener;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.websocket.AsyncWebSocketClient;
import io.micronaut.websocket.WebSocketClient;
import io.micronaut.websocket.WebSocketClientRegistry;
import io.micronaut.websocket.context.WebSocketBeanRegistry;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFactory;
import io.netty.channel.EventLoopGroup;
import io.netty.resolver.AddressResolverGroup;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

/**
 * Factory for the default implementation of the {@link HttpClient} interface based on Netty.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
@Factory
@BootstrapContextCompatible
@Internal
public
class DefaultNettyHttpClientRegistry implements AutoCloseable,
        HttpClientRegistry<HttpClient>,
        SseClientRegistry<SseClient>,
        StreamingHttpClientRegistry<StreamingHttpClient>,
        WebSocketClientRegistry<WebSocketClient>,
        ProxyHttpClientRegistry<ProxyHttpClient>,
        RawHttpClientRegistry,
        ChannelPipelineCustomizer,
        NettyClientCustomizer.Registry,
        RefreshEventListener,
        GracefulShutdownCapable {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultNettyHttpClientRegistry.class);
    /**
     * Upper bound for {@link #clientKeyCache}. Method metadata is bounded by the number of
     * declarative client methods and injection points; the cap only guards against a caller that
     * passes a new metadata instance on every call, in which case keys are no longer cached.
     */
    private static final int CLIENT_KEY_CACHE_MAX_SIZE = 2048;
    /**
     * The revision of a cached client key computed from metadata without property placeholders.
     */
    private static final long NO_REVISION = -1;
    private final Map<ClientKey, DefaultHttpClient> unbalancedClients = new ConcurrentHashMap<>(10);
    /**
     * Cache of the client key computed for an annotation metadata instance, keyed by identity. A
     * declarative client passes the same (generated) metadata instance on every call, so this
     * avoids repeating the annotation lookups. A key computed from metadata with property
     * placeholders records the revision of the properties it was computed at, and is computed again
     * once they may have changed. The map is copy-on-write and never mutated once published: reads
     * are lock-free and misses publish a new copy under {@link #clientKeyCacheLock}.
     */
    @SuppressWarnings("java:S3077") // the published map is never modified, volatile only publishes it
    private volatile IdentityHashMap<AnnotationMetadata, CachedClientKey> clientKeyCache = new IdentityHashMap<>();
    /**
     * The properties the placeholders of the client annotations are resolved from, or {@code null}
     * if their changes cannot be known, in which case keys of metadata with placeholders are not cached.
     */
    private final @Nullable PropertySourcePropertyResolver properties;
    private final Object clientKeyCacheLock = new Object();
    /**
     * The running clients created for a {@link LoadBalancer}, e.g. by
     * {@code createBean(HttpClient.class, url)}. The caller owns such a client and is expected to
     * close it, which removes it from this set. The clients still running are refreshed on a
     * {@link RefreshEvent} and closed with this registry.
     */
    private final Set<NettyHttpClient> balancedClients = ConcurrentHashMap.newKeySet();
    private final NettyHttpClient.LifecycleListener balancedClientTracker = new NettyHttpClient.LifecycleListener() {
        @Override
        public void onStart(NettyHttpClient client) {
            balancedClients.add(client);
        }

        @Override
        public void onStop(NettyHttpClient client) {
            balancedClients.remove(client);
        }
    };
    private final LoadBalancerResolver loadBalancerResolver;
    private final ClientSslBuilder nettyClientSslBuilder;
    private final NettyClientSslFactory sslFactory;
    private final BeanProvider<CertificateProvider> certificateProviders;
    private final ThreadFactory threadFactory;
    private final MediaTypeCodecRegistry codecRegistry;
    private final MessageBodyHandlerRegistry handlerRegistry;
    private final BeanContext beanContext;
    private final HttpClientConfiguration defaultHttpClientConfiguration;
    private final EventLoopGroupRegistry eventLoopGroupRegistry;
    private final NettyZlibCodecFactory zlibCodecFactory;
    private final EventLoopGroupFactory eventLoopGroupFactory;
    private final HttpClientFilterResolver<ClientFilterResolutionContext> clientFilterResolver;
    private final @Nullable JsonMapper jsonMapper;
    private final Collection<ChannelPipelineListener> pipelineListeners = new CopyOnWriteArrayList<>();
    private final CompositeNettyClientCustomizer clientCustomizer = new CompositeNettyClientCustomizer();
    @Nullable
    private final ExecutorService blockingExecutor;
    /**
     * The resolver groups of the isolated clients that do not name one, by DNS resolution mode,
     * created on first use and closed with this registry.
     */
    private final Map<HttpClientConfiguration.DnsResolutionMode, OffloadedAddressResolverGroup> isolatedResolverGroups = new ConcurrentHashMap<>(2);
    /**
     * The built-in body handlers and request binders of the isolated clients. They hold no
     * application beans, so the clients share them, and their caches. The handler registry is
     * read-only, so that no client can add a handler the others would use.
     */
    private final Supplier<MessageBodyHandlerRegistry> isolatedHandlerRegistry;
    private final Supplier<RequestBinderRegistry> isolatedBinderRegistry =
        SupplierUtil.memoized(() -> new DefaultRequestBinderRegistry(ConversionService.SHARED));

    /**
     * Default constructor.
     *
     * @param defaultHttpClientConfiguration  The default HTTP client configuration
     * @param httpClientFilterResolver        The HTTP client filter resolver
     * @param loadBalancerResolver            The load balancer resolver
     * @param nettyClientSslBuilder           The client SSL builder
     * @param sslFactory                      The client SSL builder factory
     * @param certificateProviders            Certificate provider bean for named lookup
     * @param threadFactory                   The thread factory
     * @param codecRegistry                   The codec registry
     * @param handlerRegistry                 The handler registry
     * @param eventLoopGroupRegistry          The event loop group registry
     * @param eventLoopGroupFactory           The event loop group factory
     * @param beanContext                     The bean context
     * @param jsonMapper                      JSON Mapper
     * @param blockingExecutor                Optional executor for blocking operations
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public DefaultNettyHttpClientRegistry(
        HttpClientConfiguration defaultHttpClientConfiguration,
        HttpClientFilterResolver<ClientFilterResolutionContext> httpClientFilterResolver,
        LoadBalancerResolver loadBalancerResolver,
        ClientSslBuilder nettyClientSslBuilder,
        NettyClientSslFactory sslFactory,
        BeanProvider<CertificateProvider> certificateProviders,
        ThreadFactory threadFactory,
        MediaTypeCodecRegistry codecRegistry,
        MessageBodyHandlerRegistry handlerRegistry,
        EventLoopGroupRegistry eventLoopGroupRegistry,
        EventLoopGroupFactory eventLoopGroupFactory,
        BeanContext beanContext,
        @Nullable JsonMapper jsonMapper,
        @Nullable @Named(TaskExecutors.BLOCKING) ExecutorService blockingExecutor) {
        this.clientFilterResolver = httpClientFilterResolver;
        this.defaultHttpClientConfiguration = defaultHttpClientConfiguration;
        this.loadBalancerResolver = loadBalancerResolver;
        this.nettyClientSslBuilder = nettyClientSslBuilder;
        this.sslFactory = sslFactory;
        this.certificateProviders = certificateProviders;
        this.threadFactory = threadFactory;
        this.codecRegistry = codecRegistry;
        this.handlerRegistry = handlerRegistry;
        this.beanContext = beanContext;
        this.zlibCodecFactory = beanContext.findBean(NettyZlibCodecFactory.class).orElse(DefaultNettyZlibCodecFactory.INSTANCE);
        this.properties = beanContext instanceof ApplicationContext applicationContext
            && applicationContext.getEnvironment() instanceof PropertyResolverDelegate delegate
            && delegate.delegate() instanceof PropertySourcePropertyResolver resolver ? resolver : null;
        this.eventLoopGroupFactory = eventLoopGroupFactory;
        this.eventLoopGroupRegistry = eventLoopGroupRegistry;
        this.jsonMapper = jsonMapper;
        this.isolatedHandlerRegistry = SupplierUtil.memoized(() -> new ReadOnlyMessageBodyHandlerRegistry(
            NettyHttpClient.createDefaultMessageBodyHandlerRegistry(jsonMapper)));
        this.blockingExecutor = blockingExecutor;
    }

    @Override
    // the codec registry, which an isolated client leaves empty, and the client, which the caller closes
    @SuppressWarnings({"deprecation", "resource"})
    public DefaultHttpClient createIsolatedClient(HttpClientConfiguration configuration) {
        var isolated = new IsolatedHttpClientConfiguration(configuration);
        // Share the transport infrastructure only. The regular builder installs application
        // filters, customizers, certificate providers, body handler and codec beans, and
        // connections retained across restarts.
        DefaultHttpClient client = DefaultHttpClient.builder()
            .configuration(isolated)
            .codecRegistry(MediaTypeCodecRegistry.of())
            .handlerRegistry(isolatedHandlerRegistry.get())
            .requestBinderRegistry(isolatedBinderRegistry.get())
            .eventLoopGroup(resolveEventLoopGroup(isolated, beanContext))
            .socketChannelFactory(resolveSocketChannelFactory(NettyChannelType.CLIENT_SOCKET, isolated, beanContext))
            .resolverGroup(isolatedResolverGroup(isolated))
            .blockingExecutor(blockingExecutor)
            .lifecycleListener(balancedClientTracker)
            .build();
        balancedClients.add(client.getNettyHttpClient());
        return client;
    }

    /**
     * @param configuration The configuration of an isolated client
     * @return The named resolver group bean, else a group that resolves off the event loop, or
     * {@code null} for the NOOP mode, which leaves the resolution to the transport
     */
    @SuppressWarnings("resource") // the registry closes its groups, the application its beans
    private @Nullable AddressResolverGroup<?> isolatedResolverGroup(HttpClientConfiguration configuration) {
        String name = configuration.getAddressResolverGroupName();
        if (name == null) {
            // the default resolvers look up a name on the event loop, which the application's server may share
            HttpClientConfiguration.DnsResolutionMode mode = configuration.getDnsResolutionMode();
            return mode == HttpClientConfiguration.DnsResolutionMode.NOOP ? null : isolatedResolverGroups.computeIfAbsent(mode,
                m -> new OffloadedAddressResolverGroup(m == HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN));
        }
        return beanContext.findBean(AddressResolverGroup.class, Qualifiers.byName(name))
            .orElseThrow(() -> new ConfigurationException("No AddressResolverGroup bean named '" + name
                + "' for the address-resolver-group-name setting of an isolated HTTP client"));
    }

    @Override
    public DefaultHttpClient getClient(HttpVersionSelection httpVersion, String clientId, @Nullable String path) {
        final ClientKey key = new ClientKey(
                httpVersion,
                clientId,
                null,
                path,
                null,
                null
        );
        return getClient(key, beanContext, AnnotationMetadata.EMPTY_METADATA);
    }

    @Override
    public RawHttpClient getRawClient(HttpVersionSelection httpVersion, String clientId, @Nullable String path) {
        return getClient(httpVersion, clientId, path);
    }

    @Override
    public DefaultHttpClient getClient(AnnotationMetadata metadata) {
        final ClientKey key = getClientKey(metadata);
        return getClient(key, beanContext, metadata);
    }

    @Override
    public DefaultHttpClient getSseClient(AnnotationMetadata metadata) {
        return getClient(metadata);
    }

    @Override
    public DefaultHttpClient getStreamingHttpClient(AnnotationMetadata metadata) {
        return getClient(metadata);
    }

    @Override
    public DefaultHttpClient getProxyHttpClient(AnnotationMetadata metadata) {
        return getClient(metadata);
    }

    @Override
    public DefaultHttpClient getWebSocketClient(AnnotationMetadata metadata) {
        return getClient(metadata);
    }

    @Override
    @PreDestroy
    public void close() {
        for (HttpClient httpClient : unbalancedClients.values()) {
            closeClient(httpClient);
        }
        unbalancedClients.clear();
        // load-balanced clients (e.g. created via BeanContext#createBean(HttpClient, url)) also
        // hold resources such as reference-counted SSL contexts, so shut them down as well
        synchronized (balancedClients) {
            for (HttpClient httpClient : balancedClients) {
                closeClient(httpClient);
            }
            balancedClients.clear();
        }
        // after the isolated clients, which use them
        isolatedResolverGroups.values().forEach(OffloadedAddressResolverGroup::close);
        isolatedResolverGroups.clear();
    }

    /**
     * Shut the running clients down gracefully, see {@link ConnectionManager#shutdownGracefully()}.
     * The clients drain together: a client may serve a new request until all of them are idle at
     * once, so none is considered done while another one is still busy.
     *
     * @return A stage that completes once the requests of the clients are done and their
     * connections are closed
     * @since 5.3.0
     */
    @Override
    public CompletionStage<?> shutdownGracefully() {
        CompletableFuture<@Nullable Void> future = new CompletableFuture<>();
        ConnectionManager.drainAll(this::runningClients, future, LOG);
        return future;
    }

    @Override
    public OptionalLong reportActiveTasks() {
        long sum = 0;
        boolean anyPresent = false;
        for (ConnectionManager client : runningClients()) {
            OptionalLong active = client.reportActiveTasks();
            if (active.isPresent()) {
                anyPresent = true;
                sum += active.getAsLong();
            }
        }
        return anyPresent ? OptionalLong.of(sum) : OptionalLong.empty();
    }

    /**
     * Whether this registry still refreshes and closes a client, for tests.
     *
     * @param client A client this registry created
     * @return Whether the registry tracks the client
     */
    boolean tracks(NettyHttpClient client) {
        return balancedClients.contains(client);
    }

    /**
     * @return The connection managers of the clients this registry created and that still run
     */
    private Collection<ConnectionManager> runningClients() {
        // a client may be in both collections
        Set<ConnectionManager> clients = Collections.newSetFromMap(new IdentityHashMap<>());
        for (DefaultHttpClient client : unbalancedClients.values()) {
            clients.add(client.connectionManager());
        }
        synchronized (balancedClients) {
            for (NettyHttpClient client : balancedClients) {
                clients.add(client.connectionManager());
            }
        }
        return clients;
    }

    private static void closeClient(HttpClient httpClient) {
        try {
            httpClient.close();
        } catch (Throwable e) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Error shutting down HTTP client: {}", e.getMessage(), e);
            }
        }
    }

    @Override
    public void disposeClient(AnnotationMetadata annotationMetadata) {
        final ClientKey key = getClientKey(annotationMetadata);
        disposeClient(key);
        // The keys the metadata had before the properties changed name the clients it was given until then
        CachedClientKey cached = clientKeyCache.get(annotationMetadata);
        if (cached != null) {
            for (ClientKey previous : cached.previousKeys()) {
                disposeClient(previous);
            }
        }
    }

    private void disposeClient(ClientKey key) {
        final StreamingHttpClient streamingHttpClient = unbalancedClients.get(key);
        if (streamingHttpClient != null && streamingHttpClient.isRunning()) {
            streamingHttpClient.close();
            unbalancedClients.remove(key);
        }
    }

    /**
     * Creates a new {@link HttpClient} for the given injection point.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The client
     */
    @Bean
    @BootstrapContextCompatible
    @Primary
    protected DefaultHttpClient httpClient(
            @Nullable InjectionPoint<?> injectionPoint,
            @Parameter @Nullable LoadBalancer loadBalancer,
            @Parameter @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    /**
     * Creates an {@link AsyncProxyHttpClient} for the given injection point: the async view of
     * the {@link ProxyHttpClient} the same injection point gets.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The client
     * @since 5.3.0
     */
    @Bean
    @BootstrapContextCompatible
    @Primary
    protected AsyncProxyHttpClient asyncProxyHttpClient(
            @Nullable InjectionPoint<?> injectionPoint,
            @Parameter @Nullable LoadBalancer loadBalancer,
            @Parameter @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext).toAsyncProxy();
    }

    /**
     * Creates a new {@link AsyncRawHttpClient} for the given injection point.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The client
     * @since 5.3.0
     */
    @Bean
    @BootstrapContextCompatible
    @Primary
    protected AsyncRawHttpClient asyncRawHttpClient(
            @Nullable InjectionPoint<?> injectionPoint,
            @Parameter @Nullable LoadBalancer loadBalancer,
            @Parameter @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext).toAsyncRaw();
    }

    /**
     * Creates a new {@link AsyncWebSocketClient} for the given injection point.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The client
     * @since 5.3.0
     */
    @Bean
    @BootstrapContextCompatible
    @Primary
    protected AsyncWebSocketClient asyncWebSocketClient(
            @Nullable InjectionPoint<?> injectionPoint,
            @Parameter @Nullable LoadBalancer loadBalancer,
            @Parameter @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext).toAsyncWebSocket();
    }

    /**
     * Creates a new {@link AsyncStreamingHttpClient} for the given injection point, which is also
     * the {@link io.micronaut.http.client.AsyncHttpClient}.
     *
     * @param injectionPoint The injection point
     * @param loadBalancer   The load balancer to use (Optional)
     * @param configuration  The configuration (Optional)
     * @param beanContext    The bean context to use
     * @return The client
     * @since 5.3.0
     */
    @Bean
    @BootstrapContextCompatible
    @Primary
    protected AsyncStreamingHttpClient asyncHttpClient(
            @Nullable InjectionPoint<?> injectionPoint,
            @Parameter @Nullable LoadBalancer loadBalancer,
            @Parameter @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext).toAsyncStreaming();
    }

    @Override
    public HttpClient resolveClient(@Nullable InjectionPoint<?> injectionPoint,
                                    @Nullable LoadBalancer loadBalancer,
                                    @Nullable HttpClientConfiguration configuration,
                                    BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    @Override
    public ProxyHttpClient resolveProxyHttpClient(@Nullable InjectionPoint<?> injectionPoint,
                                                  @Nullable LoadBalancer loadBalancer,
                                                  @Nullable HttpClientConfiguration configuration,
                                                  BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    @Override
    public SseClient resolveSseClient(@Nullable InjectionPoint<?> injectionPoint,
                                      @Nullable LoadBalancer loadBalancer,
                                      @Nullable HttpClientConfiguration configuration,
                                      BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    @Override
    public StreamingHttpClient resolveStreamingHttpClient(@Nullable InjectionPoint<?> injectionPoint,
                                                          @Nullable LoadBalancer loadBalancer,
                                                          @Nullable HttpClientConfiguration configuration,
                                                          BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    @Override
    public WebSocketClient resolveWebSocketClient(@Nullable InjectionPoint<?> injectionPoint,
                                                  @Nullable LoadBalancer loadBalancer,
                                                  @Nullable HttpClientConfiguration configuration,
                                                  BeanContext beanContext) {
        return resolveDefaultHttpClient(injectionPoint, loadBalancer, configuration, beanContext);
    }

    @Override
    public boolean isClientChannel() {
        return true;
    }

    @Override
    public void doOnConnect(ChannelPipelineListener listener) {
        Objects.requireNonNull(listener, "listener");
        pipelineListeners.add(listener);
    }

    @Override
    public void register(NettyClientCustomizer customizer) {
        Objects.requireNonNull(customizer, "customizer");
        clientCustomizer.add(customizer);
    }

    private DefaultHttpClient getClient(ClientKey key, BeanContext beanContext, AnnotationMetadata annotationMetadata) {
        return unbalancedClients.computeIfAbsent(key, clientKey -> {
            DefaultHttpClient clientBean = null;
            final String clientId = clientKey.clientId;
            final Class<?> configurationClass = clientKey.configurationClass;

            if (clientId != null) {
                clientBean = (DefaultHttpClient) this.beanContext
                        .findBean(HttpClient.class, Qualifiers.byName(clientId)).orElse(null);
            }

            if (configurationClass != null && !HttpClientConfiguration.class.isAssignableFrom(configurationClass)) {
                throw new IllegalStateException("Referenced HTTP client configuration class must be an instance of HttpClientConfiguration for injection point: " + configurationClass);
            }

            final List<String> filterAnnotations = clientKey.filterAnnotations;
            final String path = clientKey.path;
            if (clientBean != null && path == null && configurationClass == null && (filterAnnotations == null || filterAnnotations.isEmpty())) {
                return clientBean;
            }

            LoadBalancer loadBalancer = null;
            final HttpClientConfiguration configuration;
            if (configurationClass != null) {
                configuration = (HttpClientConfiguration) this.beanContext.getBean(configurationClass);
            } else if (clientId != null) {
                // the load balancer converts the id to kebab case too
                configuration = this.beanContext.findBean(HttpClientConfiguration.class, Qualifiers.byName(clientId))
                    .or(() -> this.beanContext.findBean(HttpClientConfiguration.class, Qualifiers.byName(NameUtils.hyphenate(clientId))))
                    .orElse(defaultHttpClientConfiguration);
            } else {
                configuration = defaultHttpClientConfiguration;
            }

            if (clientId != null) {

                loadBalancer = loadBalancerResolver.resolve(clientId)
                        .orElseThrow(() ->
                                new HttpClientException("Invalid service reference [" + clientId + "] specified to @Client"));
            }

            String contextPath = null;
            if (StringUtils.isNotEmpty(path)) {
                contextPath = path;
            } else if (StringUtils.isNotEmpty(clientId) && clientId.startsWith("/")) {
                contextPath = clientId;
            } else {
                if (loadBalancer != null) {
                    contextPath = loadBalancer.getContextPath().orElse(null);
                }
            }


            final DefaultHttpClientBuilder builder = clientBuilder(
                    configuration,
                    clientId,
                    beanContext,
                    annotationMetadata
            )
                .loadBalancer(loadBalancer)
                .explicitHttpVersion(clientKey.httpVersion)
                .contextPath(contextPath);
            final JsonFeatures jsonFeatures = clientKey.jsonFeatures;
            if (jsonFeatures != null) {
                List<MediaTypeCodec> codecs = new ArrayList<>(2);
                MediaTypeCodecRegistry codecRegistry = Objects.requireNonNull(builder.nettyBuilder().codecRegistry);
                for (MediaTypeCodec codec : codecRegistry.getCodecs()) {
                    if (codec instanceof MapperMediaTypeCodec typeCodec) {
                        codecs.add(typeCodec.cloneWithFeatures(jsonFeatures));
                    } else {
                        codecs.add(codec);
                    }
                }
                if (codecRegistry.findCodec(MediaType.APPLICATION_JSON_TYPE).isEmpty()) {
                    codecs.add(createNewJsonCodec(this.beanContext, jsonFeatures));
                }
                builder.codecRegistry(MediaTypeCodecRegistry.of(codecs));
                builder.handlerRegistry(new MessageBodyHandlerRegistry() {
                    final MessageBodyHandlerRegistry delegate = Objects.requireNonNull(builder.nettyBuilder().handlerRegistry);

                    @SuppressWarnings("unchecked")
                    private <T> T customize(T handler) {
                        if (handler instanceof CustomizableJsonHandler cnjh) {
                            return (T) cnjh.customize(jsonFeatures);
                        }
                        return handler;
                    }

                    @Override
                    public <T> Optional<MessageBodyReader<T>> findReader(Argument<T> type, @Nullable List<MediaType> mediaType) {
                        return delegate.findReader(type, mediaType).map(this::customize);
                    }

                    @Override
                    public <T> Optional<MessageBodyWriter<T>> findWriter(Argument<T> type, List<MediaType> mediaType) {
                        return delegate.findWriter(type, mediaType).map(this::customize);
                    }
                });
            }
            DefaultHttpClient client = builder.build();
            if (clientId != null) {
                // the limit of a service applies to all its clients, whatever their configuration:
                // a service that disables it (null) also disables that of an explicit configuration, with a log line
                beanContext.findBean(ServiceHttpClientConfiguration.class, Qualifiers.byName(clientId))
                    .or(() -> beanContext.findBean(ServiceHttpClientConfiguration.class, Qualifiers.byName(NameUtils.hyphenate(clientId))))
                    .ifPresent(service -> client.useConcurrencyLimiter(PermitHandOff.serviceLimiter(service, configuration)));
            }
            return client;
        });
    }

    private DefaultHttpClientBuilder clientBuilder(
            HttpClientConfiguration configuration,
            @Nullable
            String clientId,
            BeanContext beanContext,
            AnnotationMetadata annotationMetadata) {

        String addressResolverGroupName = configuration.getAddressResolverGroupName();
        DefaultHttpClientBuilder builder = DefaultHttpClient.builder();
        beanContext.findBean(RequestBinderRegistry.class).ifPresent(builder::requestBinderRegistry);
        return builder
            .configuration(configuration)
            .filterResolver(clientFilterResolver)
            .clientFilterEntries(clientFilterResolver.resolveFilterEntries(new ClientFilterResolutionContext(
                clientId == null ? null : Collections.singletonList(clientId),
                annotationMetadata
            )))
            .threadFactory(threadFactory)
            .nettyClientSslBuilder(nettyClientSslBuilder)
            .sslFactory(sslFactory, certificateProviders)
            .zlibCodecFactory(zlibCodecFactory)
            .codecRegistry(codecRegistry)
            .handlerRegistry(handlerRegistry)
            .webSocketBeanRegistry(WebSocketBeanRegistry.forClient(beanContext))
            .eventLoopGroup(resolveEventLoopGroup(configuration, beanContext))
            .socketChannelFactory(resolveSocketChannelFactory(NettyChannelType.CLIENT_SOCKET, configuration, beanContext))
            .udpChannelFactory(resolveSocketChannelFactory(NettyChannelType.DATAGRAM_SOCKET, configuration, beanContext))
            .clientCustomizer(clientCustomizer)
            .informationalServiceId(clientId)
            .conversionService(beanContext.getBean(ConversionService.class))
            .resolverGroup(addressResolverGroupName == null ? null : beanContext.getBean(AddressResolverGroup.class, Qualifiers.byName(addressResolverGroupName)))
            .blockingExecutor(blockingExecutor)
            // development mode keeps the idle connections of a client across restarts
            .retainedConnections(this.beanContext.findBean(RetainedClientConnections.class).orElse(null));
    }

    private EventLoopGroup resolveEventLoopGroup(HttpClientConfiguration configuration, BeanContext beanContext) {
        final String eventLoopGroupName = configuration.getEventLoopGroup();
        EventLoopGroup eventLoopGroup;
        if (EventLoopGroupConfiguration.DEFAULT.equals(eventLoopGroupName)) {
            eventLoopGroup = eventLoopGroupRegistry.getDefaultEventLoopGroup();
        } else {
            eventLoopGroup = beanContext.findBean(EventLoopGroup.class, Qualifiers.byName(eventLoopGroupName))
                    .orElseThrow(() -> new HttpClientException("Specified event loop group is not defined: " + eventLoopGroupName));
        }
        return eventLoopGroup;
    }

    private DefaultHttpClient resolveDefaultHttpClient(
            @Nullable InjectionPoint injectionPoint,
            @Nullable LoadBalancer loadBalancer,
            @Nullable HttpClientConfiguration configuration,
            BeanContext beanContext) {
        if (loadBalancer != null) {
            if (configuration == null) {
                configuration = defaultHttpClientConfiguration;
            }
            DefaultHttpClient c = clientBuilder(
                configuration,
                null,
                beanContext,
                AnnotationMetadata.EMPTY_METADATA
            )
                .loadBalancer(loadBalancer)
                .contextPath(loadBalancer.getContextPath().orElse(null))
                .lifecycleListener(balancedClientTracker)
                .build();
            balancedClients.add(c.getNettyHttpClient());
            return c;
        } else {
            return getClient(injectionPoint != null ? injectionPoint.getAnnotationMetadata() : AnnotationMetadata.EMPTY_METADATA);
        }
    }

    private ChannelFactory<? extends Channel> resolveSocketChannelFactory(NettyChannelType type, HttpClientConfiguration configuration, BeanContext beanContext) {
        final String eventLoopGroup = configuration.getEventLoopGroup();

        final EventLoopGroupConfiguration eventLoopGroupConfiguration = beanContext.findBean(EventLoopGroupConfiguration.class, Qualifiers.byName(eventLoopGroup))
                .orElseGet(() -> {
                    if (EventLoopGroupConfiguration.DEFAULT.equals(eventLoopGroup)) {
                        return new DefaultEventLoopGroupConfiguration();
                    } else {
                        throw new HttpClientException("Specified event loop group is not defined: " + eventLoopGroup);
                    }
                });

        return () -> eventLoopGroupFactory.channelInstance(type, eventLoopGroupConfiguration);
    }

    private ClientKey getClientKey(AnnotationMetadata metadata) {
        CachedClientKey cached = clientKeyCache.get(metadata);
        if (cached != null
            && (cached.revision() == NO_REVISION || properties != null && cached.revision() == properties.getRevision())) {
            return cached.key();
        }
        // Metadata with evaluated expressions (EvaluatedAnnotationMetadata) is re-created for every
        // invocation and its values may depend on the call arguments, so its key is never cached.
        if (metadata.hasEvaluatedExpressions()) {
            return computeClientKey(metadata);
        }
        // Read before the key is computed, so that a change made meanwhile leaves another revision
        long revision;
        if (metadata.hasPropertyExpressions()) {
            if (properties == null) {
                return computeClientKey(metadata);
            }
            revision = properties.getRevision();
        } else {
            revision = NO_REVISION;
        }
        ClientKey key = computeClientKey(metadata);
        synchronized (clientKeyCacheLock) {
            IdentityHashMap<AnnotationMetadata, CachedClientKey> current = clientKeyCache;
            if (current.containsKey(metadata) || current.size() < CLIENT_KEY_CACHE_MAX_SIZE) {
                IdentityHashMap<AnnotationMetadata, CachedClientKey> copy = new IdentityHashMap<>(current);
                copy.put(metadata, new CachedClientKey(key, revision, previousKeys(current.get(metadata), key)));
                clientKeyCache = copy;
            }
        }
        return key;
    }

    private ClientKey computeClientKey(AnnotationMetadata metadata) {
        HttpVersionSelection httpVersionSelection = HttpVersionSelection.forClientAnnotation(metadata);
        String clientId = metadata.stringValue(Client.class).orElse(null);
        String path = metadata.stringValue(Client.class, "path").orElse(null);
        List<String> filterAnnotation = metadata
                .getAnnotationNamesByStereotype(FilterMatcher.class);
        final Class<?> configurationClass =
                metadata.classValue(Client.class, "configuration").orElse(null);
        JsonFeatures jsonFeatures = jsonMapper == null ? null : jsonMapper.detectFeatures(metadata).orElse(null);

        return new ClientKey(httpVersionSelection, clientId, filterAnnotation, path, configurationClass, jsonFeatures);
    }

    private static MediaTypeCodec createNewJsonCodec(BeanContext beanContext, JsonFeatures jsonFeatures) {
        return getJsonCodec(beanContext).cloneWithFeatures(jsonFeatures);
    }

    private static MapperMediaTypeCodec getJsonCodec(BeanContext beanContext) {
        return beanContext.getBean(MapperMediaTypeCodec.class, Qualifiers.byName(MapperMediaTypeCodec.REGULAR_JSON_MEDIA_TYPE_CODEC_NAME));
    }

    @Override
    public Set<String> getObservedConfigurationPrefixes() {
        return Set.of(DefaultHttpClientConfiguration.PREFIX, ServiceHttpClientConfiguration.PREFIX, SslConfiguration.PREFIX);
    }

    @Override
    public void onApplicationEvent(RefreshEvent event) {
        for (DefaultHttpClient client : unbalancedClients.values()) {
            client.connectionManager().refresh();
        }
        synchronized (balancedClients) {
            for (NettyHttpClient client : balancedClients) {
                // an isolated client keeps the TLS settings it was created with
                if (!(client.getConfiguration() instanceof IsolatedHttpClientConfiguration)) {
                    client.connectionManager().refresh();
                }
            }
        }
    }

    /**
     * The keys a metadata had before the given one, so that disposing its client also disposes the clients it
     * was given before the properties changed.
     *
     * @param replaced The entry replaced, if any
     * @param key      The new key
     * @return The previous keys
     */
    private static List<ClientKey> previousKeys(@Nullable CachedClientKey replaced, ClientKey key) {
        if (replaced == null) {
            return List.of();
        }
        if (replaced.key().equals(key)) {
            return replaced.previousKeys();
        }
        List<ClientKey> keys = new ArrayList<>(replaced.previousKeys().size() + 1);
        keys.addAll(replaced.previousKeys());
        keys.add(replaced.key());
        return List.copyOf(keys);
    }

    /**
     * Client key.
     */
    @Internal
    private static final class ClientKey {
        @Nullable
        final HttpVersionSelection httpVersion;
        @Nullable
        final String clientId;
        @Nullable
        final List<String> filterAnnotations;
        @Nullable
        final String path;
        @Nullable
        final Class<?> configurationClass;
        @Nullable
        final JsonFeatures jsonFeatures;
        private final int hashCode;

        ClientKey(
                @Nullable
                HttpVersionSelection httpVersion,
                @Nullable
                String clientId,
                @Nullable
                List<String> filterAnnotations,
                @Nullable
                String path,
                @Nullable
                Class<?> configurationClass,
                @Nullable
                JsonFeatures jsonFeatures) {
            this.httpVersion = httpVersion;
            this.clientId = clientId;
            this.filterAnnotations = filterAnnotations;
            this.path = path;
            this.configurationClass = configurationClass;
            this.jsonFeatures = jsonFeatures;
            this.hashCode = Objects.hash(httpVersion, clientId, filterAnnotations, path, configurationClass, jsonFeatures);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            ClientKey clientKey = (ClientKey) o;
            return Objects.equals(httpVersion, clientKey.httpVersion) &&
                    Objects.equals(clientId, clientKey.clientId) &&
                    Objects.equals(filterAnnotations, clientKey.filterAnnotations) &&
                    Objects.equals(path, clientKey.path) &&
                    Objects.equals(configurationClass, clientKey.configurationClass) &&
                    Objects.equals(jsonFeatures, clientKey.jsonFeatures);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    /**
     * A cached client key.
     *
     * @param key      The key
     * @param revision     The revision of the properties it was computed at, or {@link #NO_REVISION}
     * @param previousKeys The keys the metadata had before
     */
    private record CachedClientKey(ClientKey key, long revision, List<ClientKey> previousKeys) {
    }

}
