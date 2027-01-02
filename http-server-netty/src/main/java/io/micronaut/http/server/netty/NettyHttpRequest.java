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
package io.micronaut.http.server.netty;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.convert.value.ConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpAttributes;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpParameters;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.PushCapableHttpRequest;
import io.micronaut.http.RouteMetadataAttributes;
import io.micronaut.http.RouteMetadataHolder;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.body.AsyncRequestBodySource;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.DirectByteBodyAccess;
import io.micronaut.http.body.InternalByteBody;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.http.body.stream.BodyPublishers;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.cookie.ClientCookieEncoder;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.Cookies;
import io.micronaut.http.form.FormCapableHttpRequest;
import io.micronaut.http.multipart.RawFormField;
import io.micronaut.http.netty.NettyHttpHeaders;
import io.micronaut.http.netty.NettyHttpParameters;
import io.micronaut.http.netty.NettyHttpRequestBuilder;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.netty.cookies.NettyCookie;
import io.micronaut.http.netty.cookies.NettyCookies;
import io.micronaut.http.netty.stream.DefaultStreamedHttpRequest;
import io.micronaut.http.netty.stream.DelegateStreamedHttpRequest;
import io.micronaut.http.netty.stream.StreamedHttpRequest;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.multipart.FormFactory;
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration;
import io.micronaut.http.server.netty.handler.ProxyProtocolHandler;
import io.micronaut.http.server.util.HttpClientAddressResolver;
import io.micronaut.http.server.netty.handler.Http2ServerHandler;
import io.micronaut.http.server.netty.multipart.FormDemuxer;
import io.micronaut.http.uri.UriBuilder;
import io.micronaut.web.router.RouteAttributes;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.ServerChannel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.contrib.multipart.DecoderQuirk;
import io.netty.contrib.multipart.PostBodyDecoder;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.EmptyHttpHeaders;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.DefaultHttp2PushPromiseFrame;
import io.netty.handler.codec.http2.Http2ConnectionHandler;
import io.netty.handler.codec.http2.Http2FrameCodec;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.Http2StreamChannel;
import io.netty.handler.codec.http2.Http2StreamChannelBootstrap;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.AttributeKey;
import io.netty.util.ReferenceCounted;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import org.jspecify.annotations.NonNull;
import io.micronaut.http.server.ResponseFailureRecorder;
import io.micronaut.http.server.netty.handler.OutboundAccess;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLSession;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Delegates to the Netty {@link io.netty.handler.codec.http.HttpRequest} instance.
 *
 * @param <T> The type
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public final class NettyHttpRequest<T> extends AbstractNettyHttpRequest<T> implements HttpRequest<T>, PushCapableHttpRequest<T>, io.micronaut.http.FullHttpRequest<T>, ServerHttpRequest<T>, FormCapableHttpRequest<T>, RouteMetadataHolder, AsyncRequestBodySource, ResponseFailureRecorder {
    /**
     * Whether a listener exposes the default routes, set on the channel of the listener.
     */
    static final AttributeKey<Boolean> LISTENER_EXPOSES_DEFAULT_ROUTES = AttributeKey.valueOf("micronaut.listener.exposes-default-routes");
    /**
     * The random port ({@code -1} or {@code 0}) of the routes a listener was opened for, set on the
     * channel of such a listener only.
     */
    static final AttributeKey<Integer> LISTENER_RANDOM_PORT = AttributeKey.valueOf("micronaut.listener.random-port");
    private static final Logger LOG = LoggerFactory.getLogger(NettyHttpRequest.class);

    /**
     * Headers to exclude from the push promise sent to the client. We use
     * {@link io.netty.handler.codec.http.HttpHeaders} to store this set, so that the semantics (e.g. case
     * insensitivity) are the same as for the actual header storage, so that we don't accidentally copy headers we're
     * not supposed to.
     */
    private static final io.netty.handler.codec.http.HttpHeaders SERVER_PUSH_EXCLUDE_HEADERS;

    static {
        SERVER_PUSH_EXCLUDE_HEADERS = new DefaultHttpHeaders();
        // from JavaEE PushBuilder javadoc: "The existing request headers of the current HttpServletRequest are added to the builder, except for: "
        // "Conditional headers (defined in RFC 7232)"
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.ETAG, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.IF_MATCH, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.IF_MODIFIED_SINCE, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.IF_NONE_MATCH, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.IF_UNMODIFIED_SINCE, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.LAST_MODIFIED, "");
        // "Range headers" (RFC 7233)
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.ACCEPT_RANGES, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.CONTENT_RANGE, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.IF_RANGE, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.RANGE, "");
        // "Expect headers"
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.EXPECT, "");
        // "Referrer headers"
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.REFERER, "");
        // "Authorization headers"
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.PROXY_AUTHENTICATE, "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpHeaderNames.PROXY_AUTHORIZATION, "");
        // we do copy other authorization headers and cookies. This is a potential security risk, e.g. if there's an
        // intermediate HTTP proxy that adds auth headers that the client isn't supposed to see – the client will
        // receive a copy of those headers in the PUSH_PROMISE. However, I'm not sure if the client will utilize the
        // pushed response properly if we don't send the authorization headers. It might also depend on the Vary
        // header. This behavior is documented in PushCapableHttpRequest.

        // some netty headers we won't copy
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpConversionUtil.ExtensionHeaderNames.PATH.text(), "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpConversionUtil.ExtensionHeaderNames.SCHEME.text(), "");
        SERVER_PUSH_EXCLUDE_HEADERS.add(HttpConversionUtil.ExtensionHeaderNames.STREAM_PROMISE_ID.text(), "");
        // we do copy the weight and dependency id
    }

    /**
     * ONLY for NettyBodyAnnotationBinder use.
     */
    @Internal
    @SuppressWarnings("VisibilityModifier")
    public ArgumentBinder. @Nullable BindingResult<ConvertibleValues<?>> convertibleBody;

    /**
     * The propagated context of this request once its filters ran, which the request terminated
     * event is published in.
     */
    @Nullable
    PropagatedContext responseContext;

    private final NettyHttpHeaders headers;
    private final ChannelHandlerContext channelHandlerContext;
    private final HttpServerConfiguration serverConfiguration;
    /**
     * The attribute map. It is created lazily, by {@link #getAttributes()} only, so that a plain
     * request never allocates it. It does not store the route metadata: the fields below are the
     * only store for it, read and written by the typed accessors and, through
     * {@link RouteMetadataAttributes}, by the attribute map and the attribute accessors. So a
     * reader on another thread sees a metadata write as soon as the setter has returned, whether
     * or not the map exists, and neither the setters nor the readers take a lock.
     * <p>
     * The fields are volatile only to publish the references safely, including the double-checked
     * creation of the map, they do not make the referenced objects thread-safe. The route info and
     * the URI template are immutable. The route match and the attribute map are mutable and, as
     * before, rely on the request pipeline to hand the message over between threads.
     */
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile MutableConvertibleValues<Object> attributes;
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile Object routeMatch;
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile Object routeInfo;
    @Nullable
    private volatile String uriTemplate;
    @Nullable
    @SuppressWarnings("java:S3077") // volatile only publishes the double-checked creation
    private volatile NettyCookies nettyCookies;
    /**
     * Whether the request arrived through a server listener. The listener attributes
     * ({@link io.micronaut.web.router.RouteAttributes#getListenerPort},
     * {@link io.micronaut.web.router.RouteAttributes#getListenerRandomPort} and
     * {@link io.micronaut.web.router.RouteAttributes#getListenerExposesDefaultRoutes}) are
     * answered from this field and the three below while the attribute map does not exist, and are
     * copied into the map when it is created, which is then their only store. So a request that
     * sets no other attribute does not allocate the map for them.
     */
    private final boolean hasListener;
    private final boolean listenerExposesDefaultRoutes;
    private final int listenerPort;
    private final @Nullable Integer listenerRandomPort;
    private final CloseableByteBody body;
    @Nullable
    private Object legacyBody;
    @Nullable
    private NettyByteBodyFactory byteBodyFactory;
    private final RequestResourceScope disposalResources = new RequestResourceScope();
    /**
     * The connection of this request, for the callbacks of
     * {@link #whenResponseCompleted} and {@link #whenAbandoned}. Both referents are thread-safe
     * themselves: volatile only publishes the reference.
     */
    @SuppressWarnings("java:S3077")
    private volatile @Nullable OutboundAccess outboundAccess;
    @SuppressWarnings("java:S3077")
    private volatile @Nullable ResponseCallbacks responseCallbacks;
    private volatile boolean responseCleanedUp;
    private volatile boolean responseUpgraded;
    /**
     * The {@code Upgrade} values the client sent, or an empty list if it did not ask for an upgrade.
     */
    private final List<String> offeredUpgrades;
    /**
     * The first failure of the response, guarded by this request.
     */
    private @Nullable Throwable responseFailure;
    @Nullable
    private ParsedFormType parsedFormType;

    @Nullable
    @SuppressWarnings("java:S3077") // volatile only publishes the double-checked creation, the convertor synchronizes itself
    private volatile BodyConvertor<?> bodyConvertor;
    /**
     * The request that the request filters passed downstream, when they replaced this one. It is
     * set before the response is produced, and read when the response is written, after the
     * response has been handed to the event loop.
     */
    @Nullable
    private HttpRequest<?> filteredRequest;
    private @Nullable AsyncRequestBodySource asyncBodies;

    /**
     * @param nettyRequest        The {@link io.netty.handler.codec.http.HttpRequest}
     * @param body                The request body
     * @param ctx                 The {@link ChannelHandlerContext}
     * @param environment         The Environment
     * @param serverConfiguration The {@link HttpServerConfiguration}
     * @throws IllegalArgumentException When the request URI is invalid
     */
    @SuppressWarnings("MagicNumber")
    public NettyHttpRequest(io.netty.handler.codec.http.HttpRequest nettyRequest,
                            CloseableByteBody body,
                            ChannelHandlerContext ctx,
                            ConversionService environment,
                            HttpServerConfiguration serverConfiguration) throws IllegalArgumentException {
        super(nettyRequest, environment, serverConfiguration.isEscapeHtmlUrl());
        Objects.requireNonNull(nettyRequest, "Netty request cannot be null");
        Objects.requireNonNull(ctx, "ChannelHandlerContext cannot be null");
        Objects.requireNonNull(environment, "Environment cannot be null");
        this.serverConfiguration = serverConfiguration;
        this.channelHandlerContext = ctx;
        this.headers = new NettyHttpHeaders(nettyRequest.headers(), conversionService);
        this.offeredUpgrades = !io.netty.handler.codec.http.HttpVersion.HTTP_1_0.equals(nettyRequest.protocolVersion())
            && nettyRequest.headers().containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.UPGRADE, true)
            ? nettyRequest.headers().getAll(HttpHeaderNames.UPGRADE) : List.of();
        this.body = body;
        ProxyProtocolHandler.ProxiedAddresses proxied = ProxyProtocolHandler.find(ctx.channel());
        if (proxied != null) {
            setAttribute(HttpClientAddressResolver.PROXY_PROTOCOL_CLIENT_ADDRESS, proxied.source());
        }
        Channel listener = listenerChannel(ctx.channel());
        if (listener != null) {
            this.hasListener = true;
            this.listenerExposesDefaultRoutes = Boolean.TRUE.equals(listener.attr(LISTENER_EXPOSES_DEFAULT_ROUTES).get());
            // the routes with an explicit port match it. A UNIX domain socket has none, and the
            // local address of a QUIC stream is not the address of its listener
            this.listenerPort = listener.localAddress() instanceof InetSocketAddress address ? address.getPort() : -1;
            this.listenerRandomPort = listener.attr(LISTENER_RANDOM_PORT).get();
        } else {
            this.hasListener = false;
            this.listenerExposesDefaultRoutes = false;
            this.listenerPort = -1;
            this.listenerRandomPort = null;
        }
    }

    /**
     * The channel of the listener of a channel.
     *
     * @param channel The connection or a stream of it, {@code null} for a detached context
     * @return The channel of the listener, or {@code null} if the channel is not of a listener
     */
    private static @Nullable Channel listenerChannel(@Nullable Channel channel) {
        // a stream's parent is its connection (HTTP/2, the QUIC connection of an HTTP/3 stream),
        // whose parent is the channel of the listener
        for (Channel c = channel; c != null; c = c.parent()) {
            if (c.hasAttr(LISTENER_EXPOSES_DEFAULT_ROUTES)) {
                return c;
            }
        }
        return null;
    }

    /**
     * Whether the client offered to switch to the given protocols (RFC 9110, section 7.8). HTTP/1.0
     * has no upgrades. This looks at the headers as they arrived: a filter may change them, e.g. to
     * proxy the request.
     *
     * @param selected The {@code Upgrade} values of the {@code 101} response
     * @return Whether a protocol is selected, and the client offered every selected one
     */
    boolean isUpgradeOffered(List<String> selected) {
        if (offeredUpgrades.isEmpty()) {
            return false;
        }
        Set<String> protocols = upgradeProtocols(selected);
        return !protocols.isEmpty() && upgradeProtocols(offeredUpgrades).containsAll(protocols);
    }

    private static Set<String> upgradeProtocols(List<String> values) {
        Set<String> protocols = new HashSet<>();
        for (String value : values) {
            for (String token : value.split(",")) {
                String protocol = token.trim();
                if (!protocol.isEmpty()) {
                    // only the name ignores the case, not the version
                    int slash = protocol.indexOf('/');
                    int nameEnd = slash < 0 ? protocol.length() : slash;
                    protocols.add(protocol.substring(0, nameEnd).toLowerCase(Locale.ROOT) + protocol.substring(nameEnd));
                }
            }
        }
        return protocols;
    }

    @Override
    public ByteBody byteBody() {
        return body;
    }

    @Override
    public ByteBodyFactory byteBodyFactory() {
        // one for the request, not one for each read of its body: a benign race at worst creates two
        NettyByteBodyFactory factory = this.byteBodyFactory;
        if (factory == null) {
            factory = new NettyByteBodyFactory(channelHandlerContext.channel());
            this.byteBodyFactory = factory;
        }
        return factory;
    }

    /**
     * Set what gives the {@link AsyncRequestBody} of this request, see
     * {@link AsyncRequestBody#of(HttpRequest)}.
     *
     * @param asyncBodies The source of the bodies
     * @since 5.3.0
     */
    @Internal
    public void setAsyncRequestBodySource(@Nullable AsyncRequestBodySource asyncBodies) {
        this.asyncBodies = asyncBodies;
    }

    @Override
    public @Nullable AsyncRequestBody asyncRequestBody(HttpRequest<?> request) {
        AsyncRequestBodySource source = asyncBodies;
        return source == null ? null : source.asyncRequestBody(request);
    }

    public void setLegacyBody(@Nullable Object legacyBody) {
        this.legacyBody = legacyBody;
    }

    /**
     * Record the request that the request filters passed downstream.
     *
     * @param filteredRequest The request after the request filters
     * @since 5.3.0
     */
    @Internal
    public void setFilteredRequest(HttpRequest<?> filteredRequest) {
        this.filteredRequest = filteredRequest == this ? null : filteredRequest;
    }

    /**
     * The request that the route and the response were produced with: the request that the
     * request filters passed downstream when they replaced this one, otherwise this request.
     * The access log reads request attributes from it.
     *
     * @return The effective request
     * @since 5.3.0
     */
    @Internal
    public HttpRequest<?> getEffectiveRequest() {
        HttpRequest<?> filtered = filteredRequest;
        return filtered == null ? this : filtered;
    }

    @Override
    public MutableHttpRequest<T> mutate() {
        return new NettyMutableHttpRequest();
    }

    /**
     * The Netty request whose body is the body of the given request, e.g. of the request a filter
     * continued with after it changed the URI in place: the given request itself, the Netty request
     * a {@link HttpRequestWrapper} wraps, or the Netty request of a {@link #mutate() mutable view}
     * whose body the filter did not set, not even to {@code null}. A request whose bytes are not
     * those of the Netty request, e.g. a server request with another body, has none.
     *
     * @param request The request
     * @return The Netty request, or {@code null} if the body of the request is not the body of one
     * @since 5.2.4
     */
    @Internal
    @SuppressWarnings("ReferenceEquality") // the same bytes
    public static @Nullable NettyHttpRequest<?> findBodyRequest(HttpRequest<?> request) {
        // the first server request: its bytes are the body of the request
        ServerHttpRequest<?> server = null;
        for (HttpRequest<?> current : HttpRequestWrapper.unwrap(request)) {
            if (current instanceof NettyHttpRequest<?> nettyRequest) {
                return server == null || server.byteBody() == nettyRequest.byteBody() ? nettyRequest : null;
            }
            if (current instanceof DirectByteBodyAccess access && access.byteBodyDirect() == null) {
                // the body is the object a filter set, even none
                return null;
            }
            if (current instanceof NettyHttpRequest<?>.NettyMutableHttpRequest view) {
                NettyHttpRequest<?> nettyRequest = view.request();
                return server == null || server.byteBody() == nettyRequest.byteBody() ? nettyRequest : null;
            }
            if (server == null && current instanceof ServerHttpRequest<?> serverRequest) {
                server = serverRequest;
            }
            if (HttpRequestWrapper.replacesBody(current)) {
                // e.g. a wrapper a filter continued with that returns a sanitized body
                return null;
            }
        }
        return null;
    }

    @Override
    public Optional<Object> getAttribute(CharSequence name) {
        String key = Objects.requireNonNull(name, "Name cannot be null").toString();
        MutableConvertibleValues<Object> current = attributes;
        if (current == null) {
            Object listenerValue = listenerAttribute(key);
            if (listenerValue != null) {
                return Optional.of(listenerValue);
            }
        }
        return RouteMetadataAttributes.getAttribute(this, current, key);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Optional<T> getAttribute(@Nullable CharSequence name, Class<T> type) {
        // a null or empty name finds nothing, as RouteMetadataAttributes.getAttribute answers
        MutableConvertibleValues<Object> current = attributes;
        if (current == null && name != null) {
            Object listenerValue = listenerAttribute(name.toString());
            if (listenerValue != null) {
                if ((type.isPrimitive() ? ReflectionUtils.getWrapperType(type) : type).isInstance(listenerValue)) {
                    return Optional.of((T) listenerValue);
                }
                // a conversion: the map holds the listener attributes once created
                return getAttributes().get(name, type);
            }
        }
        return RouteMetadataAttributes.getAttribute(this, current, name, type);
    }

    /**
     * A listener attribute held in the fields, for use while the attribute map does not exist.
     *
     * @param key The attribute name
     * @return The value, or {@code null} if the key is not a listener attribute or the request
     * did not arrive through a listener
     */
    private @Nullable Object listenerAttribute(String key) {
        if (!hasListener) {
            return null;
        }
        if (key.equals(RouteAttributes.LISTENER_PORT)) {
            return listenerPort;
        }
        if (key.equals(RouteAttributes.LISTENER_RANDOM_PORT)) {
            return listenerRandomPort;
        }
        if (key.equals(RouteAttributes.LISTENER_EXPOSES_DEFAULT_ROUTES)) {
            return listenerExposesDefaultRoutes;
        }
        return null;
    }

    @Override
    public @Nullable Object getRouteMatchMetadata() {
        return routeMatch;
    }

    @Override
    public @Nullable Object getRouteInfoMetadata() {
        return routeInfo;
    }

    @Override
    public @Nullable String getUriTemplateMetadata() {
        return uriTemplate;
    }

    @Override
    public void setRouteMatchMetadata(@Nullable Object routeMatch) {
        this.routeMatch = routeMatch;
    }

    @Override
    public void setRouteInfoMetadata(@Nullable Object routeInfo) {
        this.routeInfo = routeInfo;
    }

    @Override
    public void setUriTemplateMetadata(@Nullable String uriTemplate) {
        this.uriTemplate = uriTemplate;
    }

    @Override
    public HttpVersion getHttpVersion() {
        HttpPipelineBuilder.StreamPipeline pipeline = channelHandlerContext.channel().attr(HttpPipelineBuilder.STREAM_PIPELINE_ATTRIBUTE.get()).get();
        if (pipeline != null) {
            if (pipeline.httpVersion == HttpVersion.HTTP_1_1 && nettyRequest.protocolVersion().majorVersion() == 1 && nettyRequest.protocolVersion().minorVersion() == 0) {
                return HttpVersion.HTTP_1_0;
            }
            return pipeline.httpVersion;
        }
        // Http2ServerHandler case
        return findConnectionHandler() == null ? HttpVersion.HTTP_1_1 : HttpVersion.HTTP_2_0;
    }

    @Override
    public String toString() {
        return getMethodName() + " " + getUri();
    }

    /**
     * @return Obtain a reference to the native Netty HTTP request
     */
    public io.netty.handler.codec.http.HttpRequest getNativeRequest() {
        return nettyRequest;
    }

    /**
     * @return The {@link ChannelHandlerContext}
     */
    public ChannelHandlerContext getChannelHandlerContext() {
        return channelHandlerContext;
    }

    @Override
    public Cookies getCookies() {
        NettyCookies cookies = this.nettyCookies;
        if (cookies == null) {
            synchronized (this) { // double check
                cookies = this.nettyCookies;
                if (cookies == null) {
                    cookies = new NettyCookies(getPath(), headers.getNettyHeaders(), conversionService);
                    this.nettyCookies = cookies;
                }
            }
        }
        return cookies;
    }

    /**
     * The address of the peer of the connection: on a listener with the PROXY protocol enabled,
     * the load balancer. The client it reports is the
     * {@link io.micronaut.http.server.util.HttpClientAddressResolver#PROXY_PROTOCOL_CLIENT_ADDRESS}
     * attribute. Over HTTP/3, the address the client opened the connection from, also after the
     * client migrates to another one. {@code null} if the peer has no IP address, e.g. on a UNIX
     * domain socket listener.
     *
     * @return The remote address
     */
    @Override
    public @Nullable InetSocketAddress getRemoteAddress() {
        Channel channel = getChannelHandlerContext().channel();
        if (channel.remoteAddress() instanceof InetSocketAddress address) {
            return address;
        }
        // the address of a QUIC stream is a stream id
        QuicConnectionAddresses quic = QuicConnectionAddresses.find(channel);
        return quic == null ? null : quic.remote();
    }

    @Override
    public InetSocketAddress getServerAddress() {
        return (InetSocketAddress) getChannelHandlerContext()
            .channel()
            .localAddress();
    }

    /**
     * The local address of the channel the connection was accepted on: the server channel of a
     * TCP listener, or the UDP channel of an HTTP/3 listener, which the connection and stream
     * channels descend from. A connection without such a channel, e.g. one accepted by another
     * process and handed over as a file descriptor, has no listener address.
     *
     * @return The address the listener is bound to, or {@code null}
     */
    @Override
    public @Nullable SocketAddress getListenerAddress() {
        Channel channel = getChannelHandlerContext().channel();
        while (channel.parent() != null) {
            channel = channel.parent();
        }
        // the local address of any other channel is the address the connection arrived at
        return channel instanceof ServerChannel || channel instanceof DatagramChannel ? channel.localAddress() : null;
    }

    @Override
    public String getServerName() {
        // getHostString does not trigger a reverse DNS lookup on the event loop like getHostName would
        return getServerAddress().getHostString();
    }

    @Override
    public boolean isSecure() {
        ChannelHandlerContext channelHandlerContext = getChannelHandlerContext();
        // QUIC, the transport of HTTP/3, always encrypts, with no SslHandler in the pipeline of a stream
        // pipeline().get returns null when the handler is absent
        //noinspection ConstantValue
        return channelHandlerContext.pipeline().get(SslHandler.class) != null
            || QuicConnectionAddresses.find(channelHandlerContext.channel()) != null;
    }

    @Override
    public Optional<String> getOrigin() {
        return headers.getOrigin();
    }

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        MutableConvertibleValues<Object> attributes = this.attributes;
        if (attributes == null) {
            synchronized (this) { // double check
                attributes = this.attributes;
                if (attributes == null) {
                    attributes = new RouteMetadataAttributes(this, 8);
                    if (hasListener) {
                        attributes.put(RouteAttributes.LISTENER_EXPOSES_DEFAULT_ROUTES, listenerExposesDefaultRoutes);
                        attributes.put(RouteAttributes.LISTENER_PORT, listenerPort);
                        if (listenerRandomPort != null) {
                            attributes.put(RouteAttributes.LISTENER_RANDOM_PORT, listenerRandomPort);
                        }
                    }
                    this.attributes = attributes;
                }
            }
        }
        return attributes;
    }

    @Override
    public HttpRequest<T> setAttribute(CharSequence name, @Nullable Object value) {
        // This is the copy from the super method to avoid the type pollution
        if (StringUtils.isNotEmpty(name)) {
            String key = name.toString();
            if (!RouteMetadataAttributes.setMetadata(this, key, value)) {
                getAttributes().put(key, value);
            }
        }
        return this;
    }

    @Override
    public Optional<SSLSession> getSslSession() {
        Supplier<SSLSession> sup = channelHandlerContext.channel().attr(HttpPipelineBuilder.SSL_SESSION_ATTRIBUTE.get()).get();
        return sup == null ? Optional.empty() : Optional.ofNullable(sup.get());
    }

    @SuppressWarnings("unchecked")
    @Override
    public Optional<T> getBody() {
        io.micronaut.http.server.multipart.FormRouteCompleter frc = FormFactory.getCompleterOrNull(this);
        if (frc != null) {
            return Optional.ofNullable((T) frc.mapForGetBody(serverConfiguration.getDefaultCharset()));
        } else {
            return Optional.ofNullable((T) legacyBody);
        }
    }

    @Override
    public <T1> Optional<T1> getBody(Class<T1> type) {
        return getBody(Argument.of(type));
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T1> Optional<T1> getBody(ArgumentConversionContext<T1> conversionContext) {
        return getBody().flatMap(t -> bodyConvertor().convert(conversionContext, t));
    }

    private BodyConvertor bodyConvertor() {
        BodyConvertor bodyConvertor = this.bodyConvertor;
        if (bodyConvertor == null) {
            synchronized (this) { // double check
                bodyConvertor = this.bodyConvertor;
                if (bodyConvertor == null) {
                    bodyConvertor = newBodyConvertor();
                    this.bodyConvertor = bodyConvertor;
                }
            }
        }
        return bodyConvertor;
    }

    /**
     * Set the connection of this request, which serves the callbacks of
     * {@link #whenResponseCompleted} and {@link #whenAbandoned}.
     *
     * @param outboundAccess The connection
     */
    @Internal
    public void outboundAccess(OutboundAccess outboundAccess) {
        this.outboundAccess = outboundAccess;
    }

    @Override
    public boolean whenResponseCompleted(Consumer<@Nullable Throwable> callback) {
        Objects.requireNonNull(callback, "callback");
        ResponseCallbacks callbacks = responseCallbacks();
        return callbacks != null && callbacks.whenCompleted(callback);
    }

    @Override
    public @Nullable Runnable whenAbandoned(Runnable callback) {
        Objects.requireNonNull(callback, "callback");
        ResponseCallbacks callbacks = responseCallbacks();
        return callbacks == null ? null : callbacks.whenAbandoned(callback);
    }

    /**
     * @return The callbacks, created on first use, or {@code null} if this request has no
     * connection or its response is already done
     */
    private @Nullable ResponseCallbacks responseCallbacks() {
        ResponseCallbacks callbacks = responseCallbacks;
        if (callbacks != null) {
            return callbacks;
        }
        OutboundAccess access = outboundAccess;
        if (access == null) {
            return null;
        }
        synchronized (this) {
            callbacks = responseCallbacks;
            if (callbacks == null) {
                if (responseCleanedUp) {
                    return null;
                }
                callbacks = new ResponseCallbacks(access, responseFailure);
                responseCallbacks = callbacks;
            }
        }
        if (responseUpgraded) {
            callbacks.upgraded();
        }
        // the response may have been cleaned up in the meantime, see responseCleanedUp
        if (responseCleanedUp) {
            callbacks.cleanedUp();
        }
        return callbacks;
    }

    /**
     * Remember why the response to this request failed, for the callbacks of
     * {@link #whenResponseCompleted}. The first failure wins.
     *
     * @param cause The failure
     */
    @Override
    public void responseFailed(Throwable cause) {
        // the transfer to the callbacks happens under the lock, so that they keep the same first failure
        synchronized (this) {
            if (responseFailure == null) {
                responseFailure = cause;
                ResponseCallbacks callbacks = responseCallbacks;
                if (callbacks != null) {
                    callbacks.fail(cause);
                }
            }
        }
    }

    /**
     * The response switched the protocol of the connection, e.g. a WebSocket handshake: the
     * connection closing later ends the new protocol, it does not abandon this request.
     */
    @Internal
    public void responseUpgraded() {
        responseUpgraded = true;
        ResponseCallbacks callbacks = responseCallbacks;
        if (callbacks != null) {
            callbacks.upgraded();
        }
    }

    /**
     * The request is cleaned up after its response: settle the callbacks of
     * {@link #whenResponseCompleted} once the final write of the response completes.
     */
    void responseCleanedUp() {
        // a volatile write before the read, so that a concurrent first registration sees one or the other
        responseCleanedUp = true;
        ResponseCallbacks callbacks = responseCallbacks;
        if (callbacks != null) {
            callbacks.cleanedUp();
        }
    }

    /**
     * Release and cleanup resources.
     */
    @Internal
    public void release() {
        Throwable failure = null;
        try {
            body.close();
        } catch (Throwable t) {
            failure = t;
        }
        try {
            // the response has been written, a streaming body argument the route never subscribed to
            // would otherwise stay buffered and stall the connection
            BasicHttpAttributes.discardUnsubscribedBodies(this);
        } catch (Throwable t) {
            failure = RequestResourceScope.addFailure(failure, t);
        }
        if (attributes != null) {
            try {
                attributes.forEach(NettyHttpRequest::cleanup);
            } catch (Throwable t) {
                failure = RequestResourceScope.addFailure(failure, t);
            }
        }
        // releases every disposal resource once, then rethrows the first failure
        disposalResources.release(failure);
    }

    private static void cleanup(String k, Object v) {
        //noinspection StringEquality
        if (k == HttpAttributes.ROUTE_MATCH.toString()) {
            // perf: avoid an instanceof in releaseIfNecessary
            return;
        }
        //noinspection StringEquality
        if (k == HttpAttributes.ROUTE_INFO.toString() || v instanceof String) {
            // perf: avoid an instanceof in releaseIfNecessary
            return;
        }
        releaseIfNecessary(v);
    }

    private static void releaseIfNecessary(Object value) {
        if (value instanceof ReferenceCounted referenceCounted) {
            int i = referenceCounted.refCnt();
            if (i != 0) {
                referenceCounted.release();
            }
        }
    }

    @Nullable
    private ChannelHandlerContext findConnectionHandler() {
        ChannelHandlerContext current = channelHandlerContext.pipeline().context(Http2ConnectionHandler.class);
        if (current != null) {
            return current;
        }
        Channel parentChannel = channelHandlerContext.channel().parent();
        if (parentChannel != null) {
            return parentChannel.pipeline().context(Http2FrameCodec.class);
        }
        return null;
    }

    @Override
    public boolean isServerPushSupported() {
        ChannelHandlerContext http2ConnectionHandlerContext = findConnectionHandler();
        return http2ConnectionHandlerContext != null &&
            ((Http2ConnectionHandler) http2ConnectionHandlerContext.handler()).connection().remote().allowPushTo();
    }

    @Override
    public PushCapableHttpRequest<T> serverPush(HttpRequest<?> request) {
        ChannelHandlerContext connectionHandlerContext = findConnectionHandler();
        if (connectionHandlerContext != null) {
            Http2ConnectionHandler connectionHandler = (Http2ConnectionHandler) connectionHandlerContext.handler();

            if (!connectionHandler.connection().remote().allowPushTo()) {
                throw new UnsupportedOperationException("Server push not supported by this client: Client is HTTP2 but does not report support for this feature");
            }

            URI configuredUri = request.getUri();
            String scheme = configuredUri.getScheme();
            if (scheme == null) {
                scheme = connectionHandlerContext.channel().pipeline().get(SslHandler.class) == null ? SCHEME_HTTP : SCHEME_HTTPS;
            }
            String authority = configuredUri.getAuthority();
            if (authority == null) {
                // this is potentially user-controlled.
                authority = this.getHeaders().get("Host");
            }
            String path = configuredUri.getPath();
            if (path == null || !path.startsWith("/")) {
                throw new IllegalArgumentException("Request must have an absolute path");
            }
            String query = configuredUri.getQuery();

            URI pathUri;
            try {
                pathUri = new URI(null, null, path, query, null);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Illegal URI", e);
            }

            // request used to trigger our handlers
            io.netty.handler.codec.http.HttpRequest inboundRequestNoBody = NettyHttpRequestBuilder.asBuilder(request).toHttpRequestWithoutBody();
            FullHttpRequest inboundRequest = new DefaultFullHttpRequest(
                inboundRequestNoBody.protocolVersion(),
                inboundRequestNoBody.method(),
                inboundRequestNoBody.uri(),
                Unpooled.EMPTY_BUFFER,
                inboundRequestNoBody.headers(),
                EmptyHttpHeaders.INSTANCE
            );

            // copy headers from our request
            for (Iterator<Map.Entry<CharSequence, CharSequence>> itr = headers.getNettyHeaders().iteratorCharSequence(); itr.hasNext(); ) {
                Map.Entry<CharSequence, CharSequence> entry = itr.next();
                if (!inboundRequest.headers().contains(entry.getKey()) && !SERVER_PUSH_EXCLUDE_HEADERS.contains(entry.getKey())) {
                    inboundRequest.headers().add(entry.getKey(), entry.getValue());
                }
            }
            if (!inboundRequest.headers().contains(HttpHeaderNames.REFERER)) {
                inboundRequest.headers().add(HttpHeaderNames.REFERER, getUri().toString());
            }

            // request used to compute the headers for the PUSH_PROMISE frame
            Http2Headers outboundHeaders = new DefaultHttp2Headers(true, inboundRequest.headers().size() + 4);
            outboundHeaders.method(inboundRequest.method().asciiName());
            outboundHeaders.scheme(scheme);
            outboundHeaders.path(pathUri.toString());
            if (authority != null) {
                if (authority.isEmpty()) {
                    outboundHeaders.authority("");
                } else {
                    int start = authority.indexOf('@') + 1;
                    if (start == authority.length()) {
                        throw new IllegalArgumentException("authority: " + authority);
                    }
                    outboundHeaders.authority(authority.subSequence(start, authority.length()));
                }
            }
            HttpConversionUtil.toHttp2Headers(inboundRequest.headers(), outboundHeaders);

            if (channelHandlerContext.channel() instanceof Http2StreamChannel streamChannel) {
                int ourStream = streamChannel.stream().id();
                HttpPipelineBuilder.StreamPipeline originalStreamPipeline = channelHandlerContext.channel().attr(HttpPipelineBuilder.STREAM_PIPELINE_ATTRIBUTE.get()).get();

                new Http2StreamChannelBootstrap(channelHandlerContext.channel().parent())
                    .handler(new ChannelInitializer<Http2StreamChannel>() {
                        @Override
                        protected void initChannel(Http2StreamChannel ch) throws Exception {
                            int newStream = ch.stream().id();

                            channelHandlerContext.write(new DefaultHttp2PushPromiseFrame(outboundHeaders)
                                .stream(((Http2StreamChannel) channelHandlerContext.channel()).stream())
                                .pushStream(ch.stream()));

                            originalStreamPipeline.initializeChildPipelineForPushPromise(ch);

                            inboundRequest.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), newStream);
                            inboundRequest.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_PROMISE_ID.text(), ourStream);

                            // delay until our handling is complete
                            connectionHandlerContext.executor().execute(() -> {
                                try {
                                    ch.pipeline().context(ChannelPipelineCustomizer.HANDLER_HTTP_DECODER).fireChannelRead(inboundRequest);
                                } catch (Exception e) {
                                    LOG.warn("Failed to complete push promise", e);
                                }
                            });
                        }
                    })
                    .open()
                    .addListener((GenericFutureListener<Future<Http2StreamChannel>>) future -> {
                        try {
                            future.sync();
                        } catch (Exception e) {
                            if (e instanceof InterruptedException) {
                                Thread.currentThread().interrupt();
                            }
                            LOG.warn("Failed to complete push promise", e);
                        }
                    });
            } else {
                int ourStreamId = headers.getNettyHeaders().getInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text());
                if (channelHandlerContext.executor().inEventLoop()) {
                    serverPush0(connectionHandler, ourStreamId, inboundRequest, connectionHandlerContext, outboundHeaders);
                } else {
                    channelHandlerContext.executor().execute(() -> serverPush0(connectionHandler, ourStreamId, inboundRequest, connectionHandlerContext, outboundHeaders));
                }
            }
            return this;
        } else {
            throw new UnsupportedOperationException("Server push not supported by this client: Not a HTTP2 client");
        }
    }

    private static void serverPush0(Http2ConnectionHandler connectionHandler, int ourStreamId, FullHttpRequest inboundRequest, ChannelHandlerContext connectionHandlerContext, Http2Headers outboundHeaders) {
        try {
            Http2Stream ourStream = connectionHandler.connection().stream(ourStreamId);
            if (ourStream == null) {
                // this is a bit ugly. Ideally serverPush would return a Publisher that completes when the promise is sent
                throw new IllegalStateException("Push promise origin stream is already gone. " +
                    "This can happen if serverPush() is called outside the event loop, and the primary response is sent before the push promise. " +
                    "Please either call serverPush() on the event loop, or delay the primary response.");
            }
            int newStreamId = connectionHandler.connection().local().incrementAndGetNextStreamId();

            inboundRequest.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), newStreamId);
            inboundRequest.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_PROMISE_ID.text(), ourStreamId);

            connectionHandler.encoder().writePushPromise(connectionHandlerContext, ourStreamId, newStreamId, outboundHeaders, 0, connectionHandlerContext.newPromise())
                .addListener((ChannelFutureListener) future -> {
                    if (future.isSuccess()) {
                        try {
                            ((Http2ServerHandler.ConnectionHandler) connectionHandler).handleFakeRequest(connectionHandler.connection().stream(newStreamId), inboundRequest);
                        } catch (Exception e) {
                            LOG.warn("Failed to send push promise", e);
                        }
                    } else {
                        LOG.warn("Failed to send push promise", future.cause());
                    }
                });
        } catch (Exception e) {
            LOG.warn("Failed to send push promise", e);
        }
    }

    @Override
    protected Charset initCharset(@Nullable Charset characterEncoding) {
        return characterEncoding == null ? serverConfiguration.getDefaultCharset() : characterEncoding;
    }

    @Override
    protected int getMaxParams() {
        return serverConfiguration.getMaxParams();
    }

    @Override
    protected boolean isSemicolonIsNormalChar() {
        return serverConfiguration.isSemicolonIsNormalChar();
    }

    @Override
    @Deprecated
    public io.netty.handler.codec.http.HttpRequest toHttpRequest() {
        return toHttpRequestWithoutBody();
    }

    @Override
    public Optional<io.netty.handler.codec.http.HttpRequest> toHttpRequestDirect() {
        return Optional.of(new DelegateStreamedHttpRequest(nettyRequest, BodyPublishers.map(NettyByteBodyFactory.toByteBufs(byteBody()), DefaultHttpContent::new)));
    }

    @Override
    public ByteBody byteBodyDirect() {
        return byteBody();
    }

    @Override
    public io.netty.handler.codec.http.HttpRequest toHttpRequestWithoutBody() {
        if (nettyRequest instanceof FullHttpRequest) {
            // do not include body, the body is owned by us
            DefaultHttpRequest copy = new DefaultHttpRequest(
                nettyRequest.protocolVersion(),
                nettyRequest.method(),
                nettyRequest.uri(),
                nettyRequest.headers()
            );
            copy.setDecoderResult(nettyRequest.decoderResult());
            return copy;
        }
        return nettyRequest;
    }

    @Override
    public Optional<MediaType> getContentType() {
        return headers.contentType();
    }

    private BodyConvertor newBodyConvertor() {
        return new BodyConvertor() {

            @Override
            public Optional convert(ArgumentConversionContext conversionContext, Object value) {
                if (value == null) {
                    return Optional.empty();
                }
                if (Argument.OBJECT_ARGUMENT.equalsType(conversionContext.getArgument())) {
                    return Optional.of(value);
                }
                return convertFromNext(conversionService, conversionContext, value);
            }

        };
    }

    @Override
    public long getContentLength() {
        return headers.contentLength().orElse(-1);
    }

    @Override
    public boolean isFull() {
        return byteBody() instanceof AvailableByteArrayBody;
    }

    @Override
    @Nullable
    public ByteBuffer<?> contents() {
        if (byteBody() instanceof AvailableByteArrayBody immediate) {
            return toByteBuffer(immediate);
        }
        return null;
    }

    @Override
    public ExecutionFlow<ByteBuffer<?>> bufferContents() {
        return InternalByteBody.bufferFlow(byteBody()).map(c -> toByteBuffer((AvailableByteArrayBody) c));
    }

    private static ByteBuffer<?> toByteBuffer(AvailableByteArrayBody immediateByteBody) {
        // use delegate because we don't want to implement ReferenceCounted
        return immediateByteBody.peek().toByteBuffer();
    }

    @Override
    public @NonNull Publisher<RawFormField> getRawFormFields() throws IllegalStateException {
        return getRawFormFields(byteBody());
    }

    @Override
    public @NonNull Publisher<RawFormField> getRawFormFields(ByteBody byteBody) {
        return formFields(byteBody, true);
    }

    @Override
    public @NonNull Publisher<RawFormField> getEncodedFormFields(ByteBody byteBody) {
        return formFields(byteBody, false);
    }

    private Publisher<RawFormField> formFields(ByteBody byteBody, boolean decodeContent) {
        NettyHttpServerConfiguration nhsc = (NettyHttpServerConfiguration) serverConfiguration;
        long undecodedLimit = Math.min(nhsc.getFieldMaxBufferedBytes(), nhsc.getFormMaxBufferedBytes());
        Charset charset = getCharacterEncoding();
        PostBodyDecoder.Builder builder = PostBodyDecoder.builder()
            .charset(charset)
            .maxFields(nhsc.getFormMaxFields())
            .enableQuirks(nhsc.getEffectiveFormDecoderQuirks().toArray(new DecoderQuirk[0]))
            .undecodedLimit(undecodedLimit > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) undecodedLimit);

        FormType formType = parseFormType();
        PostBodyDecoder decoder = switch (formType) {
            case null ->
                throw new IllegalStateException("Not a form Content-Type. Please check hasFormBody() before calling this method.");
            case NettyHttpRequest.FormTypeMultipart formTypeMultipart ->
                builder.forMultipartBoundary(formTypeMultipart.boundary());
            case NettyHttpRequest.FormTypeUrlEncoded ignored -> builder.forUrlEncodedData();
        };

        return new FormDemuxer(
            decoder,
            formType instanceof NettyHttpRequest.FormTypeMultipart multipart ? multipart.boundary() : null,
            charset,
            channelHandlerContext.channel(),
            new BodySizeLimits(nhsc.getFieldMaxBytes(), nhsc.getFieldMaxBufferedBytes()),
            new BodySizeLimits(nhsc.getFormMaxBytes(), nhsc.getFormMaxBufferedBytes()),
            byteBody,
            content(decodeContent, nhsc.getEffectiveFormDecoderQuirks())
        ).fields();
    }

    @Override
    public boolean hasFormBody() {
        return parseFormType() != null;
    }

    /**
     * @param decode Whether the content is decoded
     * @param quirks The quirks of the decoder
     * @return How the form reads the content of its fields: undecoded content is only validated
     * when the decoder refuses malformed percent escapes, which it checks when it decodes
     */
    private static FormDemuxer.Content content(boolean decode, Set<DecoderQuirk> quirks) {
        if (decode) {
            return FormDemuxer.Content.DECODED;
        }
        return quirks.contains(DecoderQuirk.REFUSE_NON_HEX_PERCENT_DECODE) || quirks.contains(DecoderQuirk.REFUSE_SHORT_PERCENT_DECODE)
            ? FormDemuxer.Content.UNDECODED_VALIDATED
            : FormDemuxer.Content.UNDECODED;
    }

    /**
     * Parse the form type of this request from its {@code Content-Type}. The result is cached
     * for the {@link MediaType} instance the header currently resolves to: every binder for a
     * form argument asks for it, and so does {@link #getRawFormFields()}. The headers cache the
     * parsed content type and drop it when they are modified, so a changed header produces a
     * new instance and a fresh parse.
     *
     * @return The form type, or {@code null} if this is not a form request
     */
    @Nullable
    private FormType parseFormType() {
        MediaType ct = getContentType().orElse(null);
        if (ct == null) {
            return null;
        }
        ParsedFormType cached = parsedFormType;
        if (cached == null || cached.contentType != ct) {
            cached = new ParsedFormType(ct, parseFormType(ct));
            parsedFormType = cached;
        }
        return cached.formType;
    }

    @Nullable
    private static FormType parseFormType(MediaType ct) {
        if (ct.matches(MediaType.APPLICATION_FORM_URLENCODED_TYPE)) {
            return FormTypeUrlEncoded.INSTANCE;
        } else if (ct.matches(MediaType.MULTIPART_FORM_DATA_TYPE)) {
            Optional<String> boundary = ct.getParameters().get("boundary");
            return boundary.map(b -> {
                // remove quotes
                if (b.length() >= 2 && b.charAt(0) == '"' && b.charAt(b.length() - 1) == '"') {
                    b = b.substring(1, b.length() - 1);
                }
                return new FormTypeMultipart(b);
            }).orElse(null);
        } else {
            return null;
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>A resource added after this request was {@link #release() released} is released
     * immediately, on the calling thread.</p>
     */
    @Override
    public void addDisposalResource(Runnable dispose) {
        disposalResources.add(dispose);
    }

    private sealed interface FormType {
    }

    private static final class FormTypeUrlEncoded implements FormType {
        static final FormTypeUrlEncoded INSTANCE = new FormTypeUrlEncoded();
    }

    private record FormTypeMultipart(String boundary) implements FormType {
    }

    /**
     * The form type parsed from a particular content type instance.
     *
     * @param contentType The content type the form type was parsed from
     * @param formType    The parsed form type, or {@code null} if it is not a form content type
     */
    private record ParsedFormType(MediaType contentType, @Nullable FormType formType) {
    }

    /**
     * Mutable version of the request.
     */
    private final class NettyMutableHttpRequest implements MutableHttpRequest<T>, NettyHttpRequestBuilder, RouteMetadataHolder, ServerHttpRequest<T>, FormCapableHttpRequest<T>, AsyncRequestBodySource, ResponseFailureRecorder {

        @Nullable
        private URI uri;
        @Nullable
        @SuppressWarnings("java:S3077") // volatile only publishes the double-checked creation
        private volatile MutableHttpParameters httpParameters;
        @Nullable
        private Object body;
        /**
         * Whether the body was set, even to {@code null}: then the body is that object, and not
         * the bytes of the request.
         */
        private boolean bodySet;

        NettyMutableHttpRequest() {
        }

        /**
         * A view of a view, which keeps what the view changed.
         *
         * @param view The view
         */
        NettyMutableHttpRequest(NettyMutableHttpRequest view) {
            this.uri = view.uri;
            this.body = view.body;
            this.bodySet = view.bodySet;
        }

        /**
         * The request this is the mutable view of.
         *
         * @return The request
         */
        NettyHttpRequest<T> request() {
            return NettyHttpRequest.this;
        }

        /**
         * The form of the request, unless the body was set: then the body is that object.
         *
         * @return Whether the request has a form body
         */
        @Override
        public boolean hasFormBody() {
            return !bodySet && NettyHttpRequest.this.hasFormBody();
        }

        @Override
        public Publisher<RawFormField> getRawFormFields() {
            if (bodySet) {
                throw new IllegalStateException("The body of the request was set: it has no form fields to read");
            }
            return NettyHttpRequest.this.getRawFormFields();
        }

        @Override
        public Publisher<RawFormField> getRawFormFields(ByteBody byteBody) {
            if (bodySet) {
                throw new IllegalStateException("The body of the request was set: it has no form fields to read");
            }
            return NettyHttpRequest.this.getRawFormFields(byteBody);
        }

        @Override
        public Publisher<RawFormField> getEncodedFormFields(ByteBody byteBody) {
            if (bodySet) {
                throw new IllegalStateException("The body of the request was set: it has no form fields to read");
            }
            return NettyHttpRequest.this.getEncodedFormFields(byteBody);
        }

        @Override
        public void addDisposalResource(Runnable dispose) {
            NettyHttpRequest.this.addDisposalResource(dispose);
        }

        @Override
        public void setConversionService(ConversionService conversionService) {
            if (httpParameters != null) {
                httpParameters.setConversionService(conversionService);
            }
        }

        @Override
        public MutableHttpRequest<T> cookie(Cookie cookie) {
            if (cookie instanceof NettyCookie nettyCookie) {
                // the shared encoder rejects a ';' that would add another cookie pair
                String value = ClientCookieEncoder.INSTANCE.encode(nettyCookie);
                headers.add(HttpHeaderNames.COOKIE, value);
            }
            return this;
        }

        @Override
        public MutableHttpRequest<T> uri(Consumer<UriBuilder> consumer) {
            Objects.requireNonNull(consumer, "URI builder cannot be null");
            URI current = getUri();
            if (current.getRawQuery() == null) {
                return MutableHttpRequest.super.uri(consumer);
            }
            // Apply the limit of getParameters(). Decode as UTF-8, whatever the charset of the
            // request is, because UriBuilder encodes as UTF-8.
            var decoder = new QueryStringDecoder(current, StandardCharsets.UTF_8, getMaxParams(), isSemicolonIsNormalChar());
            String withQuery = current.toString();
            String fragment = current.getRawFragment();
            String withoutQuery = withQuery.substring(0, withQuery.indexOf('?'));
            UriBuilder builder = UriBuilder.of(URI.create(fragment == null ? withoutQuery : withoutQuery + '#' + fragment));
            decoder.parameters().forEach((name, values) -> builder.queryParam(name, values.toArray()));
            consumer.accept(builder);
            return uri(builder.build());
        }

        @Override
        public MutableHttpRequest<T> uri(URI uri) {
            this.uri = uri;
            if (uri.getQuery() != null) {
                // have to re-initialize parameters
                this.httpParameters = null;
            }
            return this;
        }

        @Override
        public <T1> MutableHttpRequest<T1> body(@Nullable T1 body) {
            this.body = body;
            this.bodySet = true;
            return (MutableHttpRequest<T1>) this;
        }

        @Override
        public ByteBody byteBody() {
            // the bytes of the request, which the route reads unless the body was set
            return NettyHttpRequest.this.byteBody();
        }

        @Override
        public @Nullable AsyncRequestBody asyncRequestBody(HttpRequest<?> request) {
            return NettyHttpRequest.this.asyncRequestBody(request);
        }

        @Override
        public ByteBodyFactory byteBodyFactory() {
            return NettyHttpRequest.this.byteBodyFactory();
        }

        @Override
        public boolean whenResponseCompleted(Consumer<@Nullable Throwable> callback) {
            return NettyHttpRequest.this.whenResponseCompleted(callback);
        }

        @Override
        public @Nullable Runnable whenAbandoned(Runnable callback) {
            return NettyHttpRequest.this.whenAbandoned(callback);
        }

        @Override
        public void responseFailed(Throwable cause) {
            NettyHttpRequest.this.responseFailed(cause);
        }

        @Override
        public MutableHttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public MutableConvertibleValues<Object> getAttributes() {
            return NettyHttpRequest.this.getAttributes();
        }

        @Override
        public Optional<Object> getAttribute(CharSequence name) {
            return NettyHttpRequest.this.getAttribute(name);
        }

        @Override
        public MutableHttpRequest<T> setAttribute(CharSequence name, @Nullable Object value) {
            NettyHttpRequest.this.setAttribute(name, value);
            return this;
        }

        @Override
        public @Nullable Object getRouteMatchMetadata() {
            return NettyHttpRequest.this.getRouteMatchMetadata();
        }

        @Override
        public void setRouteMatchMetadata(@Nullable Object routeMatch) {
            NettyHttpRequest.this.setRouteMatchMetadata(routeMatch);
        }

        @Override
        public @Nullable Object getRouteInfoMetadata() {
            return NettyHttpRequest.this.getRouteInfoMetadata();
        }

        @Override
        public void setRouteInfoMetadata(@Nullable Object routeInfo) {
            NettyHttpRequest.this.setRouteInfoMetadata(routeInfo);
        }

        @Override
        public @Nullable String getUriTemplateMetadata() {
            return NettyHttpRequest.this.getUriTemplateMetadata();
        }

        @Override
        public void setUriTemplateMetadata(@Nullable String uriTemplate) {
            NettyHttpRequest.this.setUriTemplateMetadata(uriTemplate);
        }

        @Override
        public Optional<T> getBody() {
            if (bodySet) {
                // the body the filter set, none if it cleared it
                return Optional.ofNullable((T) body);
            }
            return NettyHttpRequest.this.getBody();
        }

        @Override
        public Cookies getCookies() {
            return NettyHttpRequest.this.getCookies();
        }

        @Override
        public MutableHttpParameters getParameters() {
            MutableHttpParameters httpParameters = this.httpParameters;
            if (httpParameters == null) {
                synchronized (this) { // double check
                    httpParameters = this.httpParameters;
                    if (httpParameters == null) {
                        QueryStringDecoder queryStringDecoder = createDecoder(getUri());
                        httpParameters = new NettyHttpParameters(queryStringDecoder.parameters(), conversionService, null);
                        this.httpParameters = httpParameters;
                    }
                }
            }
            return httpParameters;
        }

        @Override
        public HttpMethod getMethod() {
            return NettyHttpRequest.this.getMethod();
        }

        @Override
        public String getMethodName() {
            return NettyHttpRequest.this.getMethodName();
        }

        // the connection is the connection of the request, whatever the URI of the view

        @Override
        public HttpVersion getHttpVersion() {
            return NettyHttpRequest.this.getHttpVersion();
        }

        @Override
        public @Nullable InetSocketAddress getRemoteAddress() {
            return NettyHttpRequest.this.getRemoteAddress();
        }

        @Override
        public InetSocketAddress getServerAddress() {
            return NettyHttpRequest.this.getServerAddress();
        }

        @Override
        public @Nullable SocketAddress getListenerAddress() {
            return NettyHttpRequest.this.getListenerAddress();
        }

        @Override
        public String getServerName() {
            return NettyHttpRequest.this.getServerName();
        }

        @Override
        public boolean isSecure() {
            return NettyHttpRequest.this.isSecure();
        }

        @Override
        public Optional<SSLSession> getSslSession() {
            return NettyHttpRequest.this.getSslSession();
        }

        @Override
        public Optional<Certificate> getCertificate() {
            return NettyHttpRequest.this.getCertificate();
        }

        @Override
        public URI getUri() {
            if (uri != null) {
                return uri;
            }
            return NettyHttpRequest.this.getUri();
        }

        @Override
        @Deprecated
        public FullHttpRequest toFullHttpRequest() {
            io.netty.handler.codec.http.HttpRequest nr = NettyHttpRequest.this.nettyRequest;
            if (nr instanceof FullHttpRequest) {
                return (FullHttpRequest) NettyHttpRequest.this.nettyRequest;
            } else {
                return new DefaultFullHttpRequest(
                    nr.protocolVersion(),
                    nr.method(),
                    nr.uri(),
                    Unpooled.EMPTY_BUFFER,
                    nr.headers(),
                    EmptyHttpHeaders.INSTANCE
                );
            }
        }

        @Override
        @Deprecated
        public StreamedHttpRequest toStreamHttpRequest() {
            if (isStream()) {
                return (StreamedHttpRequest) NettyHttpRequest.this.nettyRequest;
            } else {
                FullHttpRequest fullHttpRequest = toFullHttpRequest();
                DefaultStreamedHttpRequest request = new DefaultStreamedHttpRequest(
                    fullHttpRequest.protocolVersion(),
                    fullHttpRequest.method(),
                    fullHttpRequest.uri(),
                    true,
                    Publishers.just(new DefaultLastHttpContent(fullHttpRequest.content()))
                );
                request.headers().setAll(fullHttpRequest.headers());
                return request;
            }
        }

        @Override
        @Deprecated
        public io.netty.handler.codec.http. HttpRequest toHttpRequest() {
            if (isStream()) {
                return toStreamHttpRequest();
            }
            return toFullHttpRequest();
        }

        @Override
        @Deprecated
        public boolean isStream() {
            return NettyHttpRequest.this.nettyRequest instanceof StreamedHttpRequest;
        }

        @Override
        public MutableHttpRequest<T> mutate() {
            return new NettyMutableHttpRequest(this);
        }

        @Override
        public io.netty.handler.codec.http.HttpRequest toHttpRequestWithoutBody() {
            return NettyHttpRequest.this.toHttpRequestWithoutBody();
        }

        @Override
        public Optional<io.netty.handler.codec.http.HttpRequest> toHttpRequestDirect() {
            return bodySet ? Optional.empty() : NettyHttpRequest.this.toHttpRequestDirect();
        }

        @Override
        @Nullable
        public ByteBody byteBodyDirect() {
            // if the body has been changed we can't return the byteBody directly
            return bodySet ? null : NettyHttpRequest.this.byteBodyDirect();
        }
    }

    private abstract static class BodyConvertor<T> {

        @Nullable
        private BodyConvertor<T> nextConvertor;

        public abstract Optional<T> convert(ArgumentConversionContext<T> conversionContext, T value);

        protected synchronized Optional<T> convertFromNext(ConversionService conversionService, ArgumentConversionContext<T> conversionContext, T value) {
            if (nextConvertor == null) {
                Optional<T> conversion = conversionService.convert(value, conversionContext);
                nextConvertor = new BodyConvertor<>() {

                    @Override
                    public Optional<T> convert(ArgumentConversionContext<T> currentConversionContext, T value) {
                        if (currentConversionContext == conversionContext) {
                            return conversion;
                        }
                        if (currentConversionContext.getArgument().equalsType(conversionContext.getArgument())) {
                            conversionContext.getLastError().ifPresent(error -> {
                                error.getOriginalValue().ifPresentOrElse(
                                    originalValue -> currentConversionContext.reject(originalValue, error.getCause()),
                                    () -> currentConversionContext.reject(error.getCause())
                                );
                            });
                            return conversion;
                        }
                        return convertFromNext(conversionService, currentConversionContext, value);
                    }

                };
                return conversion;
            }
            return nextConvertor.convert(conversionContext, value);
        }

    }

}
