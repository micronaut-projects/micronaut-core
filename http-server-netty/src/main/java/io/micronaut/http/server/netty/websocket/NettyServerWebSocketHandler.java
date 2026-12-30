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

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.bind.BoundExecutable;
import io.micronaut.core.bind.DefaultExecutableBinder;
import io.micronaut.core.bind.ExecutableBinder;
import io.micronaut.core.convert.value.ConvertibleValues;
import io.micronaut.core.execution.CompletableFutureExecutionFlow;
import io.micronaut.core.execution.CompletionStages;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImmediateExecutor;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Executable;
import io.micronaut.core.type.ReturnType;
import io.micronaut.core.util.KotlinUtils;
import io.micronaut.http.HttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.bind.binders.ContinuationArgumentBinder;
import io.micronaut.http.context.ServerHttpRequestContext;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.http.netty.websocket.AbstractNettyWebSocketHandler;
import io.micronaut.http.netty.websocket.NettyWebSocketSession;
import io.micronaut.http.netty.websocket.WebSocketSessionRepository;
import io.micronaut.http.reactive.execution.ReactiveExecutionFlow;
import io.micronaut.http.server.CoroutineHelper;
import io.micronaut.http.server.netty.NettyEmbeddedServices;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.MethodExecutionHandle;
import io.micronaut.scheduling.executor.ExecutorSelector;
import io.micronaut.scheduling.executor.ThreadSelectionConfiguration;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.UriRouteMatch;
import io.micronaut.web.router.websocket.WebSocketRouteEndpoint;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketPingMessage;
import io.micronaut.websocket.WebSocketPongMessage;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.bind.WebSocketState;
import io.micronaut.websocket.context.WebSocketBean;
import io.micronaut.websocket.event.WebSocketMessageProcessedEvent;
import io.micronaut.websocket.event.WebSocketSessionClosedEvent;
import io.micronaut.websocket.event.WebSocketSessionOpenEvent;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoop;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.ContinuationWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameDecoder;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.timeout.IdleStateEvent;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.Fuseable;
import reactor.core.publisher.Flux;
import reactor.util.context.Context;

import java.security.Principal;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * A handler for {@link WebSocketFrame} instances.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
public class NettyServerWebSocketHandler extends AbstractNettyWebSocketHandler {

    /**
     * The id of the handler used when adding it to the Netty pipeline.
     */
    public static final String ID = "websocket-handler";

    /**
     * The name of the handler before the frame decoder of a WebSocket route, see {@link #decodeHeld()}.
     */
    private static final String DECODE_TRIGGER = "websocket-decode-trigger";

    /**
     * The most bytes a connection to a WebSocket route reads on, undecoded, while its pending
     * messages are full, see {@link HeldReads}: it reads so that it notices a client that drops
     * the connection without a close.
     */
    private static final int MAX_HELD_READ_BYTES = 64 * 1024;
    /**
     * The number of frames held while the open handler runs at which reading stops.
     */
    private static final int PAUSE_FRAMES_WHILE_OPENING = 64;
    /**
     * The most frames held while the open handler runs, including what the last read brought.
     */
    private static final int MAX_FRAMES_WHILE_OPENING = 1024;

    private final NettyWebSocketSession serverSession;
    private final Channel channel;
    private final NettyEmbeddedServices nettyEmbeddedServices;
    /**
     * Releases the upgrade request, which the session uses until it ends.
     */
    private final Runnable releaseRequest;
    /**
     * The event loop of the channel, on which the completion of a callback is counted.
     */
    private final EventLoop eventLoop;
    /**
     * The number of {@code @OnOpen}, {@code @OnMessage}, {@code @OnClose} and {@code @OnError}
     * handlers, or handler functions of a WebSocket route, pings and pongs included, still
     * running, which may use the request.
     */
    private final AtomicInteger runningHandlers = new AtomicInteger();
    /**
     * Whether the handler was removed, i.e. the session ended.
     */
    private volatile boolean removed;
    @Nullable
    private final CoroutineHelper coroutineHelper;

    @Nullable
    private final Argument<?> bodyArgument;
    @Nullable
    private final Argument<?> pongArgument;
    private final ThreadSelectionConfiguration threadSelection;
    private final ExecutorSelector executorSelector;
    /**
     * The executor of a WebSocket route of handler functions, or {@code null} for a
     * {@code @ServerWebSocket} bean, whose methods select their executor.
     */
    @Nullable
    private final Executor routeExecutor;
    private final PropagatedContext propagatedContext;
    /**
     * The endpoint of a WebSocket route of handler functions, or {@code null} for a bean.
     */
    @Nullable
    private final WebSocketRouteEndpoint routeEndpoint;
    @Nullable
    private final MethodExecutionHandle<?, ?> pingHandler;
    @Nullable
    private final Argument<?> pingArgument;
    /**
     * The most messages of a connection to a WebSocket route that are handled at the same time,
     * see {@link io.micronaut.web.router.websocket.WebSocketEndpointSpec#maxConcurrentMessages(int)}.
     * {@code 0} for a bean, whose messages are handled as they are read.
     */
    private final int maxConcurrentMessages;
    /**
     * Whether the endpoint of a WebSocket route receives the messages as a stream, see
     * {@link io.micronaut.web.router.websocket.WebSocketEndpointSpec#onMessageStream}.
     */
    private final boolean streamsMessages;
    /**
     * The most frames of a WebSocket route that wait for its handlers, see {@link #pendingFrames},
     * or {@code 0} for no limit.
     */
    private final int maxPendingFrames;
    /**
     * The frames a {@code @ServerWebSocket} bean received while its open handler runs, handled once it completed.
     * Event loop only.
     */
    private final Queue<WebSocketFrame> framesWhileOpening = new ArrayDeque<>();
    /**
     * The payload bytes held in {@link #framesWhileOpening}. Event loop only.
     */
    private long bytesWhileOpening;
    /**
     * The payload bytes of the message the last frame of {@link #framesWhileOpening} belongs to. Event loop only.
     */
    private long messageBytesWhileOpening;
    /**
     * Whether the open handler runs: the messages wait. Event loop only.
     */
    private boolean opening;
    /**
     * The handlers of the messages of a WebSocket route that run. Event loop only.
     */
    private int handling;
    /**
     * The data frames of a WebSocket route that wait for the handlers, in order. The connection
     * reads at most {@link #maxPendingFrames} ahead, so a client cannot send messages faster than
     * they are handled, while it still reads its pings and its close. Event loop only.
     */
    private final ArrayDeque<WebSocketFrame> pendingFrames = new ArrayDeque<>();
    /**
     * The frame decoder of a connection to a WebSocket route with a limit of pending frames: it
     * decodes one frame at a time once the pending frames almost fill up, so that the frames of a
     * read do not exceed the limit, and holds the bytes of the others. Event loop only.
     */
    @Nullable
    private ByteToMessageDecoder frameDecoder;
    /**
     * The context of the handler before {@link #frameDecoder}, which gives it nothing to decode
     * the bytes it held. Event loop only.
     */
    @Nullable
    private ChannelHandlerContext decodeTrigger;
    /**
     * The handler before {@link #frameDecoder} that holds the bytes read while the pending frames
     * are full, see {@link HeldReads}. Event loop only.
     */
    @Nullable
    private HeldReads heldReads;
    /**
     * Whether {@link #frameDecoder} decoded one frame at a time, so that it may hold the bytes of
     * frames. Event loop only.
     */
    private boolean decoderMayHold;
    /**
     * The frames this handler received, to tell whether {@link #frameDecoder} decoded one. Event loop only.
     */
    private long framesReceived;
    /**
     * Whether a frame of a WebSocket route is being handled: a handler that is done meanwhile
     * lets the next frames wait until that frame is done with. Event loop only.
     */
    private boolean dispatching;
    /**
     * Whether a handler was done while {@link #dispatching}: the pending frames are handled once
     * the frame is done with. Event loop only.
     */
    private boolean recheckPending;
    /**
     * The context of this handler once it is added. Event loop only.
     */
    @Nullable
    private ChannelHandlerContext handlerContext;

    /**
     * Default constructor.
     *
     * @param nettyEmbeddedServices      The netty embedded services
     * @param webSocketSessionRepository The web socket sessions repository
     * @param handshaker                 The handshaker
     * @param webSocketBean              The web socket bean
     * @param request                    The request used to create the websocket
     * @param routeMatch                 The route match
     * @param ctx                        The channel handler context
     * @param executorSelector           The executor selector
     * @param coroutineHelper            Helper for kotlin coroutines
     * @param routeEndpoint              The endpoint of a WebSocket route of handler functions, or {@code null} for a bean
     * @param routeExecutor              The executor of the WebSocket route of handler functions, or {@code null} for a bean
     * @param propagatedContext          The context of the upgrade request after the filters
     * @param releaseRequest             Releases the request used to create the websocket once
     *                                   the session ended
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    NettyServerWebSocketHandler(
        NettyEmbeddedServices nettyEmbeddedServices,
        WebSocketSessionRepository webSocketSessionRepository,
        WebSocketServerHandshaker handshaker,
        WebSocketBean<?> webSocketBean,
        HttpRequest<?> request,
        UriRouteMatch<Object, Object> routeMatch,
        ChannelHandlerContext ctx,
        ThreadSelectionConfiguration threadSelection,
        ExecutorSelector executorSelector,
        @Nullable CoroutineHelper coroutineHelper,
        @Nullable WebSocketRouteEndpoint routeEndpoint,
        @Nullable Executor routeExecutor,
        PropagatedContext propagatedContext,
        Runnable releaseRequest) {
        super(
                nettyEmbeddedServices.getRequestArgumentSatisfier().getBinderRegistry(),
                nettyEmbeddedServices.getMediaTypeCodecRegistry(),
                nettyEmbeddedServices.getMessageBodyHandlerRegistry(),
                webSocketBean,
                request,
                routeMatch.getVariableValues(),
                handshaker.version(),
                handshaker.selectedSubprotocol(),
                webSocketSessionRepository,
                nettyEmbeddedServices.getApplicationContext().getConversionService());

        this.threadSelection = threadSelection;
        this.executorSelector = executorSelector;
        this.releaseRequest = releaseRequest;
        this.eventLoop = ctx.channel().eventLoop();
        this.routeExecutor = routeExecutor;
        // the handlers run in the context of the upgrade request, e.g. with the elements that a
        // filter added to it, and with the upgrade request as the current request
        this.propagatedContext = propagatedContext.plus(new ServerHttpRequestContext(request));
        this.routeEndpoint = routeEndpoint;
        this.maxConcurrentMessages = routeEndpoint == null ? 0 : routeEndpoint.maxConcurrentMessages();
        this.streamsMessages = routeEndpoint != null && routeEndpoint.streamsMessages();
        this.maxPendingFrames = routeEndpoint == null ? 0 : routeEndpoint.maxPendingMessages();
        this.pingHandler = routeEndpoint == null ? null : routeEndpoint.pingMethod();
        this.pingArgument = routeEndpoint == null ? null : routeEndpoint.pingArgument();

        this.channel = ctx.channel();
        this.serverSession = createWebSocketSession(ctx);

        if (routeEndpoint != null) {
            // the handler functions declare the type of their message: it is never bound from the
            // upgrade request, e.g. from a query parameter of the same name
            this.bodyArgument = routeEndpoint.messageArgument();
            this.pongArgument = routeEndpoint.pongArgument();
        } else {
            ExecutableBinder<WebSocketState> binder = new DefaultExecutableBinder<>();
            this.bodyArgument = messageHandler == null ? null : bodyArgument(binder, webSocketBean, messageHandler);
            this.pongArgument = pongHandler == null ? null : pongArgument(binder, webSocketBean, pongHandler);
        }

        this.nettyEmbeddedServices = nettyEmbeddedServices;
        this.coroutineHelper = coroutineHelper;
        RouteAttributes.setRouteMatch(request, routeMatch);

        if (routeEndpoint != null) {
            // the first message is handled once the open handler is done
            opening = true;
            // the handlers of the route run on its executor, the event loop by default, with the
            // upgrade request as the current request
            boolean onEventLoop = routeExecutor == ImmediateExecutor.INSTANCE;
            Executor handlerExecutor = onEventLoop ? channel.eventLoop() : Objects.requireNonNull(routeExecutor);
            Executor executor = command -> {
                if (onEventLoop && channel.eventLoop().inEventLoop()) {
                    // already on the executor of the route: no task per message
                    this.propagatedContext.propagate(command);
                } else {
                    handlerExecutor.execute(() -> this.propagatedContext.propagate(command));
                }
            };
            routeEndpoint.connected(serverSession, executor, error -> {
                ChannelHandlerContext handlerCtx = channel.pipeline().context(this);
                handlerFailed(handlerCtx == null ? ctx : handlerCtx, error);
            }, NettyServerWebSocketHandler::releaseDiscarded);
        }
        ExecutionFlow<?> openFlow = callOpenMethod(ctx);
        // the messages of a bean are handled once the open handler completed, which may reject
        // the session
        boolean beanOpenPending = routeEndpoint == null && openFlow.tryComplete() == null;
        if (routeEndpoint == null) {
            opening = beanOpenPending;
        }
        openFlow.onComplete((v, t) -> {
            if (beanOpenPending) {
                if (channel.eventLoop().inEventLoop()) {
                    opened();
                } else {
                    channel.eventLoop().execute(this::opened);
                }
            }
            if (t != null) {
                forwardErrorToUser(ctx, e -> {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error Opening WebSocket [" + webSocketBean + "]: " + e.getMessage(), e);
                    }
                }, t);
            }
            if (maxConcurrentMessages > 0) {
                channel.eventLoop().execute(() -> {
                    opening = false;
                    handlePending();
                });
            }
        });

        ApplicationEventPublisher<WebSocketSessionOpenEvent> eventPublisher =
                nettyEmbeddedServices.getEventPublisher(WebSocketSessionOpenEvent.class);

        try {
            eventPublisher.publishEvent(new WebSocketSessionOpenEvent(serverSession));
        } catch (Exception e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error publishing WebSocket opened event: " + e.getMessage(), e);
            }
        }
    }

    /**
     * Release a message of a stream of messages that no subscriber receives: a frame or a buffer
     * of the connection.
     */
    private static void releaseDiscarded(Object message) {
        if (message instanceof io.netty.util.ReferenceCounted counted) {
            if (counted.refCnt() > 0) {
                counted.release();
            }
        } else if (message instanceof io.micronaut.core.io.buffer.ReferenceCounted counted) {
            counted.release();
        }
    }

    private @Nullable Argument<?> bodyArgument(ExecutableBinder<WebSocketState> binder, WebSocketBean<?> webSocketBean, MethodExecutionHandle<?, ?> messageHandler) {
        BoundExecutable<?, ?> bound = binder.tryBind(messageHandler.getExecutableMethod(), webSocketBinder, new WebSocketState(serverSession, originatingRequest));
        List<Argument<?>> unboundArguments = bound.getUnboundArguments();

        if (unboundArguments.size() == 1) {
            return unboundArguments.getFirst();
        }
        if (LOG.isErrorEnabled()) {
            LOG.error("WebSocket @OnMessage method {}.{} should define exactly 1 message parameter, but found 2 possible candidates: {}", webSocketBean.getTarget(), messageHandler.getExecutableMethod(), unboundArguments);
        }

        if (serverSession.isOpen()) {
            serverSession.close(CloseReason.INTERNAL_ERROR);
        }
        return null;
    }

    private @Nullable Argument<?> pongArgument(ExecutableBinder<WebSocketState> binder, WebSocketBean<?> webSocketBean, MethodExecutionHandle<?, ?> pongHandler) {
        BoundExecutable<?, ?> bound = binder.tryBind(pongHandler.getExecutableMethod(), webSocketBinder, new WebSocketState(serverSession, originatingRequest));
        List<Argument<?>> unboundArguments = bound.getUnboundArguments();
        if (unboundArguments.size() == 1 && unboundArguments.getFirst().isAssignableFrom(WebSocketPongMessage.class)) {
            return unboundArguments.getFirst();
        }
        if (LOG.isErrorEnabled()) {
            LOG.error("WebSocket @OnMessage pong handler method {}.{} should define exactly 1 message parameter assignable from a WebSocketPongMessage, but found: {}", webSocketBean.getTarget(), pongHandler.getExecutableMethod(), unboundArguments);
        }

        if (serverSession.isOpen()) {
            serverSession.close(CloseReason.INTERNAL_ERROR);
        }
        return null;
    }

    @Override
    public NettyWebSocketSession getSession() {
        return serverSession;
    }

    @Override
    public Argument<?> getBodyArgument() {
        return Objects.requireNonNull(bodyArgument);
    }

    @Override
    public Argument<?> getPongArgument() {
        return Objects.requireNonNull(pongArgument);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof IdleStateEvent) {
            writeCloseFrameAndTerminate(ctx, CloseReason.GOING_AWAY);
        } else {
            super.userEventTriggered(ctx, evt);
        }
    }

    @Override
    public boolean acceptInboundMessage(Object msg) {
        return msg instanceof WebSocketFrame;
    }

    @Override
    protected NettyWebSocketSession createWebSocketSession(ChannelHandlerContext ctx) {
        WebSocketSessionRepository requiredWebSocketSessionRepository = Objects.requireNonNull(webSocketSessionRepository);

        String id = originatingRequest.getHeaders().get(HttpHeaderNames.SEC_WEBSOCKET_KEY);
        final Channel channel = ctx.channel();

        NettyWebSocketSession session = new NettyWebSocketSession(
                Objects.requireNonNull(id),
                channel,
                originatingRequest,
                mediaTypeCodecRegistry,
                messageBodyHandlerRegistry,
                webSocketVersion.toHttpHeaderValue(),
                ctx.pipeline().get(SslHandler.class) != null
        ) {

            private final ConvertibleValues<Object> uriVars = ConvertibleValues.of(uriVariables);

            @Override
            public Optional<String> getSubprotocol() {
                return Optional.ofNullable(subProtocol);
            }

            @Override
            public Set<? extends WebSocketSession> getOpenSessions() {
                // the group only holds websocket channels, one attribute read each is all it takes
                Set<WebSocketSession> open = new HashSet<>();
                for (Channel ch : requiredWebSocketSessionRepository.getChannelGroup()) {
                    NettyWebSocketSession s = ch.attr(NettyWebSocketSession.WEB_SOCKET_SESSION_KEY).get();
                    if (s != null && s.isOpen()) {
                        open.add(s);
                    }
                }
                return open;
            }

            @Override
            public void close(CloseReason closeReason) {
                super.close(closeReason);
                requiredWebSocketSessionRepository.removeChannel(ctx.channel());
            }

            @Override
            public Optional<Principal> getUserPrincipal() {
                return originatingRequest.getAttribute(HttpAttributes.PRINCIPAL, Principal.class);
            }

            @Override
            public ConvertibleValues<Object> getUriVariables() {
                return uriVars;
            }

        };

        requiredWebSocketSessionRepository.addChannel(channel);

        return session;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
        handlerContext = ctx;
        super.handlerAdded(ctx);
        if (maxConcurrentMessages > 0) {
            if (maxPendingFrames > 0) {
                limitDecoding(ctx.pipeline());
            }
            handlePending();
        }
    }

    /**
     * Keep the frames of a read within the limit of pending frames: a socket read can hold many
     * frames, which the frame decoder decodes at once unless it decodes one at a time.
     */
    private void limitDecoding(ChannelPipeline pipeline) {
        if (pipeline.get(WebSocketFrameDecoder.class) instanceof ByteToMessageDecoder decoder) {
            ChannelHandlerContext decoderContext = pipeline.context(decoder);
            if (decoderContext != null) {
                HeldReads held = new HeldReads();
                pipeline.addBefore(decoderContext.name(), DECODE_TRIGGER, held);
                decodeTrigger = pipeline.context(DECODE_TRIGGER);
                heldReads = held;
                frameDecoder = decoder;
                updateDecoding();
            }
        }
    }

    /**
     * Let the frame decoder decode one frame at a time once at most one frame fits in the pending
     * frames: it stops after the frame that fills them.
     */
    private void updateDecoding() {
        ByteToMessageDecoder decoder = frameDecoder;
        if (decoder != null) {
            boolean oneAtATime = maxPendingFrames - pendingFrames.size() <= 1;
            decoder.setSingleDecode(oneAtATime);
            if (oneAtATime) {
                decoderMayHold = true;
            }
        }
    }

    /**
     * Decode the frames whose bytes the frame decoder held, as far as the pending frames allow:
     * the handler before the decoder gives it an empty buffer, so that it decodes what it holds.
     */
    private void decodeHeld() {
        ChannelHandlerContext trigger = decodeTrigger;
        while (trigger != null && !trigger.isRemoved() && decoderMayHold && pendingFrames.size() < maxPendingFrames) {
            decoderMayHold = false;
            updateDecoding();
            long received = framesReceived;
            trigger.fireChannelRead(Unpooled.EMPTY_BUFFER);
            if (framesReceived == received) {
                // nothing left: the reads go on
                break;
            }
        }
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
        if (routeEndpoint == null && beanFrameRead(ctx, msg)) {
            return;
        }
        if (maxConcurrentMessages > 0 && !dispatching) {
            dispatching = true;
            try {
                routeFrameRead(ctx, msg);
            } finally {
                dispatching = false;
            }
            if (recheckPending) {
                // a handler of this frame, or of another, was done meanwhile
                handlePending();
            }
            return;
        }
        routeFrameRead(ctx, msg);
    }

    @Override
    protected boolean holdsFramesWhileMessageHandled() {
        // a WebSocket route reads its messages as its maximum of concurrent messages allows, see
        // routeFrameRead
        return routeEndpoint == null;
    }

    private void routeFrameRead(ChannelHandlerContext ctx, Object msg) {
        if (maxConcurrentMessages > 0) {
            framesReceived++;
            WebSocketFrame frame = (WebSocketFrame) msg;
            if (frame instanceof CloseWebSocketFrame) {
                // handled at once, whatever the handlers that run, e.g. the open handler of a
                // stream that ends when the connection closes
                closePending(ctx);
            } else if (isData(frame) && (!pendingFrames.isEmpty() || !mayHandle())) {
                // handled in order, once the handlers before it are done; pings are answered meanwhile
                pendingFrames.add(frame.retain());
                updateDecoding();
                return;
            }
        }
        super.channelRead0(ctx, msg);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        super.channelReadComplete(ctx);
        if (maxConcurrentMessages > 0) {
            // e.g. a ping after a frame that the decoder decoded on its own
            decodeHeld();
            readAhead(ctx);
        }
    }

    @Override
    protected void handleWebSocketFrame(ChannelHandlerContext ctx, WebSocketFrame msg) {
        if (pingHandler != null && msg instanceof PingWebSocketFrame ping && serverSession.isOpen()) {
            // the content outlives the pong that answers the ping
            ByteBuf content = ping.content().retainedDuplicate();
            super.handleWebSocketFrame(ctx, msg);
            callPingHandler(ctx, pingHandler, content);
        } else {
            super.handleWebSocketFrame(ctx, msg);
        }
    }

    private void callPingHandler(ChannelHandlerContext ctx, MethodExecutionHandle<?, ?> handler, ByteBuf content) {
        WebSocketPingMessage message = new WebSocketPingMessage(NettyByteBufferFactory.DEFAULT.wrap(content));
        try {
            ExecutableBinder<WebSocketState> binder = new DefaultExecutableBinder<>(Map.of(Objects.requireNonNull(pingArgument), message));
            BoundExecutable<?, ?> boundExecutable = binder.bind(handler.getExecutableMethod(), webSocketBinder, new WebSocketState(serverSession, originatingRequest));
            invokeExecutable(boundExecutable, handler).onComplete((v, t) -> {
                content.release();
                if (t != null) {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error Processing WebSocket Ping Message [{}]: {}", webSocketBean, t.getMessage(), t);
                    }
                    handlerFailed(ctx, t);
                }
            });
        } catch (Throwable e) {
            content.release();
            if (LOG.isErrorEnabled()) {
                LOG.error("Error Processing WebSocket Ping Message [{}]: {}", webSocketBean, e.getMessage(), e);
            }
            handlerFailed(ctx, e);
        }
    }

    @Override
    protected ExecutionFlow<?> invokeExecutable(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> handler) {
        runningHandlers.incrementAndGet();
        ExecutionFlow<?> flow;
        try {
            flow = invokeLimited(boundExecutable, handler);
        } catch (Throwable e) {
            handlerCompleted();
            throw e;
        }
        if (flow.tryComplete() != null) {
            handlerCompleted();
            return flow;
        }
        // the handler still runs: the request it may use is released once it completed, even if
        // the session ended meanwhile
        DelayedExecutionFlow<Object> completion = DelayedExecutionFlow.create();
        flow.onComplete((value, throwable) -> {
            try {
                completion.complete(value, throwable);
            } finally {
                // counted on the event loop, after any @OnError handler the completion triggered
                // was invoked
                runOnEventLoop(eventLoop, this::handlerCompleted);
            }
        });
        return completion;
    }

    /**
     * Runs the given task on the given event loop: inline when called on it, otherwise once the
     * event loop gets to it. A task the event loop rejects, as it shut down, runs inline.
     *
     * @param eventLoop The event loop
     * @param task      The task, which runs exactly once
     */
    static void runOnEventLoop(EventLoop eventLoop, Runnable task) {
        if (eventLoop.inEventLoop()) {
            task.run();
        } else {
            try {
                eventLoop.execute(task);
            } catch (RejectedExecutionException e) {
                // the event loop shut down, no other task of the channel runs anymore
                task.run();
            }
        }
    }

    /**
     * Releases the upgrade request once the session ended and no handler that may use it still
     * runs.
     */
    private void handlerCompleted() {
        if (runningHandlers.decrementAndGet() == 0 && removed) {
            releaseRequest.run();
        }
    }

    private ExecutionFlow<?> invokeLimited(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> handler) {
        if (maxConcurrentMessages > 0 && handler == messageHandler) {
            // the next messages wait while the most messages are handled
            handling++;
            ExecutionFlow<?> flow;
            try {
                flow = invokeHandler(boundExecutable, handler);
            } catch (RuntimeException e) {
                flow = ExecutionFlow.error(e);
            }
            ImperativeExecutionFlow<?> immediate = flow.tryComplete();
            if (immediate != null) {
                // the handler is done at once: a message is handled from channelRead0 or
                // handlePending, which handle the next ones once the frame is done with
                handlerDone();
                return immediate;
            }
            DelayedExecutionFlow<Object> handled = DelayedExecutionFlow.create();
            flow.onComplete((result, error) -> {
                // the error handler first, then the next message
                if (error != null) {
                    handled.completeExceptionally(error);
                } else {
                    handled.complete(result);
                }
                handlerDone();
            });
            return handled;
        }
        return invokeHandler(boundExecutable, handler);
    }

    /**
     * A message handler is done: the next message may be handled.
     */
    private void handlerDone() {
        if (channel.eventLoop().inEventLoop()) {
            handling--;
            handlePending();
        } else {
            channel.eventLoop().execute(() -> {
                handling--;
                handlePending();
            });
        }
    }

    /**
     * Handle the frames of a WebSocket route that waited for the handlers before them, as far as
     * the handlers allow, and read on. Called while a frame is handled, it lets that frame be done
     * with first.
     */
    private void handlePending() {
        if (dispatching) {
            recheckPending = true;
            return;
        }
        dispatching = true;
        try {
            do {
                recheckPending = false;
                handlePending0();
            } while (recheckPending);
        } finally {
            dispatching = false;
        }
    }

    private void handlePending0() {
        ChannelHandlerContext ctx = handlerContext;
        if (ctx == null) {
            // removed, or not added yet: it handles them once it is
            return;
        }
        WebSocketFrame frame;
        while (mayHandle() && (frame = pendingFrames.poll()) != null) {
            handlePending(ctx, frame);
        }
        updateDecoding();
        decodeHeld();
        HeldReads held = heldReads;
        ChannelHandlerContext trigger = decodeTrigger;
        if (held != null && trigger != null && !trigger.isRemoved() && !pendingFull() && held.release(trigger)) {
            // the bytes read while the pending frames were full: decoded like a read
            decodeHeld();
        }
        readAhead(ctx);
    }

    /**
     * @return Whether the frames that wait for the handlers fill the limit of pending frames
     */
    private boolean pendingFull() {
        return maxPendingFrames > 0 && pendingFrames.size() >= maxPendingFrames;
    }

    /**
     * The connection closes: the stream of a message stream handler receives the messages read
     * before the close, and then completes, before the close handler runs, which may wait for it;
     * the messages that wait for a handler are discarded.
     */
    private void closePending(ChannelHandlerContext ctx) {
        WebSocketFrame frame;
        while ((frame = pendingFrames.poll()) != null) {
            if (streamsMessages) {
                handlePending(ctx, frame);
            } else {
                frame.release();
            }
        }
        if (streamsMessages) {
            completeMessages();
        }
    }

    /**
     * Complete the stream of the messages of a message stream handler, once.
     */
    private void completeMessages() {
        WebSocketRouteEndpoint endpoint = routeEndpoint;
        if (endpoint != null) {
            try {
                endpoint.disconnected(serverSession);
            } catch (RuntimeException e) {
                if (LOG.isErrorEnabled()) {
                    LOG.error("Error completing the WebSocket messages of [{}]: {}", webSocketBean, e.getMessage(), e);
                }
            }
        }
    }

    private void handlePending(ChannelHandlerContext ctx, WebSocketFrame frame) {
        try {
            super.channelRead0(ctx, frame);
        } catch (Throwable e) {
            exceptionCaught(ctx, e);
        } finally {
            frame.release();
        }
    }

    /**
     * @return Whether a message of a WebSocket route can be handled: once the open handler is done
     * and while fewer than the most messages are handled
     */
    private boolean mayHandle() {
        return !opening && handling < maxConcurrentMessages;
    }

    private static boolean isData(WebSocketFrame frame) {
        return frame instanceof TextWebSocketFrame
            || frame instanceof BinaryWebSocketFrame
            || frame instanceof ContinuationWebSocketFrame;
    }

    private void readAhead(ChannelHandlerContext ctx) {
        if (!pendingFull()) {
            ctx.read();
        } else {
            HeldReads held = heldReads;
            if (held != null && held.heldBytes() < MAX_HELD_READ_BYTES) {
                // read on, undecoded, so that a client that drops the connection is noticed at
                // once rather than at the idle timeout
                ctx.read();
            }
        }
    }

    private ExecutionFlow<?> invokeHandler(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> messageHandler) {
        if (coroutineHelper != null) {
            Executable<?, ?> target = boundExecutable.getTarget();
            if (target instanceof ExecutableMethod<?, ?> executableMethod) {
                if (executableMethod.isSuspend()) {
                    try {
                        coroutineHelper.setupCoroutineContext(originatingRequest, Context.empty(), propagatedContext);

                        Object immediateReturnValue = invokeExecutable0(boundExecutable, messageHandler);

                        if (KotlinUtils.isKotlinCoroutineSuspended(immediateReturnValue)) {
                            Supplier<CompletableFuture<?>> supplier = ContinuationArgumentBinder.extractContinuationCompletableFutureSupplier(originatingRequest);
                            if (supplier == null) {
                                return ExecutionFlow.empty();
                            }
                            return CompletableFutureExecutionFlow.just(supplier.get());
                        } else {
                            return ExecutionFlow.empty();
                        }
                    } catch (Exception e) {
                        return ExecutionFlow.error(e);
                    }
                }
            }
        }
        return invokeExecutable0(boundExecutable, messageHandler);
    }

    private ExecutionFlow<?> invokeExecutable0(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> messageHandler) {
        Executor executor;
        if (routeExecutor == null) {
            executor = executorSelector.selectExecutor(messageHandler.getExecutableMethod(), threadSelection);
        } else if (streamsMessages && messageHandler == this.messageHandler) {
            // the stream receives the messages in the order they were read, and signals its
            // subscriber on the executor of the route
            executor = ImmediateExecutor.INSTANCE;
        } else {
            executor = routeExecutor;
        }
        ReturnType<?> returnType = messageHandler.getExecutableMethod().getReturnType();
        return ExecutionFlow.<Object>async(executor, () -> {
            Object result = invokeWithContext(boundExecutable, messageHandler).get();
            if (returnType.isAsync()) {
                // a stage that is not a CompletableFuture may not support toCompletableFuture
                @SuppressWarnings("unchecked")
                CompletionStage<Object> future = result instanceof CompletableFuture<?> completableFuture
                    ? (CompletionStage<Object>) completableFuture
                    : CompletionStages.from(conversionService, result).thenApply(v -> v);
                return CompletableFutureExecutionFlow.just(future);
            }
            if (returnType.isReactive() || Publishers.isConvertibleToPublisher(result)) {
                Publisher<Object> converted = Publishers.convertToPublisher(conversionService, result);
                // scalar results (Mono.just, Mono.empty, Mono.error) need no reactor context
                Publisher<Object> publisher = converted instanceof Fuseable.ScalarCallable<?>
                    ? converted
                    : Flux.from(converted).contextWrite(Context.of(ServerRequestContext.KEY, originatingRequest));
                // subscribe eagerly so that synchronous results complete inline
                return propagatedContext.propagate(
                    (Supplier<ExecutionFlow<Object>>) () -> ReactiveExecutionFlow.fromPublisherEager(publisher, PropagatedContext.getOrEmpty()));
            }
            return ExecutionFlow.just(result);
        });
    }

    private Supplier<?> invokeWithContext(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> messageHandler) {
        return () -> propagatedContext.propagate(
            (Supplier<Object>) () -> boundExecutable.invoke(messageHandler.getTarget()));
    }

    @Override
    protected void messageHandled(ChannelHandlerContext ctx, Object message) {
        ctx.executor().execute(() -> {
            try {
                nettyEmbeddedServices.getEventPublisher(WebSocketMessageProcessedEvent.class)
                        .publishEvent(new WebSocketMessageProcessedEvent<>(getSession(), message));
            } catch (Exception e) {
                if (LOG.isErrorEnabled()) {
                    LOG.error("Error publishing WebSocket message processed event: " + e.getMessage(), e);
                }
            }
        });
    }

    /**
     * @return Whether the open handler still runs, the frames wait
     */
    boolean isOpening() {
        return opening;
    }

    /**
     * @return The number of frames held while the open handler runs. Event loop only
     */
    int framesHeldWhileOpening() {
        return framesWhileOpening.size();
    }

    /**
     * @return Whether the frames can be read: the open handler completed and did not close the session
     */
    boolean readsFrames() {
        return !opening && serverSession.isOpen();
    }

    /**
     * Hold the frames of a {@code @ServerWebSocket} bean while its open handler runs, and drop
     * the frames of a session that the open handler closed.
     *
     * @param ctx The context
     * @param msg The message
     * @return Whether the message was taken care of
     */
    private boolean beanFrameRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof WebSocketFrame && !serverSession.isOpen()) {
            // the session was closed (e.g. by the open handler), no frame reaches the handlers
            return true;
        }
        if (opening && msg instanceof WebSocketFrame frame) {
            // the frames are already inflated: no held message may exceed the message limit, and
            // reading stops once the held frames add up to a message or to many frames, past
            // what the last read still brings the session is closed
            int bytes = frame.content().readableBytes();
            boolean data = frame instanceof TextWebSocketFrame || frame instanceof BinaryWebSocketFrame;
            if (data) {
                messageBytesWhileOpening = bytes;
            } else if (frame instanceof ContinuationWebSocketFrame) {
                messageBytesWhileOpening += bytes;
            }
            bytesWhileOpening += bytes;
            if (messageBytesWhileOpening > getMaxPayloadLength()
                || bytesWhileOpening > (long) getMaxPayloadLength() + MAX_HELD_READ_BYTES
                || framesWhileOpening.size() >= MAX_FRAMES_WHILE_OPENING) {
                releaseFramesWhileOpening();
                rejectTooLargeMessage(ctx);
                return true;
            }
            framesWhileOpening.add(frame.retain());
            if (frame.isFinalFragment() && (data || frame instanceof ContinuationWebSocketFrame)) {
                messageBytesWhileOpening = 0;
            }
            if (bytesWhileOpening >= getMaxPayloadLength() || framesWhileOpening.size() >= PAUSE_FRAMES_WHILE_OPENING) {
                ctx.channel().config().setAutoRead(false);
            }
            return true;
        }
        return false;
    }

    private void releaseFramesWhileOpening() {
        WebSocketFrame frame;
        while ((frame = framesWhileOpening.poll()) != null) {
            frame.release();
        }
        bytesWhileOpening = 0;
        messageBytesWhileOpening = 0;
    }

    /**
     * Handles the frames received while the open handler ran, and reads the next.
     */
    private void opened() {
        opening = false;
        bytesWhileOpening = 0;
        messageBytesWhileOpening = 0;
        ChannelHandlerContext ctx = channel.pipeline().context(this);
        WebSocketFrame frame;
        while ((frame = framesWhileOpening.poll()) != null) {
            try {
                if (ctx != null) {
                    super.channelRead0(ctx, frame);
                }
            } catch (Throwable t) {
                // not called from the inbound pipeline, so handle the error as it would
                exceptionCaught(ctx, t);
            } finally {
                frame.release();
            }
        }
        // the frames handled may have paused reading until the messages they make are handled
        if (ctx != null && serverSession.isOpen() && !isReadPaused()) {
            channel.config().setAutoRead(true);
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        handlerContext = null;
        frameDecoder = null;
        decodeTrigger = null;
        heldReads = null;
        releaseFramesWhileOpening();
        WebSocketFrame frame;
        while ((frame = pendingFrames.poll()) != null) {
            frame.release();
        }
        // e.g. the connection was lost without a close: a stream completed on the close is not again
        completeMessages();
        Channel channel = ctx.channel();
        channel.attr(NettyWebSocketSession.WEB_SOCKET_SESSION_KEY).set(null);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Removing WebSocket Server session: {}", serverSession);
        }
        Objects.requireNonNull(webSocketSessionRepository).removeChannel(channel);
        try {
            nettyEmbeddedServices.getEventPublisher(WebSocketSessionClosedEvent.class)
                    .publishEvent(new WebSocketSessionClosedEvent(serverSession));
        } catch (Exception e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error publishing WebSocket closed event: " + e.getMessage(), e);
            }
        }
        try {
            // invokes the @OnClose handler, unless the session was closed already
            super.handlerRemoved(ctx);
        } finally {
            removed = true;
            if (runningHandlers.get() == 0) {
                // the session ended and no handler runs: release the upgrade request, which runs
                // its disposal resources and publishes the request terminated event. Otherwise the
                // last handler to complete releases it
                releaseRequest.run();
            }
        }
    }


    /**
     * The handler before the frame decoder of a connection to a WebSocket route with a limit of
     * pending frames: while the pending frames are full, the connection still reads, up to
     * {@link #MAX_HELD_READ_BYTES}, so that it notices a client that drops the connection without a
     * close, and this handler holds the bytes it reads undecoded, so that the pending frames stay
     * within their limit. The held bytes go to the decoder, in order, once there is room again.
     * Event loop only.
     */
    private final class HeldReads extends ChannelInboundHandlerAdapter {
        @Nullable
        private ByteBuf held;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (held != null && !pendingFull()) {
                release(ctx);
            }
            if (msg instanceof ByteBuf bytes && (held != null || pendingFull())) {
                // one buffer that grows like the cumulation of a decoder: a client that sends
                // its bytes one at a time does not make it hold a component per byte
                held = ByteToMessageDecoder.MERGE_CUMULATOR.cumulate(ctx.alloc(), held == null ? Unpooled.EMPTY_BUFFER : held, bytes);
                return;
            }
            ctx.fireChannelRead(msg);
        }

        /**
         * @return The bytes held
         */
        int heldBytes() {
            ByteBuf buffer = held;
            return buffer == null ? 0 : buffer.readableBytes();
        }

        /**
         * Give the held bytes to the decoder.
         *
         * @param ctx The context of this handler
         * @return Whether there were bytes held
         */
        boolean release(ChannelHandlerContext ctx) {
            ByteBuf buffer = held;
            if (buffer == null) {
                return false;
            }
            held = null;
            ctx.fireChannelRead(buffer);
            return true;
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            // the connection is gone: nobody handles the frames that were not decoded
            discard();
            super.channelInactive(ctx);
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            discard();
        }

        private void discard() {
            ByteBuf buffer = held;
            if (buffer != null) {
                held = null;
                buffer.release();
            }
        }
    }
}
