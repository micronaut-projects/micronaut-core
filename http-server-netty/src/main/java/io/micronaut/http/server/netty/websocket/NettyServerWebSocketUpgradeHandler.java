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
package io.micronaut.http.server.netty.websocket;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.exceptions.response.ErrorContext;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.context.ServerHttpRequestContext;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.netty.NettyHttpHeaders;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.netty.websocket.WebSocketSessionRepository;
import io.micronaut.http.server.RequestLifecycle;
import io.micronaut.http.server.RouteExecutor;
import io.micronaut.http.server.netty.NettyEmbeddedServices;
import io.micronaut.http.server.netty.NettyHttpRequest;
import io.micronaut.http.server.netty.NettyLoopbackHostCheck;
import io.micronaut.http.server.netty.RoutingInBoundHandler;
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration;
import io.micronaut.http.server.netty.handler.OutboundAccess;
import io.micronaut.http.server.netty.handler.RequestHandler;
import io.micronaut.http.server.netty.handler.accesslog.HttpAccessLogHandler;
import io.micronaut.web.router.DefaultRouter;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.RouteRejections;
import io.micronaut.web.router.RouteMatch;
import io.micronaut.web.router.Router;
import io.micronaut.web.router.UriRouteMatch;
import io.micronaut.web.router.websocket.WebSocketRouteEndpoint;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.annotation.ServerWebSocket;
import io.micronaut.websocket.context.WebSocketBean;
import io.micronaut.websocket.context.WebSocketBeanRegistry;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakeException;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import io.netty.handler.codec.http.websocketx.WebSocketVersion;
import io.netty.handler.codec.http.websocketx.extensions.WebSocketServerExtensionHandler;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.AsciiString;
import io.netty.util.Attribute;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Handles WebSocket upgrade requests.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
public final class NettyServerWebSocketUpgradeHandler implements RequestHandler {

    public static final String ID = ChannelPipelineCustomizer.HANDLER_WEBSOCKET_UPGRADE;
    public static final String SCHEME_WEBSOCKET = "ws://";
    public static final String SCHEME_SECURE_WEBSOCKET = "wss://";

    public static final String COMPRESSION_HANDLER = "WebSocketServerCompressionHandler";

    private static final Logger LOG = LoggerFactory.getLogger(NettyServerWebSocketUpgradeHandler.class);
    private static final AsciiString WEB_SOCKET_HEADER_VALUE = AsciiString.cached("websocket");

    private final Router router;
    private final WebSocketBeanRegistry webSocketBeanRegistry;
    private final WebSocketSessionRepository webSocketSessionRepository;
    private final RouteExecutor routeExecutor;
    private final NettyEmbeddedServices nettyEmbeddedServices;
    private final ConversionService conversionService;
    private final NettyHttpServerConfiguration serverConfiguration;
    @Nullable
    private WebSocketServerHandshaker handshaker;
    private boolean cancelUpgrade = false;

    @Nullable
    private RoutingInBoundHandler next;

    /**
     * Default constructor.
     *
     * @param embeddedServices The embedded server services
     * @param webSocketSessionRepository The websocket session repository
     * @param conversionService The conversion service
     * @param serverConfiguration The server configuration
     */
    public NettyServerWebSocketUpgradeHandler(NettyEmbeddedServices embeddedServices,
                                              WebSocketSessionRepository webSocketSessionRepository,
                                              ConversionService conversionService,
                                              NettyHttpServerConfiguration serverConfiguration) {
        this(embeddedServices, webSocketSessionRepository, WebSocketBeanRegistry.forServer(embeddedServices.getApplicationContext()), conversionService, serverConfiguration);
    }

    /**
     * Constructor that shares a {@link WebSocketBeanRegistry} between handlers. A handler is
     * created for every connection, so the registry (and its bean cache) should be created once
     * per server.
     *
     * @param embeddedServices The embedded server services
     * @param webSocketSessionRepository The websocket session repository
     * @param webSocketBeanRegistry The server websocket bean registry
     * @param conversionService The conversion service
     * @param serverConfiguration The server configuration
     * @since 5.3.0
     */
    public NettyServerWebSocketUpgradeHandler(NettyEmbeddedServices embeddedServices,
                                              WebSocketSessionRepository webSocketSessionRepository,
                                              WebSocketBeanRegistry webSocketBeanRegistry,
                                              ConversionService conversionService,
                                              NettyHttpServerConfiguration serverConfiguration) {
        this.router = embeddedServices.getRouter();
        this.webSocketBeanRegistry = webSocketBeanRegistry;
        this.webSocketSessionRepository = webSocketSessionRepository;
        this.routeExecutor = embeddedServices.getRouteExecutor();
        this.nettyEmbeddedServices = embeddedServices;
        this.conversionService = conversionService;
        this.serverConfiguration = serverConfiguration;
    }

    static boolean isWebSocketUpgrade(io.netty.handler.codec.http. HttpRequest request) {
        HttpHeaders headers = request.headers();
        if (headers.containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.UPGRADE, true)) {
            return headers.containsValue(HttpHeaderNames.UPGRADE, WEB_SOCKET_HEADER_VALUE, true);
        }
        return false;
    }

    @Override
    public void accept(ChannelHandlerContext ctx, io.netty.handler.codec.http.HttpRequest request, CloseableByteBody body, OutboundAccess outboundAccess) {
        // a request whose head failed to decode is answered like any other request: 400 and close
        if (isWebSocketUpgrade(request) && !request.decoderResult().isFailure()) {
            if (NettyLoopbackHostCheck.refuse(ctx, request, body, outboundAccess, serverConfiguration)) {
                return;
            }
            final NettyHttpRequest<?> msg;
            try {
                msg = new NettyHttpRequest<>(request, body, ctx, conversionService, serverConfiguration);
                // the hooks of ServerHttpRequest need the connection, also while the filters run
                msg.outboundAccess(outboundAccess);
            } catch (IllegalArgumentException e) {
                body.close();

                NettyHttpRequest<Object> errorRequest = new NettyHttpRequest<>(
                    new DefaultHttpRequest(request.protocolVersion(), request.method(), "/"),
                    NettyByteBodyFactory.empty(),
                    ctx,
                    conversionService,
                    serverConfiguration
                );
                outboundAccess.attachment(errorRequest);
                errorRequest.outboundAccess(outboundAccess);
                outboundAccess.closeAfterWrite();

                PropagatedContext.getOrEmpty().plus(new ServerHttpRequestContext(errorRequest)).propagate(() -> {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    MutableHttpResponse<?> response = routeExecutor.getErrorResponseProcessor().processResponse(
                        ErrorContext.builder(errorRequest)
                            .cause(cause)
                            .errorMessage("Malformed URI")
                            .build(),
                        io.micronaut.http.HttpResponse.badRequest()
                    );
                    if (response.getContentType().isEmpty() && errorRequest.getMethod() != HttpMethod.HEAD) {
                        response.contentType(MediaType.APPLICATION_JSON_TYPE);
                    }
                    Objects.requireNonNull(next).writeResponse(outboundAccess, errorRequest, response, null);
                });
                return;
            }

            Objects.requireNonNull(next).prepareAsyncRequestBody(msg);
            // the route is matched by the lifecycle, after the pre-matching filters, so that a
            // failure to match, e.g. of a route condition, is answered with an error response
            WebsocketRequestLifecycle requestLifecycle = new WebsocketRequestLifecycle(routeExecutor, router);
            ExecutionFlow<HttpResponse<?>> responseFlow = ExecutionFlow.async(
                ctx.channel().eventLoop(),
                () -> PropagatedContext.getOrEmpty().plus(new ServerHttpRequestContext(msg))
                    .propagate(() -> requestLifecycle.handle(msg))
            );
            responseFlow.onComplete((r, throwable) -> {
                // the upgrade does not read the body of its request, which is not empty when the
                // request went through the h2c upgrade handler: that aggregates every request
                // with an Upgrade header into a FullHttpRequest
                body.close();
                HttpResponse<?> response = r;
                if (response == null) {
                    // the lifecycle answers failures itself, this is a last resort so that the
                    // client is not left waiting for a response
                    response = routeExecutor.createDefaultErrorResponse(msg, throwable == null ? new IllegalStateException("No response to the WebSocket upgrade request") : throwable);
                }
                HttpResponse<?> actualResponse = response;
                if (ctx.executor().inEventLoop()) {
                    writeResponse(ctx, msg, requestLifecycle.shouldProceedNormally, requestLifecycle.propagatedContext, actualResponse, outboundAccess);
                } else {
                    ctx.executor().execute(() -> writeResponse(ctx, msg, requestLifecycle.shouldProceedNormally, requestLifecycle.propagatedContext, actualResponse, outboundAccess));
                }
            });
        } else {
            Objects.requireNonNull(next).accept(ctx, request, body, outboundAccess);
        }
    }

    @Override
    public void handleUnboundError(Throwable cause) {
        Objects.requireNonNull(next).handleUnboundError(cause);
    }

    @Override
    public void responseWritten(@Nullable Object attachment) {
        Objects.requireNonNull(next).responseWritten(attachment);
    }

    @Override
    public void responseFailed(@Nullable Object attachment, Throwable cause) {
        Objects.requireNonNull(next).responseFailed(attachment, cause);
    }

    private void writeResponse(ChannelHandlerContext ctx,
                               NettyHttpRequest<?> msg,
                               boolean shouldProceedNormally,
                               PropagatedContext propagatedContext,
                               HttpResponse<?> actualResponse,
                               OutboundAccess outboundAccess) {
        Runnable releaseRequest = releaseOnce(msg);
        if (cancelUpgrade) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Cancelling websocket upgrade, handler was removed while request was processing");
            }
            releaseRequest.run();
            return;
        }

        if (!shouldProceedNormally) {
            // not upgraded, answered like any other request: the request is released once the
            // response was written
            outboundAccess.attachment(msg);
            Objects.requireNonNull(next).writeResponse(outboundAccess, msg, actualResponse, null);
            return;
        }

        UriRouteMatch<Object, Object> routeMatch = RouteAttributes.getRouteMatch(actualResponse)
            .map(rm -> (UriRouteMatch<Object, Object>) rm)
            .orElseThrow(() -> new IllegalStateException("Route match is required!"));
        //Adding new handler to the existing pipeline to handle WebSocket Messages
        // a WebSocket route of handler functions carries its endpoint, a @ServerWebSocket route is to a bean
        WebSocketRouteEndpoint routeEndpoint = routeMatch.getRouteInfo()
            .getAttribute(WebSocketRouteEndpoint.ROUTE_ATTRIBUTE, WebSocketRouteEndpoint.class)
            .orElse(null);
        WebSocketBean<?> webSocketBean = routeEndpoint != null
            ? routeEndpoint
            : webSocketBeanRegistry.getWebSocket(routeMatch.getTarget().getClass());

        if (!isSupportedVersion(msg)) {
            // Hixie-75/76 or an unknown version: nothing is written to the channel directly. The
            // request is released once the response was written
            if (LOG.isDebugEnabled()) {
                LOG.debug("Rejecting websocket upgrade with an unsupported version: {}", msg.getHeaders().get(HttpHeaderNames.SEC_WEBSOCKET_VERSION));
            }
            outboundAccess.attachment(msg);
            outboundAccess.closeAfterWrite();
            Objects.requireNonNull(next).writeResponse(outboundAccess, msg,
                HttpResponse.status(HttpStatus.UPGRADE_REQUIRED)
                    .header(HttpHeaderNames.SEC_WEBSOCKET_VERSION, WebSocketVersion.V13.toHttpHeaderValue()),
                null);
            return;
        }

        if (!isValidHandshake(msg.getNativeRequest())) {
            // the handshaker would throw: answered like a malformed request, in its turn. The
            // request is released once the response was written
            if (LOG.isDebugEnabled()) {
                LOG.debug("Rejecting malformed websocket upgrade request");
            }
            outboundAccess.attachment(msg);
            outboundAccess.closeAfterWrite();
            Objects.requireNonNull(next).writeResponse(outboundAccess, msg, HttpResponse.badRequest(), null);
            return;
        }

        // the handshake writes the 101 to the channel directly, and the switch removes the handler
        // that writes the responses of the requests pipelined before this one: both wait until
        // those responses are written
        outboundAccess.runInResponseOrder(
            () -> {
                try {
                    upgrade(ctx, msg, propagatedContext, actualResponse, routeMatch, routeEndpoint, webSocketBean, releaseRequest, outboundAccess);
                } catch (Throwable e) {
                    // the connection does not know the request of an upgrade, so record it here
                    msg.responseFailed(e);
                    throw e;
                }
            },
            releaseRequest
        );
    }

    private void upgrade(ChannelHandlerContext ctx,
                         NettyHttpRequest<?> msg,
                         PropagatedContext propagatedContext,
                         HttpResponse<?> actualResponse,
                         UriRouteMatch<Object, Object> routeMatch,
                         @Nullable WebSocketRouteEndpoint routeEndpoint,
                         WebSocketBean<?> webSocketBean,
                         Runnable releaseRequest,
                         OutboundAccess outboundAccess) {
        ChannelPipeline pipeline = ctx.pipeline();

        int maxFramePayloadLength = maxFramePayloadLength(webSocketBean);
        try {
            installCompressionHandler(ctx, msg.getNativeRequest(), maxFramePayloadLength);
            handleHandshake(ctx, msg, webSocketBean, actualResponse, maxFramePayloadLength).addListener(future -> {
                if (future.isSuccess()) {
                    // the connection is no longer this request's: its close ends the session
                    msg.responseUpgraded();
                } else {
                    msg.responseFailed(future.cause());
                    // the 101 may be cut: nothing can follow it on this connection
                    ctx.channel().close();
                }
            });
        } catch (RuntimeException e) {
            // rejected before anything was written, e.g. for a malformed extension offer. It is
            // the turn of this request, so the rejection goes to the channel directly
            if (LOG.isDebugEnabled()) {
                LOG.debug("Rejecting websocket upgrade: {}", e.getMessage());
            }
            if (pipeline.get(COMPRESSION_HANDLER) != null) {
                pipeline.remove(COMPRESSION_HANDLER);
            }
            DefaultFullHttpResponse rejection = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.BAD_REQUEST, Unpooled.EMPTY_BUFFER);
            rejection.headers()
                .set(HttpHeaderNames.CONTENT_LENGTH, HttpHeaderValues.ZERO)
                .set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
            try {
                writeForRequest(ctx.channel(), msg, () -> ctx.channel().write(rejection)).addListener((ChannelFutureListener) future -> {
                    if (!future.isSuccess()) {
                        msg.responseFailed(future.cause());
                    }
                    releaseRequest.run();
                });
            } finally {
                // flushes the rejection and closes the connection
                outboundAccess.abort();
            }
            return;
        } catch (Throwable e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Failed to set up a websocket handshake: {}", e.getMessage(), e);
            }
            msg.responseFailed(e);
            try {
                releaseRequest.run();
            } finally {
                // this runs in place of the response of the request: nothing else answers it. The
                // responses before it still go out
                outboundAccess.abort();
            }
            return;
        }

        NettyServerWebSocketHandler webSocketHandler = null;
        try {
            // re-configure the pipeline. The session releases the request when it ends
            webSocketHandler = new NettyServerWebSocketHandler(
                nettyEmbeddedServices,
                webSocketSessionRepository,
                Objects.requireNonNull(handshaker),
                webSocketBean,
                msg,
                routeMatch,
                ctx,
                serverConfiguration,
                routeExecutor.getExecutorSelector(),
                routeExecutor.getCoroutineHelper().orElse(null),
                routeEndpoint,
                // the handlers of a WebSocket route run on the executor of the route
                routeEndpoint == null ? null : routeMatch.getRouteInfo().getExecutor(serverConfiguration),
                propagatedContext,
                releaseRequest);
            pipeline.addBefore(ctx.name(), NettyServerWebSocketHandler.ID, webSocketHandler);
            if (pipeline.get(ChannelPipelineCustomizer.HANDLER_IDLE_STATE) instanceof IdleStateHandler idleStateHandler) {
                // the time the upgrade waited for earlier responses does not count for the session
                idleStateHandler.resetReadTimeout();
            }

            pipeline.remove(ctx.name());
            try {
                pipeline.remove(ChannelPipelineCustomizer.HANDLER_ACCESS_LOGGER);
            } catch (NoSuchElementException ignored) {
                // the access logger is optional and may not be in the pipeline
            }

            // the connection of a WebSocket route reads once its handlers are done, see
            // NettyServerWebSocketHandler, the connection of a bean all the time
            ctx.channel().config().setAutoRead(routeEndpoint == null && webSocketHandler.readsFrames());
        } catch (Throwable e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error opening WebSocket: {}", e.getMessage(), e);
            }
            // before the release, which reports the outcome
            msg.responseFailed(e);
            if (webSocketHandler == null || pipeline.context(webSocketHandler) == null) {
                // no session releases the request when it ends
                releaseRequest.run();
            }
            ctx.writeAndFlush(new CloseWebSocketFrame(CloseReason.INTERNAL_ERROR.getCode(), CloseReason.INTERNAL_ERROR.getReason()));
        }
    }

    /**
     * Releases the given upgrade request at most once: this runs its disposal resources and
     * publishes the request terminated event, like for a request whose response was written.
     *
     * @param request The upgrade request
     * @param maxFramePayloadLength The configured maximum payload length
     * @return The release, which may run more than once
     */
    private Runnable releaseOnce(NettyHttpRequest<?> request) {
        RoutingInBoundHandler routingHandler = Objects.requireNonNull(next);
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                routingHandler.responseWritten(request);
            }
        };
    }

    /**
     * Add the {@link WebSocketServerExtensionHandler} that negotiates the {@code permessage-deflate}
     * extension. It is only added to the pipeline once a connection is actually upgraded, so that
     * plain HTTP requests do not pay for it. The netty handler picks the extensions offered by the
     * client up from the upgrade request as it passes through {@code channelRead}, and then answers
     * them on the {@code 101} response as it passes through {@code write}. As the request has already
     * been read at this point, a headers-only copy of it is replayed through the handler, with a sink
     * behind the handler so that the copy does not reach the HTTP request handler again.
     *
     * @param ctx The context of the HTTP request handler
     * @param request The upgrade request
     * @param maxFramePayloadLength The configured maximum payload length
     */
    private void installCompressionHandler(ChannelHandlerContext ctx, io.netty.handler.codec.http.HttpRequest request, int maxFramePayloadLength) {
        ChannelPipeline pipeline = ctx.pipeline();
        WebSocketServerExtensionHandler compressionHandler = nettyEmbeddedServices.getZlibCodecFactory()
            .newWebSocketServerCompressionHandler(maxFramePayloadLength);
        pipeline.addBefore(ctx.name(), COMPRESSION_HANDLER, compressionHandler);
        pipeline.addBefore(ctx.name(), UpgradeRequestSink.ID, UpgradeRequestSink.INSTANCE);
        try {
            compressionHandler.channelRead(pipeline.context(compressionHandler), new DefaultHttpRequest(
                request.protocolVersion(),
                request.method(),
                request.uri(),
                request.headers()
            ));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to negotiate websocket extensions", e);
        } finally {
            pipeline.remove(UpgradeRequestSink.ID);
        }
    }

    /**
     * Do the handshaking for WebSocket request.
     *
     * @param ctx           The channel handler context
     * @param req           The request
     * @param webSocketBean The web socket bean
     * @param response      The response
     * @param maxFramePayloadLength The configured maximum payload length
     * @return The channel future
     **/
    private ChannelFuture handleHandshake(ChannelHandlerContext ctx, NettyHttpRequest<?> req, WebSocketBean<?> webSocketBean, HttpResponse<?> response, int maxFramePayloadLength) {
        WebSocketServerHandshakerFactory wsFactory =
                new WebSocketServerHandshakerFactory(
                        getWebSocketURL(ctx, req),
                        findSubprotocols(webSocketBean),
                        true,
                        maxFramePayloadLength
                );
        handshaker = wsFactory.newHandshaker(req.getNativeRequest());
        io.micronaut.http.HttpHeaders headers = response.getHeaders();
        io.netty.handler.codec.http.HttpHeaders nettyHeaders;
        if (headers instanceof NettyHttpHeaders httpHeaders) {
            nettyHeaders = httpHeaders.getNettyHeaders();
        } else {
            nettyHeaders = new DefaultHttpHeaders();
            for (Map.Entry<String, List<String>> entry : headers) {
                nettyHeaders.add(entry.getKey(), entry.getValue());
            }
        }
        Channel channel = ctx.channel();
        WebSocketServerHandshaker handshaker = this.handshaker;
        if (handshaker == null) {
            // the version was checked before
            throw new WebSocketServerHandshakeException("Unsupported WebSocket version");
        }
        return writeForRequest(channel, req, () -> handshaker.handshake(
            channel,
            req.toFullHttpRequest(),
            nettyHeaders,
            channel.newPromise()
        ));
    }

    /**
     * Write a response to the channel directly, bypassing the PipeliningServerHandler. The request
     * is exposed to the access log for this write.
     *
     * @param channel The channel
     * @param request The request that is answered
     * @param write   Writes the response
     * @return The future of the write
     */
    private static ChannelFuture writeForRequest(Channel channel, NettyHttpRequest<?> request, Supplier<ChannelFuture> write) {
        Attribute<Object> responseRequest = channel.attr(HttpAccessLogHandler.RESPONSE_REQUEST);
        responseRequest.set(request);
        try {
            return write.get();
        } finally {
            responseRequest.set(null);
        }
    }

    /**
     * @param webSocketBean The WebSocket bean
     * @return The largest payload of a message of the endpoint
     */
    private static int maxFramePayloadLength(WebSocketBean<?> webSocketBean) {
        return webSocketBean.messageMethod()
                .map(m -> m.intValue(OnMessage.class, "maxPayloadLength")
                .orElse(65536)).orElse(65536);
    }

    /**
     * @param request The upgrade request
     * @return Whether the request asks for a WebSocket version of RFC 6455 or its drafts 7 and 8
     */
    private static boolean isSupportedVersion(HttpRequest<?> request) {
        String version = request.getHeaders().get(HttpHeaderNames.SEC_WEBSOCKET_VERSION);
        if (version == null) {
            return false;
        }
        String trimmed = version.trim();
        return trimmed.equals(WebSocketVersion.V13.toHttpHeaderValue())
            || trimmed.equals(WebSocketVersion.V08.toHttpHeaderValue())
            || trimmed.equals(WebSocketVersion.V07.toHttpHeaderValue());
    }

    /**
     * Whether the handshaker accepts the request. These are the checks of the handshakers of the
     * supported versions, made before the handshake so that a malformed request can still be
     * answered like any other HTTP request.
     *
     * @param request The upgrade request
     * @return Whether the handshake can be done
     */
    private static boolean isValidHandshake(io.netty.handler.codec.http.HttpRequest request) {
        HttpHeaders headers = request.headers();
        return io.netty.handler.codec.http.HttpMethod.GET.equals(request.method())
            && headers.containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.UPGRADE, true)
            && headers.contains(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET, true)
            && headers.contains(HttpHeaderNames.SEC_WEBSOCKET_KEY);
    }

    /**
     * Find the WebSocket route of an upgrade request. A WebSocket route of the route builder is
     * preferred: of the ones that accept the port and the conditions of the request, e.g. their
     * where predicates, the closest route, then the first of the lowest order, like the route of
     * any other request. Otherwise, the first route of a {@code @ServerWebSocket} bean whose
     * template matches.
     *
     * @param router The router
     * @param request The upgrade request
     * @param maxFramePayloadLength The configured maximum payload length
     * @return The WebSocket route, if any
     */
    private static Optional<UriRouteMatch<Object, Object>> findWebSocketRoute(Router router, HttpRequest<?> request) {
        // the conditions of the routes of the path are only evaluated when a WebSocket route of
        // the route builder has the path: a @ServerWebSocket upgrade only evaluates its own
        boolean anyFunctionalRoute = router.<Object, Object>findAny(request.getPath(), null)
            .anyMatch(rm -> rm.getHttpMethod() == HttpMethod.GET && isFunctionalWebSocketRoute(rm));
        List<UriRouteMatch<Object, Object>> functionalRoutes = !anyFunctionalRoute ? List.of() : router.<Object, Object>findAny(request.getPath(), request)
            .filter(rm -> rm.getHttpMethod() == HttpMethod.GET && isFunctionalWebSocketRoute(rm))
            // WebSocket endpoints are default routes, not upgraded on a listener that does not expose them
            .filter(rm -> rm.getRouteInfo().getPort() != null || router.exposesDefaultRoutes(request))
            .toList();
        if (!functionalRoutes.isEmpty()) {
            // a route selector of the routes selects among them, as for the route of any other request
            return DefaultRouter.selectClosest(request, functionalRoutes).stream()
                .min(Comparator.comparingInt(rm -> rm.getRouteInfo().getOrder()));
        }
        return router.<Object, Object>find(HttpMethod.GET, request.getPath(), request)
            .filter(rm -> rm.isAnnotationPresent(OnMessage.class) || rm.isAnnotationPresent(OnOpen.class))
            .filter(rm -> !isFunctionalWebSocketRoute(rm))
            .filter(rm -> rm.getRouteInfo().getPort() != null || router.exposesDefaultRoutes(request))
            .filter(rm -> rm.getRouteInfo().matching(request))
            .findFirst();
    }

    /**
     * @param webSocketBean The WebSocket bean
     * @return The subprotocols the WebSocket supports, comma separated, or {@code null} if none
     */
    private static @Nullable String findSubprotocols(WebSocketBean<?> webSocketBean) {
        if (webSocketBean instanceof WebSocketRouteEndpoint) {
            List<String> supported = webSocketBean.getSubprotocols();
            return supported.isEmpty() ? null : String.join(",", supported);
        }
        return webSocketBean.getBeanDefinition().stringValue(ServerWebSocket.class, "subprotocols")
            .filter(s -> !StringUtils.isEmpty(s))
            .orElse(null);
    }

    /**
     * @param routeMatch A route match
     * @return Whether it is a WebSocket route of the route builder, rather than of a
     * {@code @ServerWebSocket} bean
     */
    private static boolean isFunctionalWebSocketRoute(RouteMatch<?> routeMatch) {
        return routeMatch.getRouteInfo().getAttributes().get(WebSocketRouteEndpoint.ROUTE_ATTRIBUTE) instanceof WebSocketRouteEndpoint;
    }

    /**
     * Obtains the web socket URL.
     *
     * @param ctx The context
     * @param req The request
     * @return The socket URL
     */
    private String getWebSocketURL(ChannelHandlerContext ctx, HttpRequest req) {
        boolean isSecure = ctx.pipeline().get(SslHandler.class) != null;
        return (isSecure ? SCHEME_SECURE_WEBSOCKET : SCHEME_WEBSOCKET) + req.getHeaders().get(HttpHeaderNames.HOST) + req.getUri();
    }

    @Override
    public void removed() {
        cancelUpgrade = true;
    }

    public void setNext(RoutingInBoundHandler next) {
        this.next = next;
    }

    /**
     * Swallows the copy of the upgrade request that is replayed through the compression handler.
     * The copy is not reference counted, so there is nothing to release.
     */
    @ChannelHandler.Sharable
    private static final class UpgradeRequestSink extends ChannelInboundHandlerAdapter {
        static final String ID = "websocket-upgrade-request-sink";
        static final UpgradeRequestSink INSTANCE = new UpgradeRequestSink();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            // intentionally empty: the replayed copy must not reach the HTTP request handler again
        }
    }

    private static final class WebsocketRequestLifecycle extends RequestLifecycle {
        boolean shouldProceedNormally;
        /**
         * The context of the upgrade request after the filters, e.g. with the elements added by
         * a filter, that the handlers of the WebSocket run in.
         */
        PropagatedContext propagatedContext = PropagatedContext.empty();

        private final Router router;
        @Nullable
        private NettyHttpRequest<?> nettyRequest;
        @Nullable
        private MutableHttpResponse<?> proceed;

        WebsocketRequestLifecycle(RouteExecutor routeExecutor, Router router) {
            super(routeExecutor);
            this.router = router;
        }

        @Override
        protected void onUnhandledError(Throwable cause) {
            NettyHttpRequest<?> request = nettyRequest;
            if (request != null) {
                request.responseFailed(cause);
            }
        }

        @Override
        protected void onFilteredRequest(HttpRequest<?> filteredRequest) {
            NettyHttpRequest<?> request = nettyRequest;
            if (request != null) {
                request.setFilteredRequest(filteredRequest);
            }
        }

        @Override
        protected @Nullable UriRouteMatch<Object, Object> matchRoute(HttpRequest<?> request) {
            // the rejection of a route selector is the one of this routing
            RouteRejections.clear(request);
            // the conditions of the route, e.g. a @RouteCondition, which reads the request of the
            // context, apply to the upgrade request. Router.find(HttpMethod, path, request) only
            // matches the method and the path, so the conditions are tested here, once
            return PropagatedContext.getOrEmpty().plus(new ServerHttpRequestContext(request))
                .propagate(() -> findWebSocketRoute(router, request).orElse(null));
        }

        @Override
        protected ExecutionFlow<HttpResponse<?>> provideRouteResponse(HttpRequest<?> request,
                                                                      @Nullable UriRouteMatch<Object, Object> routeMatch,
                                                                      PropagatedContext propagatedContext) {
            if (routeMatch == null) {
                // a route selector that rejected the upgrade answers 406 or 415, as for other requests
                ExecutionFlow<HttpResponse<?>> rejection = rejectionResponse(request, propagatedContext);
                if (rejection != null) {
                    return rejection;
                }
                return ExecutionFlow.error(new HttpStatusException(HttpStatus.NOT_FOUND, "WebSocket Not Found"));
            }
            this.propagatedContext = propagatedContext;
            MutableHttpResponse<?> response = HttpResponse.ok();
            RouteAttributes.setRouteMatch(response, routeMatch);
            RouteAttributes.setRouteInfo(response, routeMatch.getRouteInfo());
            proceed = response;
            return ExecutionFlow.just(response);
        }

        @Override
        protected @Nullable HttpResponse<?> checkLoopbackHost(HttpRequest<?> request) {
            // checked as it arrived, with the configuration of its server: see NettyLoopbackHostCheck
            return null;
        }

        ExecutionFlow<HttpResponse<?>> handle(NettyHttpRequest<?> request) {
            this.nettyRequest = request;
            return normalFlow(request).map(r -> {
                if (r == proceed) {
                    shouldProceedNormally = true;
                }
                return r;
            });
        }
    }
}
