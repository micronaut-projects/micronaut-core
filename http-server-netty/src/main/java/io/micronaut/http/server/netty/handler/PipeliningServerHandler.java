/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.http.server.netty.handler;

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.netty.body.StreamingNettyByteBody;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.netty.stream.StreamedHttpResponse;
import io.micronaut.http.server.body.FileByteBody;
import io.micronaut.http.server.netty.HttpCompressionStrategy;
import io.micronaut.http.server.netty.NettyHttpServer;
import io.micronaut.http.server.netty.ServerIdleStateHandler;
import io.micronaut.http.server.netty.handler.accesslog.HttpAccessLogHandler;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultFileRegion;
import io.netty.channel.EventLoop;
import io.netty.channel.FileRegion;
import io.netty.channel.socket.DuplexChannel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.compression.DecompressionException;
import io.micronaut.http.netty.compression.NettyZlibCodecFactory;
import io.micronaut.http.netty.compression.DefaultNettyZlibCodecFactory;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.EmptyHttpHeaders;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseEncoder;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.flush.FlushConsolidationHandler;
import io.netty.handler.logging.LoggingHandler;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.stream.ChunkedWriteHandler;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.traffic.ChannelTrafficShapingHandler;
import io.netty.handler.traffic.GlobalChannelTrafficShapingHandler;
import io.netty.handler.traffic.GlobalTrafficShapingHandler;
import io.netty.util.Attribute;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Netty handler that handles incoming {@link HttpRequest}s and forwards them to a
 * {@link RequestHandler}.
 *
 * @author Jonas Konrad
 * @since 4.0.0
 */
@Internal
public final class PipeliningServerHandler extends ChannelInboundHandlerAdapter implements GracefulShutdownCapable {
    /**
     * Maximum number of components of the composite a buffered request body is assembled from.
     * The allocator default of 16 would consolidate (copy) the body as soon as it arrived in more
     * than 16 pieces; see {@link #composeBody}.
     */
    static final int MAX_COMPOSITE_COMPONENTS = 4096;

    private static final Logger LOG = LoggerFactory.getLogger(PipeliningServerHandler.class);
    private static final String DECOMPRESSOR_HANDLER = "decompressor";
    /**
     * How long the connection waits for more of the rest of a request body after a response
     * that closes the connection, see {@link #closeAfterResponse()}. Each read restarts the
     * wait, so a client that is still sending the body is not reset.
     */
    private static final long LINGER_IDLE_MILLIS = 5_000;
    /**
     * How long the rest of a request body is read at most after a response that closes the
     * connection, see {@link #closeAfterResponse()}.
     */
    private static final long LINGER_MAX_MILLIS = 20_000;
    /**
     * How much of the rest of a request body is read after a response that closes the
     * connection, see {@link #closeAfterResponse()}.
     */
    private static final long LINGER_MAX_BYTES = 2L * 1024 * 1024;

    /**
     * The outbound handlers known to pass a {@link FileRegion} on as it is, see
     * {@link #canSendFileRegion()}.
     */
    private static final Set<Class<?>> FILE_REGION_HANDLERS = Set.of(
        HttpServerCodec.class,
        HttpResponseEncoder.class,
        ServerIdleStateHandler.class,
        IdleStateHandler.class,
        LoggingHandler.class,
        ChannelTrafficShapingHandler.class,
        GlobalTrafficShapingHandler.class,
        GlobalChannelTrafficShapingHandler.class,
        FlowControlHandler.class,
        ChunkedWriteHandler.class,
        FlushConsolidationHandler.class,
        HttpAccessLogHandler.class
    );

    private final RequestHandler requestHandler;
    private final boolean quic;

    // these three handlers can be reused and are cached here
    private final DroppingInboundHandler droppingInboundHandler = new DroppingInboundHandler();
    /**
     * The state after a request that has no body, while its empty end marker is still to be
     * read. Nothing but that marker can follow, so it is not a reason to read on after a
     * response that closes the connection, see {@link #closeAfterResponse()}.
     */
    private final DroppingInboundHandler noBodyInboundHandler = new DroppingInboundHandler();
    private final InboundHandler baseInboundHandler = new MessageInboundHandler();
    private final OptimisticBufferingInboundHandler optimisticBufferingInboundHandler = new OptimisticBufferingInboundHandler();

    @Nullable
    private Compressor compressor;
    private BodySizeLimits bodySizeLimits = BodySizeLimits.UNLIMITED;
    private boolean requestDecompressionEnabled = true;
    private boolean http10KeepAlive;
    private boolean zeroCopyFileResponses;
    private boolean rejectUnsupportedHttpVersions;

    /**
     * Current handler for inbound messages.
     */
    private InboundHandler inboundHandler = baseInboundHandler;

    /**
     * Queue of outbound messages that can't be written yet.
     */
    private final Deque<OutboundAccessImpl> outboundQueue = new ArrayDeque<>(1);
    /**
     * Current outbound message, or {@code null} if no outbound message is waiting.
     */
    @Nullable
    private OutboundHandler outboundHandler = null;

    /**
     * The connection, set in {@link #handlerAdded}. The objects of a request take it as a final
     * field instead of reading this one.
     */
    @Nullable
    private ConnectionContext connection;
    @Nullable
    private NettyByteBodyFactory byteBodyFactory;
    /**
     * {@code true} iff we are in a read operation, before {@link #channelReadComplete}.
     */
    private boolean reading = false;
    /**
     * {@code true} iff {@code ctx.read()} has been called already.
     */
    private boolean readCalled = false;
    /**
     * {@code true} iff this handler has been removed.
     */
    private boolean removed = false;
    /**
     * {@code true} iff we should flush on {@link #channelReadComplete}.
     */
    private boolean flushPending = false;
    /**
     * {@code true} inside {@link #writeSome()} to avoid reentrancy.
     */
    private boolean writing = false;
    /**
     * {@code true} once the connection is closing after the responses written so far are
     * flushed, see {@link #flushAndClose()}. No further response is started.
     */
    private boolean closing = false;
    private boolean quicWritePending = false;
    private boolean shuttingDown = false;
    /**
     * Whether the pipeline carries a {@link HttpAccessLogHandler}, see
     * {@link #exposeResponseRequest()}. {@code null} until the first response is written.
     */
    @Nullable
    private Boolean exposeResponseRequest;

    private NettyZlibCodecFactory zlibCodecFactory = DefaultNettyZlibCodecFactory.INSTANCE;

    public PipeliningServerHandler(RequestHandler requestHandler) {
        this(requestHandler, false);
    }

    public PipeliningServerHandler(RequestHandler requestHandler, boolean quic) {
        this.requestHandler = requestHandler;
        this.quic = quic;
    }

    /**
     * @param zlibCodecFactory The streaming request decoder factory
     */
    public void setZlibCodecFactory(NettyZlibCodecFactory zlibCodecFactory) {
        this.zlibCodecFactory = zlibCodecFactory;
    }

    private ConnectionContext requiredConnection() {
        return Objects.requireNonNull(connection, "connection");
    }

    private ChannelHandlerContext requiredCtx() {
        return requiredConnection().ctx();
    }

    public void setCompressionStrategy(HttpCompressionStrategy compressionStrategy) {
        setCompressor(Compressor.create(compressionStrategy, zlibCodecFactory));
    }

    /**
     * Set the response compressor. The server shares one instance between its connections.
     *
     * @param compressor The compressor, or {@code null} to disable compression
     */
    public void setCompressor(@Nullable Compressor compressor) {
        this.compressor = compressor;
    }

    public void setBodySizeLimits(BodySizeLimits bodySizeLimits) {
        this.bodySizeLimits = bodySizeLimits;
    }

    /**
     * Enable or disable automatic request content decompression in the Netty HTTP server.
     * When disabled, the server will not decode Content-Encoding or Transfer-Encoding on requests
     * and will pass the compressed body and headers through unchanged.
     * Default: true.
     *
     * @param requestDecompressionEnabled true to enable decompression, false to disable it
     */
    public void setRequestDecompressionEnabled(boolean requestDecompressionEnabled) {
        this.requestDecompressionEnabled = requestDecompressionEnabled;
    }

    /**
     * Keep the connection of an HTTP/1.0 client that sends {@code Connection: keep-alive} after a
     * response of known length. Default: false, the connection ends after each response.
     *
     * @param http10KeepAlive true to keep the connection
     * @since 5.3.0
     */
    public void setHttp10KeepAlive(boolean http10KeepAlive) {
        this.http10KeepAlive = http10KeepAlive;
    }

    /**
     * Send the range of a {@link FileByteBody} from the file directly to the connection, when the
     * connection allows it, see {@link #canSendFileRegion()}. Default: false, the file is read as
     * a stream.
     *
     * @param zeroCopyFileResponses true to send file ranges without copying
     * @since 5.3.0
     */
    public void setZeroCopyFileResponses(boolean zeroCopyFileResponses) {
        this.zeroCopyFileResponses = zeroCopyFileResponses;
    }

    /**
     * Whether a {@link FileRegion} can be written to this connection: the transport sends it with
     * {@code sendfile} or an equivalent, and every outbound handler that the response passes
     * passes a file region on as it is. A TLS handler encrypts the bytes, so it cannot pass a file
     * region on; a packet capture would miss it; a handler added by the application, e.g. one
     * that logs response bodies, may expect the bytes of the body. Only the handlers known to pass
     * file regions on are allowed. The pipeline is inspected for every file response, since a TLS
     * handler may take the place of its placeholder after the first request was read.
     *
     * @return Whether file regions can be written
     */
    private boolean canSendFileRegion() {
        if (!zeroCopyFileResponses || quic) {
            return false;
        }
        ChannelHandlerContext ctx = requiredCtx();
        // socket channels of the NIO and the native transports, TCP or Unix domain, all send a
        // DefaultFileRegion. Others, e.g. local or embedded channels, may not
        if (!(ctx.channel() instanceof DuplexChannel)) {
            return false;
        }
        ChannelPipeline pipeline = ctx.pipeline();
        if (pipeline.get(ChannelPipelineCustomizer.HANDLER_SSL) != null) {
            // the TLS handler, or its placeholder while the PROXY protocol header is read
            return false;
        }
        for (Map.Entry<String, ChannelHandler> entry : pipeline) {
            ChannelHandler handler = entry.getValue();
            if (handler == this) {
                // the handlers after this one do not see its writes
                break;
            }
            if (handler instanceof ChannelOutboundHandler && !passesFileRegions(handler)) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("File responses are read as a stream on this connection: the outbound handler {} ({}) may not pass a FileRegion on", entry.getKey(), handler.getClass().getName());
                }
                return false;
            }
        }
        return true;
    }

    /**
     * Whether an outbound handler is known to pass a {@link FileRegion} on as it is, or to send it.
     * The class must match exactly: a subclass may override {@code write} and expect the bytes.
     *
     * @param handler The handler
     * @return Whether the handler passes file regions on
     */
    private static boolean passesFileRegions(ChannelHandler handler) {
        return FILE_REGION_HANDLERS.contains(handler.getClass());
    }

    /**
     * Answer a request of an HTTP version other than 1.0 or 1.1 over HTTP/1.1 rather than with its
     * own version: a later HTTP/1 minor version, e.g. HTTP/1.2, is served as HTTP/1.1, and the
     * request handler rejects another major version. Default: false.
     *
     * @param rejectUnsupportedHttpVersions true to answer such a request over HTTP/1.1
     * @since 5.3.0
     */
    public void setRejectUnsupportedHttpVersions(boolean rejectUnsupportedHttpVersions) {
        this.rejectUnsupportedHttpVersions = rejectUnsupportedHttpVersions;
    }

    public static boolean canHaveBody(HttpResponseStatus status) {
        // All 1xx (Informational), 204 (No Content), and 304 (Not Modified)
        // responses do not include a message body. Compare codes: a status with a custom reason
        // phrase is not the canonical HttpResponseStatus constant.
        int code = status.code();
        return !(code >= 100 && code < 200 || code == 204 || code == 304);
    }

    /**
     * Declare that this connection will be closed after the given response, on a message that has
     * not been sent yet. Any {@code connection} header the response already carries is replaced,
     * so that the message never contains contradictory directives.
     *
     * @param message The response message to add the connection header to
     */
    private static void addConnectionClose(HttpResponse message) {
        // for a version where keep-alive is the default this sets `connection: close`, for one
        // where closing is the default it removes a contradicting `connection: keep-alive`
        HttpUtil.setKeepAlive(message, false);
    }

    /**
     * Pass a request to the {@link RequestHandler}. If the handler fails to accept it, the request
     * would never be answered, and any requests pipelined after it would wait for it forever, so
     * it is answered with an empty 500 response and the connection is closed after that.
     *
     * @param request        The request
     * @param body           The request body
     * @param outboundAccess The outbound access for the request
     */
    private void accept(HttpRequest request, CloseableByteBody body, OutboundAccessImpl outboundAccess) {
        try {
            requestHandler.accept(requiredCtx(), request, body, outboundAccess);
        } catch (Exception e) {
            try {
                body.close();
            } catch (RuntimeException closeError) {
                e.addSuppressed(closeError);
            }
            try {
                requestHandler.handleUnboundError(e);
            } catch (RuntimeException handlerError) {
                LOG.debug("Failed to handle an error from the request handler", handlerError);
            }
            rejectUnaccepted(outboundAccess);
        }
    }

    /**
     * Answer a request that the {@link RequestHandler} failed to accept and close the connection
     * once the responses of this and any earlier pipelined requests have been written.
     *
     * @param outboundAccess The outbound access of the failed request
     */
    private void rejectUnaccepted(OutboundAccessImpl outboundAccess) {
        switch (outboundAccess.state) {
            case Queued _, Writing _ -> {
                // the handler already wrote a response before failing, and it is still queued or
                // being written: close once it is done
                outboundAccess.closeAfterWriteInEventLoop();
                return;
            }
            case Finishing _, Written _ -> {
                // it has been handed to the connection completely already, close once it is flushed
                flushAndClose();
                return;
            }
            case Unanswered _, ContinueRequested _ -> {
                // no response yet: a 100 Continue is no answer
            }
        }
        try {
            outboundAccess.closeAfterWrite();
            outboundAccess.write(new DefaultHttpResponse(outboundAccess.request.protocolVersion(), HttpResponseStatus.INTERNAL_SERVER_ERROR), NettyByteBodyFactory.empty());
        } catch (RuntimeException e) {
            LOG.debug("Failed to write the error response for a request that was not accepted", e);
            if (!outboundAccess.responseStarted()) {
                // no handler is left for the close to discard: the request is done with here
                requestHandler.responseWritten(outboundAccess.attachment);
            }
            flushAndClose();
        }
    }

    private static boolean hasBody(HttpRequest request) {
        // if there's a decoder failure (e.g. invalid header), don't expect the body to come in
        if (request.decoderResult().isFailure()) {
            return false;
        }
        // Http requests don't have a body if they define 0 content length, or no content length and no transfer
        // encoding
        int contentLength;
        try {
            contentLength = HttpUtil.getContentLength(request, 0);
        } catch (NumberFormatException e) {
            // handle invalid content length, https://github.com/netty/netty/issues/12113
            contentLength = 0;
        }
        return contentLength != 0 || HttpUtil.isTransferEncodingChunked(request);
    }

    /**
     * Call {@code ctx.read()} if necessary.
     */
    private void refreshNeedMore() {
        assert connection != null;
        // if readCalled is true, ctx.read() is already called and we haven't seen the associated readComplete yet.

        // needMore is false if there is downstream backpressure.

        // requestHandler itself (i.e. non-streaming request processing) does not have
        // backpressure. For this, check whether there is a request that has been fully read but
        // has no response yet. If there is, apply backpressure.
        if (!closing && !readCalled && outboundQueue.size() <= 1 && inboundHandler.needMore()) {
            readCalled = true;
            requiredCtx().read();
        }
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        // flushes requested outside a read are coalesced into one per event loop turn
        this.connection = ConnectionContext.of(ctx, this::flushNow);
        // we take control of reading now.
        ctx.channel().config().setAutoRead(false);
        refreshNeedMore();
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        removed = true;
        // each step cleans up a different request. One that fails, e.g. in the cleanup of its
        // request, must not keep the others from being cleaned up
        if (outboundHandler != null) {
            discardOnRemoval(outboundHandler);
        }
        for (OutboundAccessImpl queued : outboundQueue) {
            OutboundHandler queuedHandler = queued.queuedHandler();
            if (queuedHandler != null) {
                discardOnRemoval(queuedHandler);
            }
        }
        try {
            inboundHandler.discard();
        } catch (RuntimeException e) {
            LOG.warn("Failed to discard the request that was being read when the connection closed", e);
        }
        outboundQueue.clear();
        requestHandler.removed();
    }

    private static void discardOnRemoval(OutboundHandler handler) {
        try {
            handler.discardOutbound();
        } catch (RuntimeException e) {
            LOG.warn("Failed to discard a response when the connection closed", e);
        }
    }

    @Override
    @SuppressWarnings("java:S1181") // an Error, e.g. no memory to assemble the body, must end the body like any other failure
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        reading = true;
        try {
            inboundHandler.read(msg);
        } catch (Throwable t) {
            if (!failLastContent(msg, t)) {
                throw t;
            }
        }
    }

    /**
     * End a request body whose last content failed to be read, e.g. because the buffered body
     * could not be assembled, or because its reader threw. The body is failed like
     * {@link #exceptionCaught} fails it, which leaves the rest of the body to be dropped. Nothing
     * of this body follows its last content though, so the body ends here: otherwise the next
     * request of the connection would be dropped as the rest of this body, and never be answered.
     *
     * @param msg The message that failed to be read
     * @param t   The failure
     * @return Whether the failure was handled, {@code false} if the message was not the last
     * content of a body that was still being read
     */
    private boolean failLastContent(Object msg, Throwable t) {
        InboundHandler current = inboundHandler;
        if (!(msg instanceof LastHttpContent) || !(current == optimisticBufferingInboundHandler
            || current instanceof StreamingInboundHandler || current instanceof DecompressingInboundHandler)) {
            return false;
        }
        current.handleUpstreamError(t);
        if (inboundHandler == droppingInboundHandler) {
            inboundHandler = baseInboundHandler;
        }
        return true;
    }

    /**
     * Close the connection after a body chunk that the HTTP decoder could not parse, e.g. because
     * of a malformed chunk header or trailer. The decoder marks the (empty) last content of the
     * request as failed and discards all further input, so the connection cannot be reused.
     * Connections with request-level failures are closed by the {@link RequestHandler} (see
     * {@code RoutingInBoundHandler}) instead.
     */
    private void closeAfterContentDecoderFailure() {
        // close the connection once the response to the current request has been written
        OutboundAccessImpl lastResponse = outboundQueue.peekLast();
        if (lastResponse == null && outboundHandler != null) {
            lastResponse = outboundHandler.outboundAccess;
        }
        if (lastResponse == null) {
            // all responses have been handed to the channel already, but they may not be flushed
            // or fully sent yet. Close once they are.
            flushAndClose();
        } else {
            lastResponse.closeAfterWriteInEventLoop();
        }
    }

    /**
     * Fail the body that is currently being received, because the HTTP decoder could not parse
     * its last chunk, and close the connection. Must be called from the current body handler.
     *
     * @param content The failed content, released by this method
     */
    private void handleContentDecoderFailure(HttpContent content) {
        Throwable cause = content.decoderResult().cause();
        content.release();
        closeAfterContentDecoderFailure();
        // same status mapping as for request-level decoder failures in NettyRequestLifecycle
        HttpStatus status = cause instanceof TooLongFrameException ? HttpStatus.REQUEST_ENTITY_TOO_LARGE : HttpStatus.BAD_REQUEST;
        HttpStatusException failure = new HttpStatusException(status, "Malformed request body");
        failure.initCause(cause);
        inboundHandler.handleUpstreamError(failure);
        // end the body. The body handlers switch to the dropping handler on error, which then
        // resets the state for the next message
        inboundHandler.read(LastHttpContent.EMPTY_LAST_CONTENT);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        inboundHandler.readComplete();
        reading = false;
        // only unset readCalled now. This ensures no read call is done before channelReadComplete
        readCalled = false;
        if (flushPending) {
            // this flush also covers a flush that was scheduled before this read
            requiredConnection().flushCoalescer().cancel();
            ctx.flush();
            flushPending = false;
        }
        refreshNeedMore();
    }

    /**
     * Close the connection once the responses written to it so far are flushed and sent. A plain
     * close would discard writes that are not flushed yet, such as an earlier pipelined response
     * written in the same read, and data the socket has not taken yet. No further response is
     * started on the connection, and no further request is read or accepted; the close discards
     * the responses that are left.
     * <p>
     * An HTTP/3 stream carries a single request and its codec rejects a bare buffer, so there
     * the pending writes are flushed and the stream is closed right away.
     */
    private void flushAndClose() {
        closing = true;
        if (quic) {
            // flush unconditionally: inside a read the pending writes wait for read complete
            // and are not scheduled on the flush coalescer
            requiredConnection().flushCoalescer().cancel();
            requiredCtx().flush();
            requiredCtx().close();
        } else {
            requiredCtx().writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
        }
    }

    /**
     * Perform a flush that was scheduled by the {@link ConnectionContext#flushCoalescer()}.
     */
    private void flushNow() {
        if (!removed) {
            requiredCtx().flush();
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        inboundHandler.handleUpstreamError(cause);
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        if (quic) {
            // QUIC can briefly report writable while draining its write queue, before updating its
            // remaining capacity. Wait for that update before requesting more response content.
            if (!quicWritePending) {
                quicWritePending = true;
                ctx.executor().execute(() -> {
                    quicWritePending = false;
                    writeSome();
                });
            }
        } else {
            writeSome();
        }
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof IdleStateEvent idleStateEvent) {
            IdleState state = idleStateEvent.state();
            // a file region is a single write that the transport may send for longer than the
            // idle timeout: the connection is idle only once the transfer stops progressing
            if (state == IdleState.ALL_IDLE
                && !(outboundHandler instanceof FileRegionOutboundHandler fileRegion && fileRegion.progressedSinceLastCheck())) {
                ctx.close();
            }
        }
        super.userEventTriggered(ctx, evt);
    }

    /**
     * Write a message.
     *
     * @param message The message to write
     * @param flush   {@code true} iff we should flush after this message. The flush is delayed
     *                until {@link #channelReadComplete} inside a read, and to the end of the
     *                current event loop turn otherwise, so that the messages written in one turn
     *                share a flush
     * @param close   {@code true} iff the channel should be closed after this message. The
     *                message is flushed immediately in that case
     */
    private ChannelFuture write(Object message, boolean flush, boolean close, boolean needsPromise) {
        return write(message, flush, close, needsPromise, null);
    }

    /**
     * @param promise The promise of the write, or {@code null} to create one if needed
     */
    private ChannelFuture write(Object message, boolean flush, boolean close, boolean needsPromise, @Nullable ChannelPromise promise) {
        assert connection != null;
        OutboundHandler current = outboundHandler;
        if (current != null && message instanceof HttpResponse && exposeResponseRequest()) {
            Attribute<Object> attribute = requiredCtx().channel().attr(HttpAccessLogHandler.RESPONSE_REQUEST);
            attribute.set(current.outboundAccess.attachment);
            try {
                return write0(message, flush, close, needsPromise, promise);
            } finally {
                attribute.set(null);
            }
        }
        return write0(message, flush, close, needsPromise, promise);
    }

    /**
     * Whether to expose the attachment of the response being written in the
     * {@link HttpAccessLogHandler#RESPONSE_REQUEST} channel attribute while its headers are
     * written, so that the access log can read request attributes. This is the case when the
     * pipeline carries an access log handler, also one added by a customizer. The pipeline is
     * inspected once, on the first response, after the customizers have run.
     *
     * @return Whether to expose the attachment
     */
    private boolean exposeResponseRequest() {
        Boolean expose = exposeResponseRequest;
        if (expose == null) {
            expose = requiredCtx().pipeline().get(HttpAccessLogHandler.class) != null;
            exposeResponseRequest = expose;
        }
        return expose;
    }

    private ChannelFuture write0(Object message, boolean flush, boolean close, boolean needsPromise, @Nullable ChannelPromise given) {
        if (close) {
            ChannelPromise promise = given == null ? requiredCtx().newPromise() : given;
            return requiredCtx().writeAndFlush(message, promise)
                .addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE)
                .addListener((ChannelFutureListener) future -> {
                    if (future.isSuccess()) {
                        closeAfterResponse();
                    } else {
                        future.channel().close();
                    }
                });
        } else {
            ChannelPromise promise;
            if (given != null) {
                promise = given.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
            } else {
                promise = needsPromise ?
                    requiredCtx().newPromise().addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE) :
                    requiredCtx().voidPromise();
            }
            ChannelFuture future = requiredCtx().write(message, promise);
            if (flush) {
                if (reading) {
                    flushPending = true;
                } else {
                    requiredConnection().flushCoalescer().schedule();
                }
            }
            return future;
        }
    }

    /**
     * Write some data if possible.
     */
    private void writeSome() {
        assert connection != null;
        if (writing || closing) {
            // already inside writeSome, or the connection closes after what was written so far
            return;
        }
        writing = true;
        try {
            // a handler that fails may decide to close the connection: then no further
            // response is started behind the writes that are flushed before the close
            while (!closing && requiredCtx().channel().isWritable()) {
                // if we have no outboundHandler, check whether the first queued response is ready
                if (outboundHandler == null) {
                    OutboundAccessImpl next = outboundQueue.peek();
                    OutboundHandler first = next == null ? null : next.startWriting();
                    if (first == null) {
                        return;
                    }
                    outboundQueue.poll();
                    outboundHandler = first;
                    refreshNeedMore();
                }
                OutboundHandler oldHandler = outboundHandler;
                oldHandler.writeSome();
                if (outboundHandler == oldHandler) {
                    // handler is not done yet
                    break;
                }
            }
        } finally {
            writing = false;
        }
    }

    @Override
    public OptionalLong reportActiveTasks() {
        return OptionalLong.of(1);
    }

    @SuppressWarnings("resource")
    @Override
    public CompletionStage<?> shutdownGracefully() {
        assert connection != null;
        if (requiredCtx().executor().inEventLoop()) {
            shutdownGracefully0();
        } else {
            requiredCtx().executor().execute(this::shutdownGracefully0);
        }

        return NettyHttpServer.toCompletionStage(requiredCtx().channel().closeFuture());
    }

    private void shutdownGracefully0() {
        assert connection != null;
        /*
         * - if there is no in-flight request, close immediately.
         * - if there is one or more request where the response headers have not been sent yet, send `connection: close` for the last of them
         * - if there is one or more request, close the connection after the last response
         */
        shuttingDown = true;
        if (inboundHandler == baseInboundHandler && outboundHandler == null && outboundQueue.isEmpty()) {
            requiredCtx().close();
        } else {
            OutboundAccessImpl lastResponse = outboundQueue.peekLast();
            if (lastResponse == null && outboundHandler != null) {
                // the last response is the one that is being written right now
                lastResponse = outboundHandler.outboundAccess;
            }
            if (lastResponse != null) {
                lastResponse.closeAfterWriteInEventLoop();
            }
        }
    }

    private NettyByteBodyFactory byteBodyFactory() {
        NettyByteBodyFactory factory = this.byteBodyFactory;
        if (factory == null) {
            assert connection != null;
            factory = new NettyByteBodyFactory(requiredCtx().channel());
            this.byteBodyFactory = factory;
        }
        return factory;
    }

    /**
     * Assemble the pieces of a request body that arrived before {@code channelReadComplete} into
     * one buffer. All pieces are added at once so that the composite consolidates (copies the
     * pieces into one contiguous buffer) at most once, and only beyond
     * {@link #MAX_COMPOSITE_COMPONENTS} pieces; adding them one at a time consolidates after every
     * 16th piece, copying everything accumulated so far each time. Ownership of the pieces
     * transfers to the returned buffer.
     *
     * @param alloc  The allocator
     * @param pieces The pieces, at least two
     * @return The composed body
     */
    static ByteBuf composeBody(ByteBufAllocator alloc, List<ByteBuf> pieces) {
        CompositeByteBuf composite;
        try {
            composite = alloc.compositeBuffer(MAX_COMPOSITE_COMPONENTS);
        } catch (Throwable t) {
            // nothing took the pieces
            for (ByteBuf piece : pieces) {
                piece.release();
            }
            throw t;
        }
        try (OwnedBuffer owned = new OwnedBuffer(composite)) {
            // addComponents takes ownership of all pieces, releasing any it did not add
            composite.addComponents(true, pieces);
            return owned.take();
        }
    }

    /**
     * Close the connection after the last response was written. When the request has no body, or
     * its body has been received in full, the connection is closed right away. When the request body
     * has not been received in full, closing the socket with unread bytes makes the transport reset the
     * connection, and the client may see the reset instead of the response. In that case only
     * the output is shut down, and the rest of the body is read and dropped before the
     * connection is closed, within {@link #LINGER_IDLE_MILLIS} of the last read,
     * {@link #LINGER_MAX_MILLIS} and {@link #LINGER_MAX_BYTES}.
     */
    private void closeAfterResponse() {
        ChannelHandlerContext context = requiredCtx();
        if (inboundHandler == baseInboundHandler || inboundHandler == noBodyInboundHandler) {
            // the decoder may still fire requests that arrived in the same read, drop them
            inboundHandler = new ClosedInboundHandler();
            context.close();
            return;
        }
        if (removed || !(context.channel() instanceof DuplexChannel channel) || !channel.isActive()) {
            context.close();
            return;
        }
        // fail or release what the reader of the body did not take
        inboundHandler.discard();
        LingeringInboundHandler lingering = new LingeringInboundHandler(context);
        inboundHandler = lingering;
        lingering.scheduleTimeout(LINGER_IDLE_MILLIS);
        channel.closeFuture().addListener(f -> lingering.cancelTimeout());
        SslHandler ssl = context.pipeline().get(SslHandler.class);
        if (ssl == null) {
            channel.shutdownOutput();
        } else {
            ssl.closeOutbound().addListener(f -> channel.shutdownOutput());
        }
        refreshNeedMore();
    }

    /**
     * An inbound handler is responsible for all incoming messages.
     */
    private abstract static class InboundHandler {
        /**
         * @return {@code true} iff this handler can process more data. This is usually {@code true},
         * except for streaming requests when there is downstream backpressure.
         */
        boolean needMore() {
            return true;
        }

        /**
         * @see #channelRead
         */
        abstract void read(Object message);

        /**
         * @see #exceptionCaught
         */
        abstract void handleUpstreamError(Throwable cause);

        /**
         * @see #channelReadComplete
         */
        void readComplete() {
        }

        void discard() {
        }
    }

    /**
     * Base {@link InboundHandler} that handles {@link HttpRequest}s and then determines how to
     * deal with the body.
     */
    private final class MessageInboundHandler extends InboundHandler {
        @Override
        void read(Object message) {
            assert connection != null;
            if (closing) {
                // the connection closes after the responses written so far: a request that
                // arrives in the meantime is not processed, its response could not be sent
                ReferenceCountUtil.release(message);
                return;
            }
            if (!(message instanceof HttpRequest request)) {
                // content without a request. HttpObjectDecoder does not produce this, but it may
                // come from a custom pipeline handler
                if (message instanceof LastHttpContent last && last.decoderResult().isFailure()) {
                    closeAfterContentDecoderFailure();
                }
                ReferenceCountUtil.release(message);
                return;
            }
            OutboundAccessImpl outboundAccess = new OutboundAccessImpl(requiredConnection(), request);
            outboundQueue.add(outboundAccess);

            EmbeddedChannel decompressionChannel;
            ZlibBodyDecoder zlibDecoder = null;
            if (requestDecompressionEnabled) {
                HttpHeaders headers = request.headers();
                String contentEncoding = getContentEncoding(headers);
                if (contentEncoding == null) {
                    decompressionChannel = null;
                } else if (HttpHeaderValues.GZIP.contentEqualsIgnoreCase(contentEncoding) ||
                    HttpHeaderValues.X_GZIP.contentEqualsIgnoreCase(contentEncoding)) {
                    zlibDecoder = newZlibDecoder(ZlibWrapper.GZIP);
                    decompressionChannel = newDecompressionChannel(zlibDecoder != null ? zlibDecoder
                        : zlibCodecFactory.newZlibDecoder(ZlibWrapper.GZIP, maxZlibAllocation()));
                } else if (HttpHeaderValues.DEFLATE.contentEqualsIgnoreCase(contentEncoding) ||
                    HttpHeaderValues.X_DEFLATE.contentEqualsIgnoreCase(contentEncoding)) {
                    zlibDecoder = newZlibDecoder(ZlibWrapper.ZLIB_OR_NONE);
                    decompressionChannel = newDecompressionChannel(zlibDecoder != null ? zlibDecoder
                        : zlibCodecFactory.newZlibDecoder(ZlibWrapper.ZLIB_OR_NONE, maxZlibAllocation()));
                } else if (HttpHeaderValues.BR.contentEqualsIgnoreCase(contentEncoding) && zlibCodecFactory.isBrotliAvailable()) {
                    decompressionChannel = newDecompressionChannel(zlibCodecFactory.newBrotliDecoder(0));
                } else if (HttpHeaderValues.ZSTD.contentEqualsIgnoreCase(contentEncoding) && zlibCodecFactory.isZstdAvailable()) {
                    decompressionChannel = newDecompressionChannel(zlibCodecFactory.newZstdDecoder(0));
                } else if (HttpHeaderValues.SNAPPY.contentEqualsIgnoreCase(contentEncoding)) {
                    decompressionChannel = newDecompressionChannel(zlibCodecFactory.newSnappyFrameDecoder());
                } else {
                    decompressionChannel = null;
                }
                if (decompressionChannel != null) {
                    headers.remove(HttpHeaderNames.CONTENT_LENGTH);
                    headers.remove(HttpHeaderNames.CONTENT_ENCODING);
                    headers.add(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
                }
            } else {
                decompressionChannel = null;
            }

            // getClass for performance
            boolean full = request.getClass() != DefaultHttpRequest.class && request instanceof FullHttpRequest;
            if (full && decompressionChannel == null) {
                FullHttpRequest fullRequest = (FullHttpRequest) request;
                CloseableByteBody body = byteBodyFactory().withTrailers(byteBodyFactory().createChecked(bodySizeLimits, fullRequest.content()), fullRequest.trailingHeaders());
                accept(request, body, outboundAccess);
            } else if (!hasBody(request)) {
                // a request that failed to decode may be followed by arbitrary bytes
                inboundHandler = request.decoderResult().isFailure() ? droppingInboundHandler : noBodyInboundHandler;
                if (full) {
                    inboundHandler.read(message);
                }
                if (decompressionChannel != null) {
                    decompressionChannel.finish();
                }
                accept(request, NettyByteBodyFactory.empty(), outboundAccess);
            } else {
                optimisticBufferingInboundHandler.init(request, outboundAccess);
                if (decompressionChannel == null) {
                    inboundHandler = optimisticBufferingInboundHandler;
                } else {
                    inboundHandler = new DecompressingInboundHandler(decompressionChannel, zlibDecoder, optimisticBufferingInboundHandler);
                }
                if (full) {
                    FullHttpRequest fullRequest = (FullHttpRequest) request;
                    inboundHandler.read(new DefaultLastHttpContent(fullRequest.content(), fullRequest.trailingHeaders()));
                }
            }
        }

        private EmbeddedChannel newDecompressionChannel(ChannelHandler decompressor) {
            EmbeddedChannel channel = new EmbeddedChannel(requiredCtx().channel().id(),
                requiredCtx().channel().metadata().hasDisconnect(), requiredCtx().channel().config());
            channel.pipeline().addLast(DECOMPRESSOR_HANDLER, decompressor);
            return channel;
        }

        /**
         * The decoder of a gzip or deflate request body that detects a truncated body, if the
         * default codec factory is in use. A replacement factory supplies its own decoder.
         *
         * @param wrapper The wrapper
         * @return The decoder, or {@code null} to use the factory's
         */
        @Nullable
        private ZlibBodyDecoder newZlibDecoder(ZlibWrapper wrapper) {
            return zlibCodecFactory.getClass() == DefaultNettyZlibCodecFactory.class ? new ZlibBodyDecoder(wrapper, maxZlibAllocation()) : null;
        }

        private int maxZlibAllocation() {
            long maxBufferSize = bodySizeLimits.maxBufferSize();
            if (maxBufferSize == Long.MAX_VALUE || maxBufferSize > Integer.MAX_VALUE) {
                return 0;
            }
            return (int) Math.max(1, maxBufferSize);
        }

        @Nullable
        private static String getContentEncoding(HttpHeaders headers) {
            // from io.netty.handler.codec.http.HttpContentDecoder

            // Determine the content encoding.
            String contentEncoding = headers.get(HttpHeaderNames.CONTENT_ENCODING);
            if (contentEncoding != null) {
                contentEncoding = contentEncoding.trim();
            } else {
                String transferEncoding = headers.get(HttpHeaderNames.TRANSFER_ENCODING);
                if (transferEncoding != null) {
                    int idx = transferEncoding.indexOf(",");
                    if (idx != -1) {
                        contentEncoding = transferEncoding.substring(0, idx).trim();
                    } else {
                        contentEncoding = transferEncoding.trim();
                    }
                }
            }
            return contentEncoding;
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            requestHandler.handleUnboundError(cause);
        }
    }

    /**
     * Handler that buffers input data until the request is complete, in which case it forwards it
     * as {@link FullHttpRequest}, or devolves to {@link StreamingInboundHandler} if not all data
     * has arrived yet by the time {@link #channelReadComplete} is called.
     */
    private final class OptimisticBufferingInboundHandler extends InboundHandler {
        @Nullable
        private HttpRequest request;
        @Nullable
        private OutboundAccessImpl outboundAccess;
        private final List<HttpContent> buffer = new ArrayList<>();
        private long receivedLength;
        private boolean failed;

        void init(HttpRequest request, OutboundAccessImpl outboundAccess) {
            assert buffer.isEmpty();
            assert receivedLength == 0;
            assert !failed;
            this.request = request;
            this.outboundAccess = outboundAccess;
        }

        @Override
        void read(Object message) {
            HttpContent content = (HttpContent) message;
            // exact class check to avoid interface instanceof
            boolean last = message.getClass() == DefaultLastHttpContent.class || message instanceof LastHttpContent;
            if (last && content.decoderResult().isFailure()) {
                handleContentDecoderFailure(content);
                return;
            }
            if (content.content().isReadable()) {
                if (failed) {
                    content.release();
                    return;
                }
                int readableBytes = content.content().readableBytes();
                if (bodySizeLimits.maxBodySize() != Long.MAX_VALUE &&
                    readableBytes > bodySizeLimits.maxBodySize() - receivedLength) {
                    long actualLength = receivedLength > Long.MAX_VALUE - readableBytes ?
                        Long.MAX_VALUE : receivedLength + readableBytes;
                    ContentLengthExceededException failure =
                        new ContentLengthExceededException(bodySizeLimits.maxBodySize(), actualLength);
                    failed = true;
                    content.release();
                    if (inboundHandler instanceof DecompressingInboundHandler decompressing) {
                        decompressing.dispose();
                    }
                    handleUpstreamError(failure);
                    if (last) {
                        inboundHandler.read(LastHttpContent.EMPTY_LAST_CONTENT);
                    }
                    return;
                }
                receivedLength += readableBytes;
                buffer.add(content);
            } else {
                content.release();
            }
            if (last) {
                // we got the full message before readComplete
                ByteBuf fullBody;
                if (buffer.isEmpty()) {
                    fullBody = Unpooled.EMPTY_BUFFER;
                } else if (buffer.size() == 1) {
                    fullBody = buffer.getFirst().content();
                } else {
                    List<ByteBuf> pieces = new ArrayList<>(buffer.size());
                    for (HttpContent c : buffer) {
                        pieces.add(c.content());
                    }
                    // composeBody takes ownership of the pieces even when it fails, so the
                    // messages must not be reachable for a later devolveToStreaming or discard
                    buffer.clear();
                    fullBody = composeBody(requiredCtx().alloc(), pieces);
                }
                buffer.clear();
                receivedLength = 0;
                HttpRequest request = this.request;
                OutboundAccessImpl outboundAccess = this.outboundAccess;
                assert connection != null;
                assert request != null;
                assert outboundAccess != null;
                CloseableByteBody body = bufferedBody(fullBody, (LastHttpContent) message);
                // the request stays with this handler until its body is built: a failure up to
                // here still devolves to a streaming body, which is failed, see failLastContent.
                // Reset the inbound state before the request is handed off, so that the next
                // request on this connection is processed correctly even if the handoff fails
                this.request = null;
                this.outboundAccess = null;
                inboundHandler = baseInboundHandler;
                accept(Objects.requireNonNull(request), body, Objects.requireNonNull(outboundAccess));
            }
        }

        /**
         * Wrap the assembled bytes of the request as its body. The bytes are not reachable from
         * this handler anymore, so they are released here if the body cannot be built.
         */
        @SuppressWarnings("java:S1181") // an Error must not leak the bytes either
        private CloseableByteBody bufferedBody(ByteBuf fullBody, LastHttpContent last) {
            NettyByteBodyFactory factory = byteBodyFactory();
            CloseableByteBody content;
            try {
                content = factory.createChecked(bodySizeLimits, fullBody);
            } catch (Throwable t) {
                fullBody.release();
                throw t;
            }
            try {
                return factory.withTrailers(content, last.trailingHeaders());
            } catch (Throwable t) {
                content.close();
                throw t;
            }
        }

        @Override
        void readComplete() {
            devolveToStreaming();
            inboundHandler.readComplete();
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            devolveToStreaming();
            inboundHandler.handleUpstreamError(cause);
        }

        private void devolveToStreaming() {
            HttpRequest request = Objects.requireNonNull(this.request);
            OutboundAccessImpl outboundAccess = Objects.requireNonNull(this.outboundAccess);
            this.request = null;
            this.outboundAccess = null;

            StreamingInboundHandler streamingInboundHandler = new StreamingInboundHandler(outboundAccess.connection, outboundAccess, HttpUtil.is100ContinueExpected(request));
            if (inboundHandler == this) {
                inboundHandler = streamingInboundHandler;
            } else {
                ((DecompressingInboundHandler) inboundHandler).delegate = streamingInboundHandler;
            }
            // install the handler first: if the Content-Length already exceeds the limit, this
            // rejects the body and switches to the dropping handler so the rest is drained
            streamingInboundHandler.dest.setExpectedLengthFrom(request.headers());
            for (HttpContent content : buffer) {
                streamingInboundHandler.read(content);
            }
            buffer.clear();
            receivedLength = 0;
            failed = false;

            accept(request, new StreamingNettyByteBody(streamingInboundHandler.dest), outboundAccess);
        }

        @Override
        void discard() {
            for (HttpContent content : buffer) {
                content.release();
            }
            buffer.clear();
            receivedLength = 0;
            failed = false;
        }
    }

    /**
     * Handler that exposes incoming content as a {@link org.reactivestreams.Publisher}.
     */
    private final class StreamingInboundHandler extends InboundHandler implements BufferConsumer.Upstream {
        final StreamingNettyByteBody.SharedBuffer dest;
        final ConnectionContext connection;
        final OutboundAccessImpl outboundAccess;
        long requested = 65535; // This is the number of bytes we initially accept before any downstream demand. 65535 matches the INITIAL_WINDOW_SIZE of HTTP/2.
        boolean sendContinue;

        private StreamingInboundHandler(ConnectionContext connection, OutboundAccessImpl outboundAccess, boolean sendContinue) {
            this.connection = connection;
            this.outboundAccess = outboundAccess;
            this.sendContinue = sendContinue;
            this.dest = byteBodyFactory().createStreamingBuffer(bodySizeLimits, this);
            // what arrives before the route reads the body is bounded by requested, not by the
            // buffer limit, for a reader that streams the body without holding it
            this.dest.setKeepInitialBytes();
            requiredCtx().pipeline().fireUserEventTriggered(RequestBodyEvent.STREAMING);
        }

        @Override
        void read(Object message) {
            HttpContent content = (HttpContent) message;
            boolean last = message instanceof LastHttpContent;
            if (last && content.decoderResult().isFailure()) {
                handleContentDecoderFailure(content);
                return;
            }
            requested -= content.content().readableBytes();
            dest.add(byteBodyFactory().readBufferFactory().adapt(content.content()));
            if (last) {
                dest.completeWithTrailers(((LastHttpContent) message).trailingHeaders());
                inboundHandler = baseInboundHandler;
                requiredCtx().pipeline().fireUserEventTriggered(RequestBodyEvent.DONE);
            }
        }

        @Override
        void discard() {
            // note: this has to match RoutingInBoundHandler#IGNORABLE_ERROR_MESSAGE
            handleUpstreamError(new EOFException("Connection closed before full body was received"));
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            if (inboundHandler instanceof DecompressingInboundHandler dih) {
                dih.dispose();
            }
            inboundHandler = droppingInboundHandler;
            dest.error(cause);
        }

        @Override
        boolean needMore() {
            return requested > 0;
        }

        @Override
        public void start() {
            EventLoop eventLoop = connection.eventLoop();
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(this::start);
                return;
            }

            if (sendContinue) {
                sendContinue = false;
                outboundAccess.writeContinue();
            }
        }

        @Override
        public void onBytesConsumed(long bytesConsumed) {
            EventLoop eventLoop = connection.eventLoop();
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(() -> onBytesConsumed(bytesConsumed));
                return;
            }

            long newRequested = requested + bytesConsumed;
            if (newRequested < requested) {
                // overflow
                newRequested = Long.MAX_VALUE;
            }
            requested = newRequested;
            refreshNeedMore();
        }

        @Override
        public void allowDiscard() {
            EventLoop eventLoop = connection.eventLoop();
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(this::allowDiscard);
                return;
            }

            sendContinue = false;
            if (inboundHandler == this) {
                inboundHandler = droppingInboundHandler;
                refreshNeedMore();
            } else if (inboundHandler instanceof DecompressingInboundHandler dec && dec.delegate == this) {
                dec.dispose();
                inboundHandler = droppingInboundHandler;
                refreshNeedMore();
            }
            dest.discard();
            requiredCtx().pipeline().fireUserEventTriggered(RequestBodyEvent.DONE);
        }

        @Override
        public void disregardBackpressure() {
            EventLoop eventLoop = connection.eventLoop();
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(this::disregardBackpressure);
                return;
            }

            requested = Long.MAX_VALUE;
            refreshNeedMore();
        }
    }

    private class DecompressingInboundHandler extends InboundHandler {
        private final EmbeddedChannel channel;
        @Nullable
        private final ZlibBodyDecoder zlibDecoder;
        private InboundHandler delegate;

        public DecompressingInboundHandler(EmbeddedChannel channel, @Nullable ZlibBodyDecoder zlibDecoder, InboundHandler delegate) {
            this.channel = channel;
            this.zlibDecoder = zlibDecoder;
            this.delegate = delegate;

            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    ByteBuf decompressed = (ByteBuf) msg;
                    if (!decompressed.isReadable()) {
                        decompressed.release();
                        return;
                    }
                    DecompressingInboundHandler.this.delegate.read(new DefaultHttpContent(decompressed));
                }
            });
        }

        @Override
        void read(Object message) {
            HttpContent content = (HttpContent) message;
            boolean last = message instanceof LastHttpContent;
            if (last && content.decoderResult().isFailure()) {
                handleContentDecoderFailure(content);
                return;
            }

            ByteBuf compressed = content.content();
            if (!compressed.isReadable() && !last) {
                delegate.read(message);
                return;
            }

            try {
                channel.writeInbound(compressed);
                if (last) {
                    if (zlibDecoder != null && zlibDecoder.isTruncated()) {
                        throw new DecompressionException("Request body ended before the end of the compressed stream");
                    }
                    if (channel.isOpen()) {
                        channel.finish();
                    }
                }
            } catch (DecompressionException e) {
                dispose();
                delegate.handleUpstreamError(e);
                if (last) {
                    inboundHandler.read(LastHttpContent.EMPTY_LAST_CONTENT);
                }
                return;
            }

            if (last) {
                // the trailers are not compressed
                HttpHeaders trailingHeaders = ((LastHttpContent) message).trailingHeaders();
                delegate.read(trailingHeaders.isEmpty() ? LastHttpContent.EMPTY_LAST_CONTENT : new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER, trailingHeaders));
            }
        }

        @Override
        boolean needMore() {
            return delegate.needMore();
        }

        void dispose() {
            if (channel.pipeline().context(DECOMPRESSOR_HANDLER) != null) {
                // Removing the handler cancels any decompression currently in progress.
                channel.pipeline().remove(DECOMPRESSOR_HANDLER);
            }
            if (!channel.isOpen()) {
                return;
            }
            try {
                channel.finishAndReleaseAll();
            } catch (DecompressionException ignored) {
                // the body is disposed of, so a failure while finishing it is irrelevant
            }
        }

        @Override
        void readComplete() {
            delegate.readComplete();
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            delegate.handleUpstreamError(cause);
        }

        @Override
        void discard() {
            dispose();
            delegate.discard();
        }
    }

    /**
     * Handler after the connection was closed by a response: whatever the client sent after the
     * request that closed it is released and never reaches the request handler.
     */
    private static final class ClosedInboundHandler extends InboundHandler {
        @Override
        void read(Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            // the connection is already being closed by closeAfterResponse; nothing reads this
            // handler's state again, so an error from the decoder on the way out is ignored
        }
    }

    /**
     * Handler that drops the rest of a request body after a response that closes the
     * connection, and closes the connection when the body ended.
     */
    private final class LingeringInboundHandler extends InboundHandler {
        private final ChannelHandlerContext context;
        private final long start = System.nanoTime();
        private long lastRead = start;
        private long dropped;
        private @Nullable ScheduledFuture<?> timeout;
        private boolean closed;

        LingeringInboundHandler(ChannelHandlerContext context) {
            this.context = context;
        }

        void scheduleTimeout(long delayMillis) {
            if (!closed) {
                timeout = context.executor().schedule(this::checkTimeout, delayMillis, TimeUnit.MILLISECONDS);
            }
        }

        void cancelTimeout() {
            closed = true;
            if (timeout != null) {
                timeout.cancel(false);
            }
        }

        private void checkTimeout() {
            long now = System.nanoTime();
            long idleLeft = LINGER_IDLE_MILLIS - TimeUnit.NANOSECONDS.toMillis(now - lastRead);
            long totalLeft = LINGER_MAX_MILLIS - TimeUnit.NANOSECONDS.toMillis(now - start);
            if (idleLeft <= 0 || totalLeft <= 0) {
                context.close();
            } else {
                scheduleTimeout(Math.min(idleLeft, totalLeft));
            }
        }

        @Override
        void read(Object message) {
            lastRead = System.nanoTime();
            if (message instanceof HttpContent content) {
                dropped += content.content().readableBytes();
            }
            boolean last = message instanceof LastHttpContent;
            ReferenceCountUtil.release(message);
            if (last || dropped > LINGER_MAX_BYTES) {
                context.close();
            }
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            context.close();
        }
    }

    /**
     * Handler that drops all incoming content.
     */
    private final class DroppingInboundHandler extends InboundHandler {
        @Override
        void read(Object message) {
            if (message instanceof LastHttpContent lhc) {
                lhc.release();
                inboundHandler = baseInboundHandler;
                if (lhc.decoderResult().isFailure() && !(lhc instanceof HttpRequest)) {
                    // the body was already discarded, just close the connection. Request-level
                    // failures are handled by the RequestHandler
                    closeAfterContentDecoderFailure();
                }
            } else {
                ((HttpContent) message).release();
            }
        }

        @Override
        void handleUpstreamError(Throwable cause) {
            requestHandler.handleUnboundError(cause);
        }
    }

    /**
     * Class that allows writing the response for the request this object is associated with.
     */
    public final class OutboundAccessImpl implements OutboundAccess {
        private final ConnectionContext connection;
        private boolean skipCompression;
        /**
         * The request that caused this response. This is used for compression decisions.
         */
        private final HttpRequest request;
        @Nullable
        private final Http1RequestEvent jfrEvent;
        /**
         * The state of the response, see {@link ResponseState}. Changed only on the event loop,
         * through the transition methods of this class.
         */
        private ResponseState state = Unanswered.INSTANCE;
        @Nullable
        private Object attachment = null;
        /**
         * Whether the connection closes after this response, marked on the event loop.
         */
        private boolean closeAfterWrite = false;
        /**
         * Whether the writer of the response asked to close the connection after it, see
         * {@link #closeAfterWrite()}. Written on the thread of the writer before it writes the
         * response, which hands it to the event loop.
         */
        private boolean closeRequested = false;
        /**
         * Set once the final write of the response is issued: the connection closing after it
         * does not abandon the request.
         */
        private volatile boolean finalWriteIssued;
        private volatile boolean recordFinalWrite;
        private @Nullable ChannelFuture finalWrite;

        private OutboundAccessImpl(ConnectionContext connection, HttpRequest request) {
            this.connection = connection;
            this.request = request;
            if (JfrSupport.isRecorderInitialized() && Http1RequestEvent.isTurnedOn()) {
                this.jfrEvent = new Http1RequestEvent();
                jfrEvent.begin();
            } else {
                this.jfrEvent = null;
            }
        }

        /**
         * Set an attachment that is passed to {@link RequestHandler#responseWritten}. Defaults to
         * {@code null}.
         *
         * @param attachment The attachment to forward
         */
        @Override
        public void attachment(Object attachment) {
            this.attachment = attachment;
        }

        @Override
        public Runnable whenAbandoned(Runnable callback) {
            // an HTTP/1.1 request is abandoned with its connection
            ChannelFuture closeFuture = connection.channel().closeFuture();
            ChannelFutureListener listener = future -> callback.run();
            closeFuture.addListener(listener);
            return () -> closeFuture.removeListener(listener);
        }

        @Override
        public boolean isAbandoned() {
            return !connection.channel().isActive() && finalWritePending();
        }

        /**
         * @return Whether the final write was not issued, or was recorded and has not completed
         * successfully: the connection closing after a written response does not abandon it
         */
        private boolean finalWritePending() {
            if (!finalWriteIssued) {
                return true;
            }
            ChannelFuture future = finalWrite;
            return future != null && !future.isSuccess();
        }

        @Override
        public boolean recordFinalWrite() {
            // a volatile write before the read, the reverse of writePotentialEnd: one of them sees the other
            recordFinalWrite = true;
            return !finalWriteIssued;
        }

        @Override
        public @Nullable ChannelFuture finalWrite() {
            return finalWrite;
        }

        /**
         * Mark this channel to be closed after this response has been written. Called by the
         * writer of the response, on its thread, before the response is written.
         */
        @Override
        public void closeAfterWrite() {
            closeRequested = true;
        }

        /**
         * @return Whether the connection closes after this response: marked by the writer of the
         * response or on the event loop
         */
        private boolean closeMarked() {
            return closeAfterWrite || closeRequested;
        }

        /**
         * Mark this channel to be closed after this response has been written, from inside the
         * event loop. Unlike {@link #closeAfterWrite()} this also adds the {@code connection}
         * header to the response if {@link #preprocess} has already run for it.
         */
        private void closeAfterWriteInEventLoop() {
            closeAfterWrite = true;
            OutboundHandler response = getHandler();
            if (response != null) {
                // the response has already been prepared, so preprocess did not see this flag. The
                // message may not have been written yet though, so the header may still be added.
                response.markCloseAfterWrite();
            }
        }

        /**
         * Prepare a response message on the event loop, see {@link #preprocess(HttpResponse, boolean)}.
         *
         * @param message The response
         */
        private void preprocess(HttpResponse message) {
            if (preprocess(message, closeMarked())) {
                closeAfterWrite = true;
            }
        }

        /**
         * Prepare a response message: set its version, decide whether the connection closes after
         * it, and set its {@code connection} header from that. It reads only the request, the
         * message and the configuration, so it is safe on the thread of the writer.
         *
         * @param message The response
         * @param close   Whether the connection is known to close after the response already
         * @return Whether the connection closes after the response
         */
        private boolean preprocess(HttpResponse message, boolean close) {
            boolean http10KeptAlive = false;
            HttpVersion requestVersion = request.protocolVersion();
            // with rejectUnsupportedHttpVersions, a version other than 1.0 or 1.1 is answered over
            // HTTP/1.1: a later HTTP/1 minor version is served as HTTP/1.1, another major version
            // is rejected by the request handler
            HttpVersion responseVersion = rejectUnsupportedHttpVersions && !HttpVersion.HTTP_1_0.equals(requestVersion)
                ? HttpVersion.HTTP_1_1 : requestVersion;
            if (!message.protocolVersion().equals(responseVersion)) {
                // if the response includes features not supported by http/1.0, well that's just too bad, isn't it?
                // we'll at least handle the connection state properly.
                message.setProtocolVersion(responseVersion);
            }
            if (request.protocolVersion().isKeepAliveDefault()) {
                if (request.headers().contains(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true)) {
                    close = true;
                }
            } else {
                if (!requestsKeepAlive()) {
                    close = true;
                }
            }

            if (message.protocolVersion().isKeepAliveDefault()) {
                if (message.headers().contains(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true)) {
                    close = true;
                } else if (close) {
                    // add the header
                    message.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
                }
            } else {
                if (!message.headers().contains(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE, true)) {
                    if (http10KeepAlive && !close
                        && (HttpUtil.isContentLengthSet(message) || !canHaveBody(message.status()) || HttpMethod.HEAD.equals(request.method()))
                        && !message.headers().contains(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true)) {
                        // an HTTP/1.0 client that asked to keep the connection: keep it, since the
                        // length of the response is known, or it has no body (e.g. 204, 304, HEAD)
                        http10KeptAlive = true;
                        message.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);
                    } else {
                        close = true;
                    }
                } else if (close) {
                    // remove the keep-alive header
                    message.headers().remove(HttpHeaderNames.CONNECTION);
                }
            }
            // According to RFC 7230 a server MUST NOT send a Content-Length or a Transfer-Encoding when the status
            // code is 1xx or 204, also a status code 304 may not have a Content-Length or Transfer-Encoding set.
            // A kept HTTP/1.0 connection has a known length: a HEAD response without Content-Length
            // has no body either
            // A HEAD response never has a body, so its end is known without a length either
            if (!http10KeptAlive && !HttpMethod.HEAD.equals(request.method()) && !HttpUtil.isContentLengthSet(message) && !HttpUtil.isTransferEncodingChunked(message) && canHaveBody(message.status())) {
                HttpUtil.setKeepAlive(message, false);
                close = true;
            }

            if (jfrEvent != null) {
                jfrEvent.populateResponse(message);
            }
            return close;
        }

        /**
         * @return Whether the HTTP/1.0 request asks to keep the connection. With
         * {@link #http10KeepAlive}, the {@code Connection} header is read as the list of tokens it
         * is (RFC 9110 section 7.6.1), e.g. {@code Keep-Alive, TE}, and a {@code close} token in
         * any {@code Connection} field wins over {@code keep-alive}: contradicting options close
         */
        private boolean requestsKeepAlive() {
            if (http10KeepAlive) {
                HttpHeaders headers = request.headers();
                return headers.containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE, true)
                    && !headers.containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true);
            }
            return request.headers().contains(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE, true);
        }

        /**
         * Write a 100 CONTINUE response.
         */
        private void writeContinue() {
            if (!(state instanceof Unanswered) || removed) {
                // a response or a 100 Continue was submitted already, or the connection is gone
                return;
            }
            state = new ContinueRequested(new ContinueOutboundHandler(this), false);
            if (outboundQueue.peek() == this) {
                writeSome();
            }
        }

        /**
         * Whether a response (other than a {@code 100 Continue}) has been submitted for this
         * request.
         */
        private boolean responseStarted() {
            return getHandler() != null;
        }

        /**
         * @return The handler of the response submitted for this request, in any state after its
         * submission, or {@code null} if none was submitted. The handler specs read it as the
         * {@code handler} property
         */
        private @Nullable OutboundHandler getHandler() {
            return switch (state) {
                case Queued q -> q.response();
                case Writing w -> w.response();
                case Finishing f -> f.response();
                case Written w -> w.response();
                case Unanswered _, ContinueRequested _ -> null;
            };
        }

        /**
         * @return The handler of the response that a {@code 100 Continue} of this request hands
         * over to, while the response waits for its turn or is written, or {@code null}
         */
        private @Nullable OutboundHandler pendingResponse() {
            return switch (state) {
                case Queued q -> q.response();
                case Writing w -> w.response();
                case Unanswered _, ContinueRequested _, Finishing _, Written _ -> null;
            };
        }

        /**
         * @return The handler this request waits in the queue with, the {@code 100 Continue}
         * first if one was requested, or {@code null} if nothing was submitted
         */
        private @Nullable OutboundHandler queuedHandler() {
            return switch (state) {
                case Queued q -> q.firstHandler();
                case ContinueRequested c -> c.handler();
                case Unanswered _, Writing _, Finishing _, Written _ -> null;
            };
        }

        /**
         * Transition: this request reached the head of the queue, and its handler becomes the
         * current one.
         *
         * @return The handler to write, or {@code null} if nothing was submitted yet and the
         * request stays queued
         */
        private @Nullable OutboundHandler startWriting() {
            switch (state) {
                case Queued q -> {
                    state = new Writing(q.response());
                    return q.firstHandler();
                }
                case ContinueRequested c when !c.current() -> {
                    state = new ContinueRequested(c.handler(), true);
                    return c.handler();
                }
                case Unanswered _ -> {
                    return null;
                }
                default -> throw new IllegalStateException("Not queued: " + state);
            }
        }

        /**
         * Transition: the response handed its final write to the connection and is no longer the
         * current handler, but it is not reported written yet.
         *
         * @param response The handler of the response
         */
        private void toFinishing(OutboundHandler response) {
            switch (state) {
                case Writing w when w.response() == response -> state = new Finishing(response);
                case Finishing f when f.response() == response -> {
                    // already finishing
                }
                case Written w when w.response() == response -> {
                    // the connection closed while the response wrote an earlier piece, which
                    // discarded it. A piece the writer had queued still follows: it goes to the
                    // closed connection, which releases it
                }
                default -> throw new IllegalStateException("Not being written: " + state);
            }
        }

        /**
         * Transition: the response is done, written or discarded, and the request handler is to
         * be told so.
         *
         * @param response The handler of the response
         * @return Whether to tell the request handler: once for the submitted response, and for
         * a response discarded without being submitted because this handler was removed. A
         * refused response is never reported
         */
        private boolean toWritten(OutboundHandler response) {
            return switch (state) {
                case Queued q when q.response() == response -> written(response);
                case Writing w when w.response() == response -> written(response);
                case Finishing f when f.response() == response -> written(response);
                // a response discarded without being submitted, see write
                case Unanswered _, ContinueRequested _ -> removed;
                // already reported, or a refused response
                default -> false;
            };
        }

        private boolean written(OutboundHandler response) {
            state = new Written(response);
            return true;
        }

        /**
         * Submit a response, see {@link ResponseCommand}. On the event loop the command runs
         * inline, so that the caller sees a failure. From another thread it is handed over to the
         * event loop, where a failure is recovered by {@link #giveUpOffLoopWrite}.
         *
         * @param command The command, whose resources this method takes over
         */
        private void submit(ResponseCommand command) {
            EventLoop eventLoop = connection.eventLoop();
            if (eventLoop.inEventLoop()) {
                run(command);
                return;
            }
            // technically state should be volatile for this check, but this is only for sanity anyway
            if (responseStarted()) {
                // the refused response is not written: release what it holds
                discard(command);
                throw new IllegalStateException("Only one response per request");
            }
            try {
                eventLoop.execute(() -> runMoved(command));
            } catch (Throwable t) {
                // the event loop shut down: the command never runs, release what it holds
                discard(command);
                if (endsOnTerminatedLoop(eventLoop, t)) {
                    return;
                }
                throw t;
            }
        }

        /**
         * A response handed over to an event loop that has terminated is never written, and the
         * connection it belongs to is gone without removing this handler, which would report the
         * request done otherwise. Report it done here instead.
         *
         * @param eventLoop The event loop that refused the response
         * @param t         The failure of the hand-over
         * @return Whether the event loop terminated, and the request was reported done
         */
        private boolean endsOnTerminatedLoop(EventLoop eventLoop, Throwable t) {
            if (!(t instanceof RejectedExecutionException) || !eventLoop.isTerminated()) {
                return false;
            }
            try {
                requestHandler.responseWritten(attachment);
            } catch (RuntimeException e) {
                LOG.warn("Failed to clean up a request whose event loop terminated before its response was written", e);
            }
            return true;
        }

        /**
         * Hand a streamed response over to the event loop, whose streaming buffer the body is
         * converted to there.
         *
         * @param response The response
         * @param claimed  The body, claimed on the calling thread
         */
        private void submitClaimed(HttpResponse response, CloseableByteBody claimed) {
            EventLoop eventLoop = connection.eventLoop();
            try {
                eventLoop.execute(() -> runMoved(new ResponseCommand.Streamed(response, claimed)));
            } catch (Throwable t) {
                // the event loop shut down: the caller no longer closes the body
                claimed.close();
                if (endsOnTerminatedLoop(eventLoop, t)) {
                    return;
                }
                throw t;
            }
        }

        /**
         * Run a command that was handed over to the event loop by another thread. The caller is
         * gone: a failure is recovered here, see {@link #giveUpOffLoopWrite}.
         *
         * @param command The command
         */
        private void runMoved(ResponseCommand command) {
            if (responseStarted()) {
                // another response was written for the request meanwhile: this one is refused
                LOG.warn("Only one response per request: a response written from another thread is dropped");
                if (command instanceof ResponseCommand.Streamed streamed) {
                    closeClaimed(streamed, null);
                } else {
                    discard(command);
                }
                return;
            }
            try {
                run(command);
            } catch (Throwable t) {
                if (command instanceof ResponseCommand.Streamed streamed) {
                    // closes nothing once the body was claimed for the response
                    closeClaimed(streamed, t);
                }
                giveUpOffLoopWrite(t);
            }
        }

        /**
         * Run a command on the event loop: decide whether the connection closes after the
         * response, create its outbound handler, and hand that to {@link #write(OutboundHandler)}.
         *
         * @param command The command
         */
        private void run(ResponseCommand command) {
            switch (command) {
                case ResponseCommand.Full full -> writeFull(full);
                case ResponseCommand.Streamed streamed -> writeStreamed(streamed.head(), streamed.body());
                case ResponseCommand.Action action -> write(new ActionOutboundHandler(this, action.action(), action.discard()));
            }
        }

        /**
         * Release what a command that does not run holds.
         *
         * @param command The command
         */
        private static void discard(ResponseCommand command) {
            switch (command) {
                case ResponseCommand.Full full -> {
                    Compressor.Session session = full.compression();
                    try {
                        full.response().release();
                    } finally {
                        if (session != null) {
                            session.discard();
                        }
                    }
                }
                // only a claimed body is handed over
                case ResponseCommand.Streamed streamed -> closeClaimed(streamed, null);
                case ResponseCommand.Action action -> action.discard().run();
            }
        }

        /**
         * Close the body of a streamed response that was claimed on another thread.
         *
         * @param streamed The command
         * @param cause    The failure being handled, or {@code null}
         */
        private static void closeClaimed(ResponseCommand.Streamed streamed, @Nullable Throwable cause) {
            if (streamed.body() instanceof CloseableByteBody claimed) {
                closeQuietly(claimed, cause);
            }
        }

        /**
         * Write a response using the given outbound handler, when ready. Runs on the event loop.
         */
        private void write(OutboundHandler handler) {
            if (responseStarted()) {
                // the refused response is not written: release what it holds
                handler.discardRefused();
                throw new IllegalStateException("Only one response per request");
            }

            if (removed) {
                handler.discardOutbound();
                return;
            }

            if (closeMarked()) {
                // a close may also be marked between the preparation of the response and its
                // installation, e.g. by a graceful shutdown: closeAfterWriteInEventLoop could not
                // add the header to the response then
                boolean marked = false;
                try {
                    handler.markCloseAfterWrite();
                    marked = true;
                } finally {
                    if (!marked) {
                        // the handler is not installed, so nothing else releases what it holds.
                        // The request is not marked as answered: the caller (or
                        // giveUpOffLoopWrite) answers it
                        handler.discardRefused();
                    }
                }
            }

            switch (state) {
                case ContinueRequested c -> {
                    // the 100 Continue goes first, then hands over to the response
                    state = c.current() ? new Writing(handler) : new Queued(handler, c.handler());
                    writeSome();
                }
                case Unanswered _ -> {
                    state = new Queued(handler, null);
                    if (outboundQueue.peek() == this) {
                        if (handler instanceof ActionOutboundHandler action) {
                            action.writeSomeOnOwnStack();
                        } else {
                            writeSome();
                        }
                    }
                }
                case Queued _, Writing _, Finishing _, Written _ -> throw new IllegalStateException("Only one response per request");
            }
        }

        @Override
        public NettyByteBodyFactory byteBodyFactory() {
            return PipeliningServerHandler.this.byteBodyFactory();
        }

        @Override
        public void abort() {
            EventLoop eventLoop = connection.eventLoop();
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(this::abort);
                return;
            }
            if (removed || state instanceof Written) {
                return;
            }
            // the response may be cut: no other response can follow it on this connection.
            // Closing discards the outbound handlers that are left, after the responses
            // written before are flushed
            flushAndClose();
        }

        @Override
        public void runInResponseOrder(Runnable action, Runnable discard) {
            submit(new ResponseCommand.Action(action, discard));
        }

        @Override
        public void writeHeadResponse(HttpResponse response) {
            submit(prepareFull(new DefaultFullHttpResponse(
                response.protocolVersion(),
                response.status(),
                Unpooled.EMPTY_BUFFER,
                response.headers(),
                EmptyHttpHeaders.INSTANCE
            ), true));
        }

        /**
         * Prepare a buffered response on the thread of the writer, where a failure reaches the
         * writer: fix its length headers, prepare the message from the request and the response
         * alone, see {@link #preprocess(HttpResponse, boolean)}, and set up its compression. Only
         * a close marked by the writer is known here: one marked on the event loop is applied by
         * {@link #write(OutboundHandler)}.
         *
         * @param response     The response, released by this method on failure
         * @param headResponse Whether the response answers a {@code HEAD} request, whose
         *                     {@code Content-Length} is the one of the {@code GET} response
         * @return The command, which owns the response and the compression session
         */
        private ResponseCommand.Full prepareFull(FullHttpResponse response, boolean headResponse) {
            try {
                response.headers().remove(HttpHeaderNames.TRANSFER_ENCODING);
                if (canHaveBody(response.status())) {
                    if (!headResponse) {
                        ContentLengthValues.set(response.headers(), response.content().readableBytes());
                    }
                } else {
                    response.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
                }
                boolean close = preprocess(response, connection.eventLoop().inEventLoop() ? closeMarked() : closeRequested);
                // nothing that can fail follows the creation of the session
                Compressor.Session session = response.content().isReadable() ? prepareFullCompression(response) : null;
                return new ResponseCommand.Full(response, session, close);
            } catch (Throwable t) {
                // the response never reached the connection
                response.release();
                throw t;
            }
        }

        /**
         * Write a prepared buffered response: mark the close it decided, and hand its handler
         * over. Runs on the event loop.
         *
         * @param full The command
         */
        private void writeFull(ResponseCommand.Full full) {
            if (full.close()) {
                closeAfterWrite = true;
            }
            // the handler owns the response and the session from here on
            FullOutboundHandler oh = new FullOutboundHandler(this, full.response());
            oh.compressionSession = full.compression();
            write(oh);
        }

        /**
         * Discard the compression session of a handler whose setup failed before it was written.
         *
         * @param handler The handler, or {@code null} if it was not created
         */
        private static void discardCompression(@Nullable OutboundHandler handler) {
            if (handler != null && handler.compressionSession != null) {
                handler.compressionSession.discard();
                handler.compressionSession = null;
            }
        }

        @Override
        public void write(HttpVersion version, HttpResponseStatus status, HttpHeaders headers, ByteBody body) {
            if (body instanceof AvailableByteBody available && !NettyByteBodyFactory.hasTrailers(available)) {
                submit(prepareFull(new DefaultFullHttpResponse(version, status, NettyByteBodyFactory.toByteBuf(available), headers, EmptyHttpHeaders.INSTANCE), false));
            } else {
                write(new DefaultHttpResponse(version, status, headers), body);
            }
        }

        @Override
        public void write(HttpResponse response, ByteBody body) {
            if (body instanceof AvailableByteBody available && !NettyByteBodyFactory.hasTrailers(available)) {
                // the bytes are read and the response is prepared on the calling thread, so that a
                // failure reaches the caller. A buffered body with trailers, e.g. a buffered
                // request body sent back, is streamed: a full response has a Content-Length and
                // would drop them, see writeStreamed
                submit(prepareFull(new DefaultFullHttpResponse(response.protocolVersion(), response.status(), NettyByteBodyFactory.toByteBuf(available), response.headers(), EmptyHttpHeaders.INSTANCE), false));
            } else if (connection.eventLoop().inEventLoop()) {
                run(new ResponseCommand.Streamed(response, body));
            } else {
                // e.g. a relayed response completed on a thread of another client. The body
                // is claimed here, the streaming buffer of the connection is created on its
                // event loop, where it is written
                submitClaimed(response, body.move());
            }
        }

        /**
         * Prepare a streamed response and write it. Runs on the event loop.
         *
         * @param response The response
         * @param body     The body, which the caller still closes if this method fails
         */
        private void writeStreamed(HttpResponse response, ByteBody body) {
            // a body whose trailers are known, e.g. a relayed body that was received fully
            // before it is written, may have a known length. The trailers need the chunked
            // transfer coding: a Content-Length response would drop them
            OptionalLong expectedLength = NettyByteBodyFactory.hasTrailers(body) ? OptionalLong.empty() : body.expectedLength();
            if (expectedLength.isPresent()) {
                response.headers().remove(HttpHeaderNames.TRANSFER_ENCODING);
                if (canHaveBody(response.status())) {
                    ContentLengthValues.set(response.headers(), expectedLength.getAsLong());
                } else {
                    response.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
                }
            } else {
                response.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
                if (canHaveBody(response.status()) && !request.protocolVersion().equals(HttpVersion.HTTP_1_0)) {
                    response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
                } else {
                    // HTTP/1.0 has no chunked coding: the end of the connection ends the body
                    response.headers().remove(HttpHeaderNames.TRANSFER_ENCODING);
                }
            }
            preprocess(response);
            Compressor.Session session = prepareCompressionSession(response, expectedLength.orElse(-1));
            if (session == null && body instanceof FileByteBody file && file.isRegionAvailable() && expectedLength.orElse(0) > 0
                && canHaveBody(response.status()) && canSendFileRegion()) {
                // an uncompressed file goes from the file to the connection, a compressed one is
                // read as a stream
                writeFileRegion(response, file);
                return;
            }
            StreamingOutboundHandler oh;
            try {
                oh = new StreamingOutboundHandler(this, response);
            } catch (Throwable t) {
                if (session != null) {
                    session.discard();
                }
                throw t;
            }
            // the handler owns the session, so that a failure below discards it
            oh.compressionSession = session;
            try {
                StreamingNettyByteBody streaming = byteBodyFactory().toStreaming(body);
                oh.body = streaming;
                oh.writer.attach(streaming.primary(oh.writer));
            } catch (Throwable t) {
                // the handler never reached the connection
                discardCompression(oh);
                throw t;
            }
            write(oh);
        }

        /**
         * Write a response whose body is a range of a file as a {@link FileRegion}, which the
         * transport sends from the file directly to the connection. Runs on the event loop.
         *
         * @param response The response, preprocessed, with the length of the range as its
         *                 {@code Content-Length}
         * @param file     The body, whose range this method claims
         */
        private void writeFileRegion(HttpResponse response, FileByteBody file) {
            FileByteBody.Region region = file.claimRegion();
            DefaultFileRegion fileRegion = new DefaultFileRegion(region.channel(), region.position(), region.length());
            write(new FileRegionOutboundHandler(this, response, fileRegion));
        }

        /**
         * Close a body without letting a failure of its cleanup stop the caller's recovery.
         *
         * @param body  The body
         * @param cause The failure being handled, which keeps a cleanup failure as suppressed, or
         *              {@code null}
         */
        private static void closeQuietly(CloseableByteBody body, @Nullable Throwable cause) {
            try {
                body.close();
            } catch (Throwable closeError) {
                if (cause != null) {
                    cause.addSuppressed(closeError);
                } else {
                    LOG.debug("Failed to close a response body that is not written", closeError);
                }
            }
        }

        /**
         * Give up on a response whose write moved to the event loop and failed there: the
         * caller is gone, so it cannot answer a fallback response.
         * <ul>
         *     <li>If the response was written completely, the failure came from a later response
         *     that the same write ran: it is not this request's. That response may be cut, so the
         *     connection closes once what was written is flushed, which discards it.</li>
         *     <li>If the response was installed, it may be cut: the connection closes, which
         *     discards it and reports it written. A response that failed in its final write has
         *     detached itself already, and is discarded here.</li>
         *     <li>Otherwise the request is answered with a 500 and the connection closes once the
         *     responses before it are written, as for a request the request handler failed to
         *     accept.</li>
         * </ul>
         *
         * @param t The failure
         */
        private void giveUpOffLoopWrite(Throwable t) {
            if (state instanceof Written) {
                LOG.warn("Failed to write a response that followed a response written from another thread: {}", t.getMessage(), t);
                // the responses written so far still go out before the connection is closed: a
                // close right after the flush would drop what the socket has not taken yet. The
                // failed response stays installed until then, which keeps the responses after it
                // queued, and the close discards it
                flushAndClose();
                return;
            }
            LOG.warn("Failed to write the response: {}", t.getMessage(), t);
            requestHandler.responseFailed(attachment, t);
            switch (state) {
                case Finishing f -> {
                    // the close only discards the current and the queued handlers
                    f.response().discardOutbound();
                    flushAndClose();
                }
                case Queued _, Writing _, Written _ -> flushAndClose();
                case Unanswered _, ContinueRequested _ -> rejectUnaccepted(this);
            }
        }

        @Override
        public void skipCompression() {
            skipCompression = true;
        }

        /**
         * Set up the compression of a buffered response with a body. Safe on any thread: it reads
         * only the request, the response and the configuration.
         *
         * @param response The response
         * @return The session, or {@code null} if the response is not compressed
         */
        private Compressor. @Nullable Session prepareFullCompression(FullHttpResponse response) {
            if (compressor == null || skipCompression) {
                return null;
            }
            return compressor.prepare(connection.ctx(), request, response, response.content().readableBytes());
        }

        /**
         * Set up the compression of a streamed response, and switch its headers to the chunked
         * transfer coding if it is compressed.
         *
         * @param response      The response
         * @param contentLength The length of the body, or {@code -1} if it is not known
         * @return The session, owned by the caller, or {@code null} if the response is not compressed
         */
        private Compressor. @Nullable Session prepareCompressionSession(HttpResponse response, long contentLength) {
            if (compressor == null || skipCompression) {
                return null;
            }
            Compressor.Session compressionSession = compressor.prepare(connection.ctx(), request, response, contentLength);
            // if content-length and transfer-encoding are unset, we will close anyway.
            // if this is a full response, there's special handling below in OutboundHandler
            if (compressionSession != null && !(response instanceof FullHttpResponse) && response.headers().contains(HttpHeaderNames.CONTENT_LENGTH)) {
                response.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
                response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
            }
            return compressionSession;
        }
    }

    private abstract class OutboundHandler {
        /**
         * {@link OutboundAccessImpl} that created this handler, for metadata access.
         */
        final OutboundAccessImpl outboundAccess;
        /**
         * The connection of the response.
         */
        final ConnectionContext connection;

        Compressor. @Nullable Session compressionSession;

        private OutboundHandler(OutboundAccessImpl outboundAccess) {
            this.outboundAccess = outboundAccess;
            this.connection = outboundAccess.connection;
        }

        /**
         * Signal to the {@link RequestHandler} that this response is done, so that it can clean up
         * the request. This is idempotent: the request handler sees exactly one call per response,
         * no matter how many times this method is called, and none for a refused response.
         */
        final void markResponseWritten() {
            if (outboundAccess.toWritten(this)) {
                requestHandler.responseWritten(outboundAccess.attachment);
            }
        }

        /**
         * Hand over the connection: this response issues its final write and is no longer the
         * current handler.
         */
        final void detach() {
            outboundHandler = null;
            outboundAccess.toFinishing(this);
        }

        final boolean shouldCloseAfterContent(boolean last) {
            return last && (outboundAccess.closeMarked() || (shuttingDown && outboundQueue.isEmpty()));
        }

        protected final void writeCompressing(HttpContent content, @SuppressWarnings("SameParameterValue") boolean flush, boolean last) {
            if (this.compressionSession == null) {
                writePotentialEnd(content, flush, shouldCloseAfterContent(last));
            } else {
                // slow path
                writeCompressing0(content, flush, last);
            }
        }

        void writePotentialEnd(Object content, boolean flush, boolean close) {
            boolean last = content instanceof LastHttpContent;
            boolean record = outboundAccess.jfrEvent != null && last;
            if (last) {
                outboundAccess.finalWriteIssued = true;
            }
            boolean keep = last && outboundAccess.recordFinalWrite;
            ChannelPromise recorded = null;
            if (keep) {
                // stored before the write is submitted: a write that fails inline closes the
                // connection before write() returns, and the close must see the pending write
                recorded = connection.ctx().newPromise();
                outboundAccess.finalWrite = recorded;
            }
            if (!last) {
                writeIntermediate(content, flush, close);
                return;
            }
            // the recorded promise is the promise of the write, so that it completes before the
            // listeners that the write adds, e.g. the one that closes the connection
            ChannelFuture future = write(content, flush, close, record, recorded);
            if (record) {
                future.addListener((ChannelFutureListener) f -> {
                    Http1RequestEvent jfrEvent = Objects.requireNonNull(outboundAccess.jfrEvent);
                    jfrEvent.end();
                    if (jfrEvent.shouldCommit()) {
                        jfrEvent.populateChannel(connection.channel());
                        jfrEvent.populateRequest(outboundAccess.request);
                        jfrEvent.commit();
                    }
                });
            }
        }

        /**
         * Write a part of the response before its final write. A part of a recorded response, see
         * {@link OutboundAccess#recordFinalWrite()}, can fail without closing the connection: its
         * failure is the failure of the response.
         */
        final void writeIntermediate(Object content, boolean flush, boolean close) {
            boolean watch = outboundAccess.recordFinalWrite;
            ChannelFuture future = write(content, flush, close, watch);
            if (watch) {
                future.addListener((ChannelFutureListener) f -> {
                    if (!f.isSuccess()) {
                        requestHandler.responseFailed(outboundAccess.attachment, f.cause());
                    }
                });
            }
        }

        private void writeCompressing0(HttpContent content, boolean flush, boolean last) {
            Compressor.Session compressionSession = Objects.requireNonNull(this.compressionSession);
            compressionSession.push(content.content());
            if (last) {
                compressionSession.finish();
            }
            if (content instanceof HttpResponse hr) {
                assert last;

                compressionSession.fixContentLength(hr);

                // this can happen in FullHttpResponse, just send the full body.
                writeIntermediate(new DefaultHttpResponse(hr.protocolVersion(), hr.status(), hr.headers()), false, false);
            }
            boolean close = shouldCloseAfterContent(last);
            ByteBuf toSend = compressionSession.poll();
            // send the compressed buffer with the flags.
            if (toSend == null) {
                if (last) {
                    HttpHeaders trailingHeaders = ((LastHttpContent) content).trailingHeaders();
                    writePotentialEnd(trailingHeaders.isEmpty() ? LastHttpContent.EMPTY_LAST_CONTENT : new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER, trailingHeaders), flush, close);
                } else if (flush || close) {
                    // not sure if this can actually happen, but we need to forward a flush/close
                    writeIntermediate(new DefaultHttpContent(Unpooled.EMPTY_BUFFER), flush, close);
                } // else just don't send anything
            } else {
                if (last) {
                    writePotentialEnd(new DefaultLastHttpContent(toSend, ((LastHttpContent) content).trailingHeaders()), flush, close);
                } else {
                    writeIntermediate(new DefaultHttpContent(toSend), flush, close);
                }
            }
        }

        /**
         * Write some data to the channel.
         */
        abstract void writeSome();

        /**
         * The connection will be closed after this response. Add the {@code connection} header to
         * the response message, unless it has been sent already.
         */
        abstract void markCloseAfterWrite();

        /**
         * Discard the remaining data.
         */
        void discardOutbound() {
            Compressor.Session compressionSession = this.compressionSession;
            if (compressionSession != null) {
                compressionSession.discard();
            }
        }

        /**
         * Release the data of this response, which is refused because another response was
         * written for the request already. Unlike {@link #discardOutbound()}, the request is not
         * marked as answered: the response that was accepted does that.
         */
        void discardRefused() {
            Compressor.Session compressionSession = this.compressionSession;
            if (compressionSession != null) {
                compressionSession.discard();
            }
        }
    }

    /**
     * Handler that writes a 100 CONTINUE response and then proceeds with the handler of the
     * response, once one is submitted, see {@link OutboundAccessImpl#pendingResponse()}.
     */
    final class ContinueOutboundHandler extends OutboundHandler {
        // there is no HTTP/1.0 equivalent: HttpUtil.is100ContinueExpected is always false for
        // HTTP/1.0, so a continue response is never requested for that version.
        static final FullHttpResponse CONTINUE_11 =
            new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE, Unpooled.EMPTY_BUFFER);

        private boolean written = false;

        private ContinueOutboundHandler(OutboundAccessImpl outboundAccess) {
            super(outboundAccess);
        }

        @Override
        void writeSome() {
            if (!written) {
                write(CONTINUE_11, true, false, false);
                written = true;
            }
            OutboundHandler next = outboundAccess.pendingResponse();
            if (next != null) {
                outboundHandler = next;
            }
        }

        @Override
        void markCloseAfterWrite() {
            OutboundHandler next = outboundAccess.pendingResponse();
            if (next != null) {
                next.markCloseAfterWrite();
            }
        }

        @Override
        void discardOutbound() {
            super.discardOutbound();
            // discarding the response moves it on from pending, so it is discarded once
            OutboundHandler next = outboundAccess.pendingResponse();
            if (next != null) {
                next.discardOutbound();
            }
        }
    }

    /**
     * Handler that runs an action in place of a response, once the responses before it are
     * written. It stays the current handler afterwards, so that no later response is written.
     */
    private final class ActionOutboundHandler extends OutboundHandler {
        private final Runnable action;
        private final Runnable discard;
        private boolean done = false;
        /**
         * {@code true} if the action threw: the request still has to be cleaned up.
         */
        private boolean failed = false;
        /**
         * {@code true} while the action may run: not on the call stack of the write of another
         * request, whose context would be visible to the action.
         */
        private boolean onOwnStack = false;
        private boolean scheduled = false;

        ActionOutboundHandler(OutboundAccessImpl outboundAccess, Runnable action, Runnable discard) {
            super(outboundAccess);
            this.action = action;
            this.discard = discard;
        }

        @Override
        void writeSome() {
            if (done) {
                return;
            }
            if (shuttingDown) {
                // the connection closes instead of being handed over: tell the client. Closing
                // runs the discard callback
                DefaultFullHttpResponse response = new DefaultFullHttpResponse(
                    HttpVersion.HTTP_1_1, HttpResponseStatus.SERVICE_UNAVAILABLE, Unpooled.EMPTY_BUFFER);
                response.headers().set(HttpHeaderNames.CONTENT_LENGTH, HttpHeaderValues.ZERO);
                outboundAccess.closeAfterWrite = true;
                outboundAccess.preprocess(response);
                writePotentialEnd(response, true, false);
                flushAndClose();
                return;
            }
            if (!onOwnStack) {
                if (!scheduled) {
                    scheduled = true;
                    connection.eventLoop().execute(() -> {
                        scheduled = false;
                        writeSomeOnOwnStack();
                    });
                }
                return;
            }
            done = true;
            try {
                action.run();
            } catch (Throwable e) {
                // no other response can take the place of the action. Closing the connection runs
                // the discard callback and cleans the request up
                LOG.warn("Failed to run the action that takes the place of a response, closing the connection", e);
                failed = true;
                try {
                    requestHandler.responseFailed(outboundAccess.attachment, e);
                } catch (Throwable t) {
                    // the connection is closed in any case
                    LOG.warn("Failed to report a failed response", t);
                }
                if (removed) {
                    // the action removed this handler already, so the close does not reach it
                    discardOnRemoval(this);
                    requiredCtx().channel().close();
                } else {
                    flushAndClose();
                }
            }
        }

        /**
         * Write what is possible, including this action if it is its turn. Called from the request
         * of the action or from a new event loop task, not from the write of another request.
         */
        void writeSomeOnOwnStack() {
            onOwnStack = true;
            try {
                PipeliningServerHandler.this.writeSome();
            } finally {
                onOwnStack = false;
            }
        }

        @Override
        void markCloseAfterWrite() {
            // the action owns the connection
        }

        @Override
        void discardOutbound() {
            super.discardOutbound();
            if (outboundHandler == this) {
                // nothing is in flight anymore, e.g. for a graceful shutdown
                outboundHandler = null;
            }
            if (!done || failed) {
                done = true;
                failed = false;
                try {
                    discard.run();
                } finally {
                    // the action did not run, or not to its end: the request is done with
                    markResponseWritten();
                }
            }
        }

        @Override
        void discardRefused() {
            super.discardRefused();
            discard.run();
        }
    }

    /**
     * Handler that writes a {@link FullHttpResponse}.
     */
    private final class FullOutboundHandler extends OutboundHandler {
        private final FullHttpResponse message;
        private boolean written = false;

        FullOutboundHandler(OutboundAccessImpl outboundAccess, FullHttpResponse message) {
            super(outboundAccess);
            this.message = message;
        }

        @Override
        void markCloseAfterWrite() {
            if (!written) {
                addConnectionClose(message);
            }
        }

        @Override
        @SuppressWarnings("java:S1181") // a compression provider may fail with an Error, e.g. a native one that cannot link; the connection must still close
        void writeSome() {
            written = true;
            try {
                writeCompressing(message, true, true);
            } catch (RuntimeException | Error e) {
                // the compression session took the body and released it, so message must not be released again
                // record the failure first: marking the response written completes its callbacks
                requestHandler.responseFailed(outboundAccess.attachment, e);
                outboundHandler = null;
                try {
                    super.discardOutbound();
                } finally {
                    // also if the session fails to discard its output: the request is answered
                    // and the connection closes
                    markResponseWritten();
                    LOG.warn("Failed to compress the response. The error cannot be forwarded to the client.", e);
                    // the responses written before this one still go out
                    flushAndClose();
                }
                return;
            }
            outboundHandler = null;
            markResponseWritten();
            PipeliningServerHandler.this.writeSome();
        }

        @Override
        void discardOutbound() {
            super.discardOutbound();
            outboundHandler = null;
            try {
                // pretend we wrote to clean up resources
                markResponseWritten();
            } finally {
                // the cleanup of the request may fail: the response is released anyway. A
                // message whose write failed was released by the write
                if (!written) {
                    message.release();
                }
            }
        }

        @Override
        void discardRefused() {
            super.discardRefused();
            message.release();
        }
    }

    /**
     * Handler that writes a response whose body is a {@link FileRegion}: the head, the region,
     * which the transport sends from the file directly to the connection, and, once the region
     * is sent, the end of the response. The head carries the length of the region, so the region
     * is written as it is. The response stays the current one until the region is sent.
     */
    private final class FileRegionOutboundHandler extends OutboundHandler {
        private final HttpResponse message;
        private final FileRegion region;
        private boolean written = false;
        private long lastTransferred = -1;
        private long lastProgress = -1;
        private long lastPending = -1;

        FileRegionOutboundHandler(OutboundAccessImpl outboundAccess, HttpResponse message, FileRegion region) {
            super(outboundAccess);
            this.message = message;
            this.region = region;
        }

        @Override
        void markCloseAfterWrite() {
            if (!written) {
                addConnectionClose(message);
            }
        }

        @Override
        void writeSome() {
            if (written) {
                // the region is still being sent: this response stays the current one until
                // then, so that a graceful shutdown waits for it and the responses behind it wait
                return;
            }
            // from here on the channel owns the region: a write that fails releases it
            written = true;
            writeIntermediate(message, false, false);
            ChannelFuture future = write(region, true, false, true);
            // the idle check counts progress from here on, see progressedSinceLastCheck
            progressedSinceLastCheck();
            future.addListener((ChannelFutureListener) this::regionSent);
        }

        /**
         * The region was sent, or failed: end the response, or give up on it. Runs on the event
         * loop.
         *
         * @param future The future of the write of the region
         */
        private void regionSent(ChannelFuture future) {
            if (outboundAccess.state instanceof Written w && w.response() == this) {
                // discarded meanwhile, e.g. because the connection closed
                return;
            }
            if (!future.isSuccess()) {
                Throwable cause = future.cause();
                requestHandler.responseFailed(outboundAccess.attachment, cause);
                if (!future.channel().isActive() || cause instanceof IOException) {
                    // the client went away during the download, e.g. a cancelled download or a
                    // player that seeks with range requests. The connection may not be reported
                    // inactive yet: a close fails the pending writes first
                    LOG.debug("The connection closed while a file response was sent", cause);
                } else {
                    LOG.warn("Failed to send a file response after some of it was written. The response ends abruptly.", cause);
                }
                outboundHandler = null;
                markResponseWritten();
                flushAndClose();
                return;
            }
            // the end of the response decides the close now, e.g. after a graceful shutdown that
            // started while the region was sent
            writePotentialEnd(LastHttpContent.EMPTY_LAST_CONTENT, true, shouldCloseAfterContent(true));
            outboundHandler = null;
            markResponseWritten();
            PipeliningServerHandler.this.writeSome();
        }

        /**
         * Whether the transport sent some of the region since the last call.
         *
         * @return {@code true} iff the transfer progressed
         */
        boolean progressedSinceLastCheck() {
            long transferred = region.transferred();
            ChannelOutboundBuffer buffer = connection.channel().unsafe().outboundBuffer();
            long progress = buffer == null ? 0 : buffer.currentProgress();
            long pending = buffer == null ? 0 : buffer.totalPendingWriteBytes();
            boolean progressed = transferred != lastTransferred || progress != lastProgress || pending != lastPending;
            lastTransferred = transferred;
            lastProgress = progress;
            lastPending = pending;
            return progressed;
        }

        @Override
        void discardOutbound() {
            super.discardOutbound();
            outboundHandler = null;
            try {
                // pretend we wrote to clean up resources
                markResponseWritten();
            } finally {
                if (!written) {
                    region.release();
                }
            }
        }

        @Override
        void discardRefused() {
            super.discardRefused();
            region.release();
        }
    }

    /**
     * Handler that writes a {@link StreamedHttpResponse}. The body signals are handled by a
     * {@link StreamingResponseWriter}; this handler is its HTTP/1 {@link StreamingResponseWriter.Sink}:
     * it queues behind the responses before it, writes the initial message and the content
     * messages, and reports consumption while the channel is writable.
     */
    private final class StreamingOutboundHandler extends OutboundHandler implements StreamingResponseWriter.Sink {
        final StreamingResponseWriter writer = new StreamingResponseWriter(connection.eventLoop(), this, connection.alloc());
        @Nullable
        private HttpResponse initialMessage;
        /**
         * The body, for its trailers. The body completes its trailers before it completes the
         * writer.
         */
        @Nullable
        private StreamingNettyByteBody body;

        StreamingOutboundHandler(OutboundAccessImpl outboundAccess, HttpResponse initialMessage) {
            super(outboundAccess);
            if (initialMessage instanceof FullHttpResponse) {
                throw new IllegalArgumentException("Cannot have a full response as the initial message of a streaming response");
            }
            this.initialMessage = Objects.requireNonNull(initialMessage, "initialMessage");
        }

        @Override
        void markCloseAfterWrite() {
            HttpResponse message = this.initialMessage;
            if (message != null) {
                addConnectionClose(message);
            }
        }

        @Override
        void writeSome() {
            // this handler is the current outbound handler now
            writer.open();
            writer.onWritable();
        }

        @Override
        public void open() {
            writeIntermediate(Objects.requireNonNull(initialMessage), false, false);
            initialMessage = null;
        }

        @Override
        @SuppressWarnings("java:S1181") // a compression provider may fail with an Error, e.g. a native one that cannot link; the response must still fail
        public void write(ByteBuf data, boolean last) {
            if (outboundAccess.state instanceof Written w && w.response() == this) {
                // the response was discarded while it wrote an earlier piece, e.g. because the
                // connection closed under it, which also finished its compression session. A
                // piece the writer had queued still follows: nothing takes it, so release it
                data.release();
                return;
            }
            if (!last) {
                try {
                    writeCompressing(new DefaultHttpContent(data), true, false);
                } catch (RuntimeException | Error e) {
                    // the compression session took the piece and released it
                    fail(e);
                }
                return;
            }
            LastHttpContent content;
            try {
                content = lastContent(data);
            } catch (IllegalArgumentException e) {
                // trailers that are not valid: the response cannot end properly
                data.release();
                fail(e);
                return;
            }
            detach();
            try {
                writeCompressing(content, true, true);
            } catch (RuntimeException | Error e) {
                // the compression session took the last piece and released it
                fail(e);
                return;
            }
            writer.markResponseWritten();
            PipeliningServerHandler.this.writeSome();
        }

        @Override
        public boolean canMergeLast() {
            // Keep QUIC's separate data and trailer writes: its HTTP object codec may complete
            // the data promise before it has submitted the trailing headers.
            return !quic;
        }

        @Override
        public boolean isWritable() {
            return connection.channel().isWritable();
        }

        @Override
        public void fail(Throwable t) {
            requestHandler.responseFailed(outboundAccess.attachment, t);
            if (LOG.isWarnEnabled()) {
                if (initialMessage == null) {
                    LOG.warn("The streamed response body failed after some of it was written. The error cannot be forwarded to the client, and the response ends abruptly.", t);
                } else {
                    LOG.warn("The streamed response body failed before the response was written. The error cannot be forwarded to the client.", t);
                }
            }
            // detach the handler before discarding it, so that the discard does not happen a
            // second time when the pipeline is torn down, and so that a reentrant onNext/onError
            // triggered by the discard does not act on a response that is already done.
            detach();
            try {
                // this releases the resources of the failed response (the compression session and the
                // remaining data of the body) and cleans up the request exactly once.
                discardOutbound();
            } finally {
                // the response is cut, also if the body fails to discard what is left of it: the
                // data written so far still goes out before the connection is closed
                flushAndClose();
            }
        }

        @Override
        public void responseWritten() {
            // a refused response is not reported, see OutboundAccessImpl#toWritten
            markResponseWritten();
        }

        /**
         * The message that ends the response, with the trailers of the body when it carries any.
         * The HTTP/1 encoder only sends trailers in chunked mode: a body with trailers has no
         * expected length, or its known length is ignored, so its response is chunked.
         *
         * @param content The final bytes, possibly empty. Released or taken over, unless the
         *                trailers are not valid
         * @return The last content
         * @throws IllegalArgumentException if the trailers are not valid
         */
        private LastHttpContent lastContent(ByteBuf content) {
            HttpHeaders trailers = body == null ? null : NettyByteBodyFactory.trailersToSend(body);
            if (!content.isReadable()) {
                content.release();
                return trailers == null ? LastHttpContent.EMPTY_LAST_CONTENT : new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER, trailers);
            }
            return trailers == null ? new DefaultLastHttpContent(content) : new DefaultLastHttpContent(content, trailers);
        }

        @Override
        void discardOutbound() {
            try {
                super.discardOutbound();
            } finally {
                // the body is let go also if the compression session fails to discard its output.
                // this is safe because:
                // - allowDiscard() may trigger onComplete/onError, but by now the writer is done, so
                //   they do not write anything
                // - the writer only forwards the first responseWritten, so a response that already
                //   reported an error is not cleaned up twice
                try {
                    writer.dispose();
                } finally {
                    // the cleanup of the request may fail: the body is released and cancelled anyway
                    writer.allowDiscard();
                    outboundHandler = null;
                }
            }
        }

        @Override
        void discardRefused() {
            super.discardRefused();
            // the refused response does not answer the request: the writer reports it written,
            // but its handler is not the submitted one, so the request handler is not told
            writer.execute(() -> {

                writer.dispose();
                writer.allowDiscard();
            });
        }
    }

    /**
     * The state of the response to a request, held by {@link OutboundAccessImpl} and changed only
     * on the event loop. The transitions are:
     * <pre>
     * Unanswered ──100 Continue──▶ ContinueRequested(queued) ──head of queue──▶ ContinueRequested(current)
     *     │                              │                                            │
     *  response                       response                                     response
     *     ▼                              ▼                                            │
     * Queued ──────────head of queue──▶ Writing ◀───────────────────────────────────────┘
     *     │                              │    └──final write──▶ Finishing
     *     └──discarded──▶ Written ◀──────┴──────────────────────────┘
     * </pre>
     * A response that runs an action in place of a response stays {@link Writing} once the action
     * ran. A response handed over after this handler was removed is discarded without being
     * submitted, and the state does not change.
     */
    private sealed interface ResponseState permits Unanswered, ContinueRequested, Queued, Writing, Finishing, Written {
    }

    /**
     * No response was submitted, the request waits in the queue.
     */
    private record Unanswered() implements ResponseState {
        static final Unanswered INSTANCE = new Unanswered();
    }

    /**
     * A {@code 100 Continue} was requested, but no response was submitted.
     *
     * @param handler The handler of the {@code 100 Continue}
     * @param current Whether the handler is the current one, rather than queued
     */
    private record ContinueRequested(ContinueOutboundHandler handler, boolean current) implements ResponseState {
    }

    /**
     * A response was submitted, and waits in the queue for the responses before it.
     *
     * @param response        The handler of the response
     * @param continueHandler The handler of a {@code 100 Continue} that goes first, or {@code null}
     */
    private record Queued(OutboundHandler response, @Nullable ContinueOutboundHandler continueHandler) implements ResponseState {
        /**
         * @return The handler that is written first
         */
        OutboundHandler firstHandler() {
            ContinueOutboundHandler first = continueHandler;
            return first == null ? response : first;
        }
    }

    /**
     * The response is the current one: it is written, or the {@code 100 Continue} before it.
     *
     * @param response The handler of the response
     */
    private record Writing(OutboundHandler response) implements ResponseState {
    }

    /**
     * The response issued its final write and is no longer the current one, but it is not
     * reported written yet.
     *
     * @param response The handler of the response
     */
    private record Finishing(OutboundHandler response) implements ResponseState {
    }

    /**
     * The response is done: written, failed or discarded, and reported to the request handler.
     *
     * @param response The handler of the response
     */
    private record Written(OutboundHandler response) implements ResponseState {
    }

    /**
     * A response, as an immutable command. The {@link OutboundAccessImpl} builds it on the
     * calling thread, where everything that can fail with an error for the caller happens:
     * reading or claiming the body and, for a buffered response, preparing its message from the
     * request and the response alone and setting up its compression. The command runs on the
     * event loop, inline when the caller is on it: there a close marked on the event loop is
     * applied, the outbound handler is created and the response takes its place in the queue, see
     * {@link OutboundAccessImpl#run}.
     */
    private sealed interface ResponseCommand {
        /**
         * A response with a buffered body, also the empty one of a {@code HEAD} request. The
         * command owns the response and the session until it runs, or is discarded when it does
         * not.
         *
         * @param response    The response, prepared from the request and the response alone
         * @param compression The compression session, or {@code null} if it is not compressed
         * @param close       Whether the connection closes after the response, as decided from the
         *                    request, the response and a close the writer marked
         */
        record Full(FullHttpResponse response, Compressor. @Nullable Session compression, boolean close) implements ResponseCommand {

        }

        /**
         * A response with a streamed body.
         *
         * @param head The response head
         * @param body The body: claimed when the command was handed over from another thread,
         *             else still closed by the caller if the command fails
         */
        record Streamed(HttpResponse head, ByteBody body) implements ResponseCommand {
        }

        /**
         * An action that runs in place of a response, see {@link OutboundAccess#runInResponseOrder}.
         *
         * @param action  The action
         * @param discard Run instead of the action if it never runs, or after it if it throws
         */
        record Action(Runnable action, Runnable discard) implements ResponseCommand {
        }
    }

}
