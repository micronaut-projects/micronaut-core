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
package io.micronaut.http.netty.websocket;

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.buffer.netty.NettyReadBufferFactory;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.bind.ArgumentBinderRegistry;
import io.micronaut.core.bind.BoundExecutable;
import io.micronaut.core.bind.DefaultExecutableBinder;
import io.micronaut.core.bind.ExecutableBinder;
import io.micronaut.core.bind.exceptions.UnsatisfiedArgumentException;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.CompletableFutureExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.Readable;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.ContentReadable;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.codec.MediaTypeCodec;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import io.micronaut.http.reactive.execution.ReactiveExecutionFlow;
import io.micronaut.http.simple.SimpleHttpHeaders;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.MethodExecutionHandle;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketPongMessage;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.bind.WebSocketState;
import io.micronaut.websocket.bind.WebSocketStateBinderRegistry;
import io.micronaut.websocket.context.WebSocketBean;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.CompositeByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.ContinuationWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketVersion;
import io.netty.util.ReferenceCounted;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Abstract implementation that handles WebSocket frames.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
public abstract class AbstractNettyWebSocketHandler extends SimpleChannelInboundHandler<Object> {

    /**
     * The id of the handler used when adding it to the Netty pipeline.
     */
    public static final String ID = "websocket-handler";

    private static final int MAX_PENDING_FRAMES = 64;

    protected final Logger LOG = LoggerFactory.getLogger(getClass());

    protected final ArgumentBinderRegistry<WebSocketState> webSocketBinder;
    protected final Map<String, Object> uriVariables;
    protected final WebSocketBean<?> webSocketBean;
    protected final HttpRequest<?> originatingRequest;
    @Nullable
    protected final MethodExecutionHandle<?, ?> messageHandler;
    @Nullable
    protected final MethodExecutionHandle<?, ?> pongHandler;
    protected final MediaTypeCodecRegistry mediaTypeCodecRegistry;
    protected final MessageBodyHandlerRegistry messageBodyHandlerRegistry;
    protected final WebSocketVersion webSocketVersion;
    protected final String subProtocol;
    @Nullable
    protected final WebSocketSessionRepository webSocketSessionRepository;
    protected final ConversionService conversionService;
    /**
     * Whether a close frame was written, or is about to be. Set by the thread that closes the
     * session, which need not be the event loop.
     */
    private final AtomicBoolean closeInitiated = new AtomicBoolean(false);
    /**
     * Whether the session ended and the close handler was called. Only used on the event loop.
     */
    private boolean closed;
    /**
     * The fragments of the message that is being read. Only used on the event loop.
     */
    @Nullable
    private CompositeByteBuf frameBuffer;
    private final int maxPayloadLength;
    /**
     * The longest delay between two submissions of a message completion that the event loop
     * rejected.
     */
    private static final long MAX_COMPLETION_RETRY_DELAY_MILLIS = 100;
    /**
     * Data frames read while a message is being handled. They are handled in order once the
     * handler of the message completes, and reading is paused once they add up to a message.
     * Control frames are not queued. Only accessed on the event loop.
     */
    private final ArrayDeque<WebSocketFrame> pendingFrames = new ArrayDeque<>();
    private long pendingBytes;
    private boolean messageInFlight;
    private boolean drainingPendingFrames;
    private boolean readPaused;

    /**
     * Default constructor.
     *
     * @param binderRegistry             The request binder registry
     * @param mediaTypeCodecRegistry     The codec registry
     * @param messageBodyHandlerRegistry The handler registry
     * @param webSocketBean              The websocket bean
     * @param request                    The originating request
     * @param uriVariables               The URI variables
     * @param version                    The websocket version being used
     * @param subProtocol                The handler sub-protocol
     * @param webSocketSessionRepository The web socket repository if they are supported (like on the server), null otherwise
     * @param conversionService          The conversion service
     */
    protected AbstractNettyWebSocketHandler(
            RequestBinderRegistry binderRegistry,
            MediaTypeCodecRegistry mediaTypeCodecRegistry,
            MessageBodyHandlerRegistry messageBodyHandlerRegistry,
            WebSocketBean<?> webSocketBean,
            HttpRequest<?> request,
            Map<String, Object> uriVariables,
            WebSocketVersion version,
            String subProtocol,
            @Nullable
            WebSocketSessionRepository webSocketSessionRepository,
            ConversionService conversionService) {
        this.subProtocol = subProtocol;
        this.webSocketSessionRepository = webSocketSessionRepository;
        this.webSocketBinder = new WebSocketStateBinderRegistry(binderRegistry, conversionService);
        this.uriVariables = uriVariables;
        this.webSocketBean = webSocketBean;
        this.originatingRequest = request;
        this.messageHandler = webSocketBean.messageMethod().orElse(null);
        this.pongHandler = webSocketBean.pongMethod().orElse(null);
        this.maxPayloadLength = messageHandler == null ? 65536 : messageHandler.intValue(OnMessage.class, "maxPayloadLength").orElse(65536);
        this.mediaTypeCodecRegistry = mediaTypeCodecRegistry;
        this.webSocketVersion = version;
        this.conversionService = conversionService;
        this.messageBodyHandlerRegistry = messageBodyHandlerRegistry;
    }

    /**
     * Calls the open method of the websocket bean.
     *
     * @param ctx The handler context
     * @return Publisher for any errors, or the result of the open method
     */
    protected ExecutionFlow<?> callOpenMethod(ChannelHandlerContext ctx) {
        WebSocketSession session = getSession();

        Optional<? extends MethodExecutionHandle<?, ?>> executionHandle = webSocketBean.openMethod();
        if (executionHandle.isPresent()) {
            MethodExecutionHandle<?, ?> openMethod = executionHandle.get();

            BoundExecutable<?, ?> boundExecutable;
            try {
                boundExecutable = bindMethod(originatingRequest, webSocketBinder, openMethod, Collections.emptyList());
            } catch (Throwable e) {
                if (session.isOpen()) {
                    session.close(CloseReason.INTERNAL_ERROR);
                }
                return ExecutionFlow.error(e);
            }

            try {
                return invokeExecutable(boundExecutable, openMethod)
                    .onErrorResume(t -> {
                        if (session.isOpen()) {
                            session.close(CloseReason.INTERNAL_ERROR);
                        }
                        return ExecutionFlow.error(t);
                    });
            } catch (Throwable e) {
                // since we failed to call onOpen, we should always close here
                if (session.isOpen()) {
                    session.close(CloseReason.INTERNAL_ERROR);
                }
                return ExecutionFlow.error(e);
            }
        } else {
            return ExecutionFlow.empty();
        }
    }

    /**
     * @return The body argument for the message handler
     */
    public abstract Argument<?> getBodyArgument();

    /**
     * @return The pong argument for the pong handler
     */
    public abstract Argument<?> getPongArgument();

    /**
     * @return The session
     */
    public abstract NettyWebSocketSession getSession();

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (!ctx.executor().inEventLoop()) {
            ctx.executor().execute(() -> handleException(ctx, cause));
            return;
        }
        handleException(ctx, cause);
    }

    private void handleException(ChannelHandlerContext ctx, Throwable cause) {
        releaseFrameBuffer();
        forwardErrorToUser(ctx, e -> handleUnexpected(ctx, e), cause);
    }

    /**
     * Handle the failure of a handler, e.g. of the stage a message handler returned. Unlike
     * {@link #exceptionCaught}, the fragments of the message being read are kept: the failure may
     * come at any time, also in the middle of the next message.
     *
     * @param ctx   The context
     * @param cause The failure
     * @since 5.3.0
     */
    protected final void handlerFailed(ChannelHandlerContext ctx, Throwable cause) {
        if (!ctx.executor().inEventLoop()) {
            ctx.executor().execute(() -> forwardErrorToUser(ctx, e -> handleUnexpected(ctx, e), cause));
            return;
        }
        forwardErrorToUser(ctx, e -> handleUnexpected(ctx, e), cause);
    }

    protected final void forwardErrorToUser(ChannelHandlerContext ctx, Consumer<Throwable> fallback, Throwable cause) {
        Optional<? extends MethodExecutionHandle<?, ?>> opt = webSocketBean.errorMethod();

        if (opt.isPresent()) {
            MethodExecutionHandle<?, ?> errorMethod = opt.get();
            try {
                BoundExecutable boundExecutable = bindMethod(
                        originatingRequest,
                        webSocketBinder,
                        errorMethod,
                        Collections.singletonList(cause)
                );

                Object target = errorMethod.getTarget();
                ExecutionFlow<?> result;
                try {
                    result = invokeExecutable(boundExecutable, errorMethod);
                } catch (Exception e) {

                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error invoking to @OnError handler {}.{}: {}", target.getClass().getSimpleName(), errorMethod.getExecutableMethod(), e.getMessage(), e);
                    }
                    fallback.accept(e);
                    return;
                }
                result.onComplete((v, e) -> {
                    if (e != null) {
                        if (LOG.isErrorEnabled()) {
                            LOG.error("Error subscribing to @OnError handler {}.{}: {}", target.getClass().getSimpleName(), errorMethod.getExecutableMethod(), e.getMessage(), e);
                        }
                        fallback.accept(cause);
                    }
                });
            } catch (UnsatisfiedArgumentException e) {
                fallback.accept(cause);
            }

        } else {
            fallback.accept(cause);
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        // don't write this close reason, only call the @OnClose handler.
        // ABNORMAL_CLOSURE isn't allowed on the wire anyway
        handleCloseReason(ctx, CloseReason.ABNORMAL_CLOSURE, false);
    }

    /**
     * Subclasses should implement to create the actual {@link NettyWebSocketSession}.
     *
     * @param ctx The context
     * @return The session
     */
    protected abstract NettyWebSocketSession createWebSocketSession(ChannelHandlerContext ctx);

    /**
     * Invokes the given executable.
     *
     * @param boundExecutable The bound executable
     * @param messageHandler  The message handler
     * @return The result
     */
    protected ExecutionFlow<?> invokeExecutable(BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> messageHandler) {
        Object result;
        try {
            result = boundExecutable.invoke(messageHandler.getTarget());
        } catch (Exception e) {
            return ExecutionFlow.error(e);
        }
        if (result instanceof CompletionStage<?> stage && awaitsCompletionStages()) {
            if (webSocketBean.closeMethod().orElse(null) == messageHandler || webSocketBean.errorMethod().orElse(null) == messageHandler) {
                // the close does not wait for the stage of a close or error handler
                stage.whenComplete((ignored, error) -> {
                    if (error != null && LOG.isErrorEnabled()) {
                        LOG.error("Error of the stage of the handler {} of WebSocket bean [{}]: {}", messageHandler.getExecutableMethod(), webSocketBean.getTarget(), error.getMessage(), error);
                    }
                });
                return ExecutionFlow.just(stage);
            }
            // the handler is done once its stage completes, as for a publisher
            return CompletableFutureExecutionFlow.just(stage);
        }
        if (Publishers.isConvertibleToPublisher(result)) {
            return ReactiveExecutionFlow.fromPublisherEager(Publishers.convertToPublisher(conversionService, result), PropagatedContext.getOrEmpty());
        } else {
            return ExecutionFlow.just(result);
        }
    }

    /**
     * Whether the {@link CompletionStage} a handler returns is awaited like a publisher: the open
     * or message handler is done, and fails, with its stage. Otherwise the stage is a value of the
     * handler, as before 5.3.
     *
     * @return Whether the stages of the handlers are awaited. {@code false} by default
     * @since 5.3.0
     */
    protected boolean awaitsCompletionStages() {
        return false;
    }

    /**
     * @return The largest message payload the message handler accepts
     */
    protected final int getMaxPayloadLength() {
        return maxPayloadLength;
    }

    /**
     * @return Whether reading is paused until the frames kept while a message is handled are handled
     */
    protected final boolean isReadPaused() {
        return readPaused;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof WebSocketFrame frame) {
            if (holdsFramesWhileMessageHandled() && (messageInFlight || !pendingFrames.isEmpty()) && isDataFrame(frame)) {
                // a message is being handled: keep the frame until it completes, and stop reading
                // once the kept frames add up to a message
                pendingFrames.add(frame.retain());
                pendingBytes += frame.content().readableBytes();
                if (!readPaused && (pendingBytes >= maxPayloadLength || pendingFrames.size() >= MAX_PENDING_FRAMES)) {
                    readPaused = true;
                    ctx.channel().config().setAutoRead(false);
                }
            } else {
                handleWebSocketFrame(ctx, frame);
            }
        } else {
            ctx.fireChannelRead(msg);
        }
    }

    /**
     * Whether the data frames read while a message is being handled wait until it completes. A
     * subclass that controls how many messages are handled at the same time itself returns
     * {@code false}.
     *
     * @return {@code true} to handle the messages one after the other
     */
    protected boolean holdsFramesWhileMessageHandled() {
        return true;
    }

    private static boolean isDataFrame(WebSocketFrame frame) {
        return frame instanceof TextWebSocketFrame || frame instanceof BinaryWebSocketFrame || frame instanceof ContinuationWebSocketFrame;
    }

    /**
     * Handles WebSocket frame request.
     *
     * @param ctx The context
     * @param msg The frame
     */
    protected void handleWebSocketFrame(ChannelHandlerContext ctx, WebSocketFrame msg) {
        if (closeInitiated.get()) {
            return;
        }
        if (msg instanceof TextWebSocketFrame || msg instanceof BinaryWebSocketFrame || msg instanceof ContinuationWebSocketFrame) {

            if (messageHandler == null) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("WebSocket bean [{}] received message, but defined no @OnMessage handler. Dropping frame...", webSocketBean.getTarget());
                }
                writeCloseFrameAndTerminate(
                        ctx,
                        CloseReason.UNSUPPORTED_DATA
                );
            } else {
                Argument<?> bodyArgument = this.getBodyArgument();
                Object data;
                ByteBuf content = null;

                ReferenceCounted readerOwned = null;
                // a WebSocketFrame argument is handed over to the handler, which releases it or
                // sends it on; it is only released here when the handler is never invoked
                ReferenceCounted handedOver = null;

                if (WebSocketFrame.class.isAssignableFrom(bodyArgument.getType())) {
                    if (msg.content().readableBytes() > maxPayloadLength) {
                        rejectTooLargeMessage(ctx);
                        return;
                    }
                    data = msg.retain();
                    handedOver = msg;
                } else {
                    CompositeByteBuf buffered = frameBuffer;
                    int bufferedLength = buffered == null ? 0 : buffered.readableBytes();
                    if ((long) bufferedLength + msg.content().readableBytes() > maxPayloadLength) {
                        rejectTooLargeMessage(ctx);
                        return;
                    }
                    ByteBuf msgContent = msg.content().retain();
                    if (!msg.isFinalFragment()) {
                        if (buffered == null) {
                            buffered = ctx.alloc().compositeBuffer();
                            frameBuffer = buffered;
                        }
                        buffered.addComponent(true, msgContent);
                        return;
                    }

                    CompositeByteBuf buffer = buffered;
                    frameBuffer = null;
                    if (buffer == null) {
                        content = msgContent;
                    } else {
                        buffer.addComponent(true, msgContent);
                        content = buffer;
                    }

                    boolean converted = false;
                    try {
                        if (bodyArgument.getType() == Readable.class) {
                            // the message itself, not the resource that its text names
                            data = ContentReadable.of(ByteBufUtil.getBytes(content), StandardCharsets.UTF_8, bodyArgument.getName());
                        } else {
                            data = conversionService.convert(content, ByteBuf.class, bodyArgument).orElse(null);
                        }
                        converted = true;
                    } finally {
                        if (!converted) {
                            content.release();
                        }
                    }
                    if (data != null) {
                        if (sharesPayload(data)) {
                            // the converted value shares the payload (e.g. a ByteBuffer), which an
                            // asynchronous handler reads after this method returns: release it once
                            // the handler completes
                            readerOwned = content;
                        } else {
                            content.release();
                        }
                        content = null;
                    }
                }

                if (data == null && content != null) {
                    // the complete payload: a single frame or the assembled fragments. The read
                    // buffer releases it on every path, unless a reader takes it over
                    try (ReadBuffer payload = NettyReadBufferFactory.of(ctx.alloc()).adapt(content)) {
                        MediaType mediaType;
                        try {
                            mediaType = messageHandler.stringValue(Consumes.class).map(MediaType::of).orElse(MediaType.APPLICATION_JSON_TYPE);
                        } catch (IllegalArgumentException e) {
                            exceptionCaught(ctx, e);
                            return;
                        }
                        MediaTypeCodec codec = mediaTypeCodecRegistry.findCodec(mediaType).orElse(null);
                        if (codec != null) {
                            try (InputStream in = payload.duplicate().toInputStream()) {
                                data = codec.decode(bodyArgument, in);
                            } catch (CodecException e) {
                                messageProcessingException(ctx, e);
                                return;
                            } catch (IOException e) {
                                // closing a buffer stream does not fail
                                throw new CodecException("Failed to close the message stream", e);
                            }
                        }
                        MessageBodyReader<?> reader = data == null ? messageBodyHandlerRegistry.findReader(bodyArgument, mediaType).orElse(null) : null;
                        if (reader != null) {
                            // consumes the read buffer, the reader owns the bytes from here on
                            ByteBuf bytes = NettyReadBufferFactory.toByteBuf(payload);
                            ByteBuffer<ByteBuf> byteBuffer = NettyByteBufferFactory.DEFAULT.wrap(bytes);
                            try {
                                data = reader.read((Argument) bodyArgument, mediaType, new SimpleHttpHeaders(), byteBuffer);
                                // a reader can hand over the payload itself (e.g. a ByteBuf body), release it
                                // once the handler completes
                                readerOwned = data instanceof ReferenceCounted rc ? rc : null;
                            } catch (Throwable t) {
                                // readers only release the buffer when they succeed
                                if (bytes.refCnt() > 0) {
                                    bytes.release();
                                }
                                throw t;
                            }
                        }
                    }
                }

                if (data != null) {

                    NettyWebSocketSession currentSession = getSession();
                    ExecutableBinder<WebSocketState> executableBinder = new DefaultExecutableBinder<>(
                            Collections.singletonMap(bodyArgument, data)
                    );

                    MessagePayload payload = new MessagePayload(ctx, data, readerOwned);
                    try {
                        BoundExecutable boundExecutable = executableBinder.bind(
                                messageHandler.getExecutableMethod(),
                                webSocketBinder,
                                new WebSocketState(currentSession, originatingRequest)
                        );

                        messageInFlight = true;
                        ExecutionFlow<?> flow = invokeExecutable(boundExecutable, messageHandler);
                        // the handler received the frame and owns it from here on
                        handedOver = null;
                        flow.onComplete(payload);
                    } catch (Throwable e) {
                        payload.release();
                        if (handedOver != null) {
                            handedOver.release();
                        }
                        if (!payload.isCompletionQueued()) {
                            // else the queued completion advances the frames: a handler started
                            // before it runs must not have its flag cleared by it
                            messageInFlight = false;
                        }
                        messageProcessingException(ctx, e);
                    }

                } else {
                    writeCloseFrameAndTerminate(
                            ctx,
                            CloseReason.UNSUPPORTED_DATA.getCode(),
                            CloseReason.UNSUPPORTED_DATA.getReason() + ": " + "Received data cannot be data to target type: " + bodyArgument
                    );
                }
            }
        } else if (msg instanceof PingWebSocketFrame pingWebSocketFrame) {
            // respond with pong, unless the peer does not read what was already written
            if (ctx.channel().isWritable()) {
                ctx.writeAndFlush(new PongWebSocketFrame(pingWebSocketFrame.content().retain()));
            }

        } else if (msg instanceof PongWebSocketFrame) {
            if (pongHandler != null) {
                ByteBuf content = msg.content();
                WebSocketPongMessage message = new WebSocketPongMessage(NettyByteBufferFactory.DEFAULT.wrap(content));

                NettyWebSocketSession currentSession = getSession();
                ExecutableBinder<WebSocketState> executableBinder = new DefaultExecutableBinder<>(
                        Collections.singletonMap(getPongArgument(), message)
                );

                try {
                    BoundExecutable boundExecutable = executableBinder.bind(
                            pongHandler.getExecutableMethod(),
                            webSocketBinder,
                            new WebSocketState(currentSession, originatingRequest)
                    );

                    // delay the buffer release until the publisher has completed
                    ExecutionFlow<?> flow = invokeRetaining(boundExecutable, pongHandler, content);
                    flow.onComplete((v, t) -> {
                        if (t != null) {
                            if (LOG.isErrorEnabled()) {
                                LOG.error("Error Processing WebSocket Pong Message [{}]: {}", webSocketBean, t.getMessage(), t);
                            }
                            handlerFailed(ctx, t);
                        }
                        content.release();
                    });
                } catch (Throwable e) {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error Processing WebSocket Message [{}]: {}", webSocketBean, e.getMessage(), e);
                    }
                    handlerFailed(ctx, e);
                }
            }
        } else if (msg instanceof CloseWebSocketFrame cwsf) {
            handleCloseFrame(ctx, cwsf);
        } else {
            writeCloseFrameAndTerminate(
                    ctx,
                    CloseReason.UNSUPPORTED_DATA
            );
        }
    }

    /**
     * Whether a value converted from a payload may share its memory, so that the payload must stay
     * readable while the handler of the message runs.
     *
     * @param value The converted value
     * @return {@code true} if the value may share the payload
     */
    private static boolean sharesPayload(Object value) {
        return value instanceof java.nio.ByteBuffer
            || value instanceof ReferenceCounted
            || value instanceof io.micronaut.core.io.buffer.ByteBuffer<?>;
    }

    private void messageProcessingException(ChannelHandlerContext ctx, Throwable e) {
        if (LOG.isErrorEnabled()) {
            LOG.error("Error Processing WebSocket Message [{}]: {}", webSocketBean, e.getMessage(), e);
        }
        // the message was read: the fragments of the next one, if any, are kept
        handlerFailed(ctx, e);
    }

    /**
     * Method called once a message has been handled by the handler.
     *
     * @param ctx     The channel handler context
     * @param message The message that was handled
     */
    protected void messageHandled(ChannelHandlerContext ctx, Object message) {
        // no-op
    }

    /**
     * Writes the give close reason and terminates the session.
     * @param ctx The context
     * @param closeReason The reason
     */
    protected void writeCloseFrameAndTerminate(ChannelHandlerContext ctx, CloseReason closeReason) {
        final int code = closeReason.getCode();
        final String reason = closeReason.getReason();
        writeCloseFrameAndTerminate(ctx, code, reason);
    }

    /**
     * Used to close the session with a given reason.
     * @param ctx The context
     * @param cr The reason
     * @param writeCloseReason Whether to allow writing the close reason to the remote
     */
    protected void handleCloseReason(ChannelHandlerContext ctx, CloseReason cr, boolean writeCloseReason) {
        if (writeCloseReason) {
            // echo the close frame first. Once it is written, this method is called again to
            // invoke the @OnClose handler, and the connection is closed
            writeCloseFrameAndTerminate(ctx, cr);
            return;
        }
        releaseBuffers();
        if (!closed) {
            closed = true;
            if (LOG.isDebugEnabled()) {
                LOG.debug("Closing WebSocket session {} with reason {}", getSession(), cr);
            }
            Optional<? extends MethodExecutionHandle<?, ?>> opt = webSocketBean.closeMethod();
            if (opt.isPresent()) {
                MethodExecutionHandle<?, ?> methodExecutionHandle = opt.get();
                Object target = methodExecutionHandle.getTarget();
                try {

                    BoundExecutable boundExecutable = bindMethod(
                            originatingRequest,
                            webSocketBinder,
                            methodExecutionHandle,
                            Collections.singletonList(cr)
                    );

                    invokeOnCloseAndClose(ctx, target, boundExecutable, methodExecutionHandle);
                } catch (Throwable e) {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("Error invoking @OnClose handler for WebSocket bean [{}]: {}", target, e.getMessage(), e);
                    }
                    // the close handler could not be bound: the close frame was already written,
                    // the connection is still closed
                    ctx.close();
                }
            }
        }
    }

    /**
     * Invoke a handler that reads the given buffer until its flow completes.
     *
     * @param boundExecutable The bound handler
     * @param method The handler method
     * @param content The buffer, retained here and released if the invocation fails, e.g. when
     *                the executor of the handler rejects it; the caller releases it once the
     *                returned flow completes
     * @return The flow of the handler
     */
    private ExecutionFlow<?> invokeRetaining(BoundExecutable<?, ?> boundExecutable, MethodExecutionHandle<?, ?> method, ByteBuf content) {
        content.retain();
        boolean invoked = false;
        try {
            ExecutionFlow<?> flow = invokeExecutable(boundExecutable, method);
            invoked = true;
            return flow;
        } finally {
            if (!invoked) {
                content.release();
            }
        }
    }

    private void handleCloseFrame(ChannelHandlerContext ctx, CloseWebSocketFrame cwsf) {
        CloseReason cr = new CloseReason(cwsf.statusCode(), cwsf.reasonText());
        getSession().markCloseReceived();
        handleCloseReason(ctx, cr, true);
    }

    /**
     * Invoke the @OnClose handler. The connection is usually already closed or closing at this
     * point (see {@link #writeCloseFrameAndTerminate(ChannelHandlerContext, int, String)}), the
     * {@code ctx.close()} calls are a safety net for other callers of {@link #handleCloseReason}.
     */
    private void invokeOnCloseAndClose(ChannelHandlerContext ctx, Object target, BoundExecutable boundExecutable, MethodExecutionHandle<?, ?> methodExecutionHandle) {
        ExecutionFlow<?> result;
        try {
            result = invokeExecutable(boundExecutable, methodExecutionHandle);
        } catch (Throwable e) {
            // reported and closed like a failed handler
            result = ExecutionFlow.error(e);
        }

        result.onComplete((v, t) -> {
            if (t != null && LOG.isErrorEnabled()) {
                LOG.error("Error subscribing to @OnClose handler for WebSocket bean [{}]: {}", target, t.getMessage(), t);
            }
            ctx.close();
        });
    }

    private BoundExecutable bindMethod(HttpRequest<?> request, ArgumentBinderRegistry<WebSocketState> binderRegistry, MethodExecutionHandle<?, ?> openMethod, List<?> parameters) {
        ExecutableMethod<?, ?> executable = openMethod.getExecutableMethod();
        Map<Argument<?>, Object> preBound = prepareBoundVariables(executable, parameters);
        ExecutableBinder<WebSocketState> executableBinder = new DefaultExecutableBinder<>(
                preBound
        );
        return executableBinder.bind(executable, binderRegistry, new WebSocketState(getSession(), request));
    }

    private Map<Argument<?>, Object> prepareBoundVariables(ExecutableMethod<?, ?> executable, List<?> parameters) {
        Map<Argument<?>, Object> preBound = CollectionUtils.newHashMap(executable.getArguments().length);
        for (Argument argument : executable.getArguments()) {
            Class<?> type = argument.getType();
            for (Object object : parameters) {
                if (type.isInstance(object)) {
                    preBound.put(argument, object);
                    break;
                }
            }
        }
        return preBound;
    }

    private void handleUnexpected(ChannelHandlerContext ctx, Throwable cause) {
        if (cause instanceof IOException) {
            String msg = cause.getMessage();
            if (msg != null && msg.contains("Connection reset")) {
                // ignore client connection drops
                return;
            }
        }

        if (LOG.isErrorEnabled()) {
            LOG.error("Unexpected Exception in WebSocket [{}]: {}", webSocketBean.getTarget(), cause.getMessage(), cause);
        }
        writeCloseFrameAndTerminate(ctx, CloseReason.INTERNAL_ERROR);
    }

    private void writeCloseFrameAndTerminate(ChannelHandlerContext ctx, int code, String reason) {
        if (!ctx.channel().isOpen() || closeInitiated.get()) {
            // the connection is already gone, or a close frame was already sent and the
            // connection is being closed
            return;
        }
        // build the frame before changing any state, so that an invalid code fails early.
        // A close frame received without a status code is echoed without one.
        CloseWebSocketFrame closeFrame = code == -1 ? new CloseWebSocketFrame() : new CloseWebSocketFrame(code, reason);
        if (!closeInitiated.compareAndSet(false, true)) {
            closeFrame.release();
            return;
        }
        // no data frames may be sent after the close frame. The session may not exist yet on the
        // client if the handshake has not completed
        NettyWebSocketSession session = ctx.channel().attr(NettyWebSocketSession.WEB_SOCKET_SESSION_KEY).get();
        if (session != null) {
            session.markClosing();
            if (!session.markCloseSent()) {
                // a close frame is sent once (RFC 6455, 5.5.1): one was sent already, only the
                // connection is closed
                closeFrame.release();
                ctx.channel().close();
                return;
            }
        }
        CloseReason closeReason = new CloseReason(code, reason);
        if (ctx.executor().inEventLoop()) {
            sendCloseFrameAndClose(ctx, closeFrame, closeReason);
        } else {
            try {
                ctx.executor().execute(() -> sendCloseFrameAndClose(ctx, closeFrame, closeReason));
            } catch (RejectedExecutionException e) {
                closeFrame.release();
                ctx.channel().close();
            }
        }
    }

    private void sendCloseFrameAndClose(ChannelHandlerContext ctx, CloseWebSocketFrame closeFrame, CloseReason closeReason) {
        releaseBuffers();
        // RFC 6455 section 7.1.1: close the connection once the close frame is sent, whether or not
        // there is an @OnClose handler. Force the close if the peer does not read the close frame
        // in time.
        ChannelFuture writeFuture = ctx.channel().writeAndFlush(closeFrame);
        writeFuture.addListener(future -> {
            if (!future.isSuccess() && LOG.isDebugEnabled()) {
                LOG.debug("Failed to write the close frame of WebSocket channel {}: {}", ctx.channel(), future.cause().getMessage(), future.cause());
            }
        });
        if (writeFuture.isDone()) {
            // don't run @OnClose re-entrantly inside the caller (e.g. WebSocketSession.close())
            try {
                ctx.executor().execute(() -> closeFrameWritten(ctx, closeReason, null));
            } catch (RejectedExecutionException e) {
                closeFrameWritten(ctx, closeReason, null);
            }
        } else {
            ScheduledFuture<?> closeTimeout = ctx.executor().schedule(() -> {
                ctx.close();
            }, 1, TimeUnit.SECONDS);
            writeFuture.addListener(future -> closeFrameWritten(ctx, closeReason, closeTimeout));
        }
    }

    private void closeFrameWritten(ChannelHandlerContext ctx, CloseReason closeReason, @Nullable ScheduledFuture<?> closeTimeout) {
        if (closeTimeout != null) {
            closeTimeout.cancel(false);
        }
        try {
            handleCloseReason(ctx, closeReason, false);
        } finally {
            ctx.channel().close();
        }
    }

    /**
     * Closes the session with {@link CloseReason#MESSAGE_TO_BIG}.
     *
     * @param ctx The context
     */
    protected final void rejectTooLargeMessage(ChannelHandlerContext ctx) {
        ctx.channel().config().setAutoRead(false);
        writeCloseFrameAndTerminate(ctx, CloseReason.MESSAGE_TO_BIG);
    }

    private void releaseFrameBuffer() {
        CompositeByteBuf buffer = frameBuffer;
        frameBuffer = null;
        if (buffer != null) {
            buffer.release();
        }
    }

    /**
     * Releases the partial message and the queued frames, once the session ends.
     */
    private void releaseBuffers() {
        releaseFrameBuffer();
        if (!drainingPendingFrames) {
            WebSocketFrame frame;
            while ((frame = pendingFrames.poll()) != null) {
                frame.release();
            }
            pendingBytes = 0;
        }
    }

    /**
     * The payload of a message that is being handled, and the completion of its handler. The
     * reference the reader handed over is released once: the handler may complete on another
     * thread, and a completion that fails is also cleaned up by the caller that registered it.
     */
    private final class MessagePayload extends AtomicReference<@Nullable ReferenceCounted> implements BiConsumer<Object, Throwable>, Runnable {
        private final transient ChannelHandlerContext ctx;
        private final transient Object data;
        /**
         * Whether the completion that advances the held frames was queued. Read on the event
         * loop after a synchronous completion only.
         */
        private transient boolean completionQueued;

        MessagePayload(ChannelHandlerContext ctx, Object data, @Nullable ReferenceCounted owned) {
            super(owned);
            this.ctx = ctx;
            this.data = data;
        }

        void release() {
            ReferenceCounted owned = getAndSet(null);
            // the contract of a ByteBuf or ByteBuffer argument: the framework holds one reference
            // and releases it exactly once, here, when the handler completes. A handler that
            // sends the payload on or keeps it must retain() it, as a write consumes a reference.
            // The count is not inspected: it says nothing about who holds the references
            if (owned != null) {
                owned.release();
            }
        }

        boolean isCompletionQueued() {
            return completionQueued;
        }

        @SuppressWarnings("resource") // the event loop belongs to the connection, it is not closed here
        private void completeOnEventLoop() {
            completionQueued = true;
            try {
                ctx.executor().execute(this);
            } catch (RejectedExecutionException ignored) {
                // the event loop is shutting down, or its task queue is full. The held frames and
                // the read state belong to it: off the loop only the payload is released here, and
                // the completion is submitted again once the queue has room, as the frames held
                // for this message would otherwise wait forever
                if (ctx.executor().inEventLoop()) {
                    run();
                } else {
                    release();
                    retryOnEventLoop(1);
                }
            }
        }

        /**
         * Submit the completion to the event loop again after the given delay, backing off while
         * its task queue stays full. A loop that shuts down releases the held frames with the
         * channel.
         *
         * @param delayMillis The delay
         */
        @SuppressWarnings("resource") // the event loop belongs to the connection, it is not closed here
        private void retryOnEventLoop(long delayMillis) {
            EventExecutor loop = ctx.executor();
            if (loop.isShuttingDown()) {
                return;
            }
            GlobalEventExecutor.INSTANCE.schedule(() -> {
                try {
                    loop.execute(this);
                } catch (RejectedExecutionException ignored) {
                    retryOnEventLoop(Math.min(delayMillis * 2, MAX_COMPLETION_RETRY_DELAY_MILLIS));
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        }

        /**
         * Called on the event loop once the handler of a message completes. Handles the frames read
         * meanwhile, until the next message is in flight, and resumes reading once all are handled.
         */
        private void messageCompleted(ChannelHandlerContext ctx) {
            messageInFlight = false;
            if (drainingPendingFrames) {
                return;
            }
            drainingPendingFrames = true;
            try {
                WebSocketFrame frame;
                while (!messageInFlight && (frame = pendingFrames.poll()) != null) {
                    pendingBytes -= frame.content().readableBytes();
                    try {
                        handleWebSocketFrame(ctx, frame);
                    } catch (Throwable t) {
                        // not called from the inbound pipeline, so handle the error as it would
                        exceptionCaught(ctx, t);
                    } finally {
                        frame.release();
                    }
                }
            } finally {
                drainingPendingFrames = false;
            }
            if (readPaused && !messageInFlight && pendingFrames.isEmpty() && !closeInitiated.get()) {
                readPaused = false;
                ctx.channel().config().setAutoRead(true);
            }
        }

        @Override
        public void accept(@Nullable Object value, @Nullable Throwable error) {
            try {
                if (error == null) {
                    messageHandled(ctx, data);
                } else {
                    messageProcessingException(ctx, error);
                }
            } finally {
                // queued after the tasks messageHandled may have scheduled, so that they still
                // see the payload
                completeOnEventLoop();
            }
        }

        @Override
        public void run() {
            try {
                release();
            } finally {
                // a failed release must not leave reading paused
                messageCompleted(ctx);
            }
        }
    }
}
