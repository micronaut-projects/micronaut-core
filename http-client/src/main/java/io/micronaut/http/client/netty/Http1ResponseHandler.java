/*
 * Copyright 2017-2024 original authors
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

import io.micronaut.buffer.netty.NettyReadBufferFactory;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.ResponseClosedException;
import io.micronaut.http.client.exceptions.UnprocessedRequestException;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.micronaut.http.netty.body.StreamingNettyByteBody;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.socket.ChannelOutputShutdownException;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Inbound message handler for the HTTP/1.1 client. Also used for HTTP/2 and /3 through message
 * translators.
 * <p>
 * The handler is installed once per connection (or per HTTP/2 stream) and stays in the pipeline.
 * Each request is started with {@link #startRequest(ResponseListener)}, which sets the listener
 * for the response. Once the response is fully received (or failed), the handler returns to the
 * {@link Idle} state, in which it behaves like an absent handler: inbound messages, exceptions
 * and the inactive event are passed on to the next handler in the pipeline.
 *
 * @author Jonas Konrad
 * @since 4.7.0
 */
@Internal
final class Http1ResponseHandler extends SimpleChannelInboundHandlerInstrumented<HttpObject> {
    /**
     * A response body that is abandoned before it ended is drained so that the connection can be
     * reused. Beyond this many bytes, the rest of the body is not drained.
     */
    private static final long DISCARD_BYTE_LIMIT = 64L * 1024;
    /**
     * A response body that is abandoned before it ended is drained for at most this long.
     */
    private static final long DISCARD_TIME_LIMIT_MILLIS = 5000;
    /**
     * After a write failed, the response is awaited for at most this long. It must have arrived
     * already: a peer that caused the failure is gone, so reading runs into the end of the
     * connection at once. The limit is for a failure that leaves the peer connected.
     */
    private static final long WRITE_FAILURE_TIME_LIMIT_MILLIS = 1000;
    /**
     * After a write failed, the consumer of the response body may pause the reads for at most this
     * long, like with the default read timeout, but also if that is disabled.
     */
    private static final long WRITE_FAILURE_PAUSE_LIMIT_MILLIS = 10_000;

    private ReaderState<?> state;
    @Nullable
    private ChannelHandlerContext ctx;
    /**
     * The listener of the request in progress, {@code null} while {@link Idle}.
     */
    @Nullable
    private ResponseListener listener;
    /**
     * The failure of a write of the request in progress, after which the connection is only read
     * for the response that the server may have sent before, see {@link #outputShutdown}.
     */
    @Nullable
    private Throwable writeFailure;
    @Nullable
    private ScheduledFuture<?> writeFailureTimeLimit;

    /**
     * Create a handler that is installed once and serves any number of sequential requests, each
     * started with {@link #startRequest(ResponseListener)}.
     */
    public Http1ResponseHandler() {
        super(false);
        state = Idle.INSTANCE;
    }

    /**
     * Create a handler that immediately expects the response for one request.
     *
     * @param listener The listener for that response
     */
    public Http1ResponseHandler(ResponseListener listener) {
        super(false);
        this.listener = listener;
        state = new BeforeResponse(listener);
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        this.ctx = ctx;
        if (state != Idle.INSTANCE) {
            ctx.read();
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        this.ctx = null;
    }

    /**
     * Start expecting the response of a request. Must be called on the event loop, while no
     * other request is in progress. The {@link PropagatedContext} bound on the calling thread is
     * used for all inbound messages of the response.
     *
     * @param listener The listener for the response
     */
    void startRequest(ResponseListener listener) {
        ChannelHandlerContext context = this.ctx;
        if (context == null) {
            throw new IllegalStateException("Not added to a channel");
        }
        if (!context.executor().inEventLoop()) {
            throw new IllegalStateException("Not on event loop");
        }
        if (state != Idle.INSTANCE) {
            throw new IllegalStateException("A request is already in progress");
        }
        setPropagatedContext(PropagatedContext.getOrEmpty());
        this.listener = listener;
        state = new BeforeResponse(listener);
        context.read();
    }

    /**
     * @return {@code true} iff no request is in progress
     */
    boolean isIdle() {
        return state == Idle.INSTANCE;
    }

    @Override
    protected void channelReadInstrumented(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
        if (state == Idle.INSTANCE) {
            // behave like an absent handler
            ctx.fireChannelRead(msg);
            return;
        }
        if (msg.decoderResult().isFailure()) {
            ReferenceCountUtil.release(msg);
            exceptionCaught(ctx, msg.decoderResult().cause());
            return;
        }
        // the state takes ownership of the message, but only of the kind it expects. Anything else
        // is out of order, e.g. an HTTP/2 DATA frame before the HEADERS frame, and is released here
        boolean expectResponse = state instanceof BeforeResponse;
        if (expectResponse ? !(msg instanceof HttpResponse) : !(msg instanceof HttpContent)) {
            ReferenceCountUtil.release(msg);
            exceptionCaught(ctx, new HttpClientException(expectResponse ?
                "Received response content before the response headers" :
                "Received response headers before the end of the response content"));
            return;
        }

        //noinspection unchecked,rawtypes
        ((ReaderState) state).read(ctx, msg);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        state.channelReadComplete(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        state.channelInactive(ctx);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (cause instanceof ChannelOutputShutdownException && outputShutdown(cause)) {
            return;
        }
        state.exceptionCaught(ctx, cause);
    }

    /**
     * Writing the request failed, but the connection is still open for reading. A server that
     * answers without reading the whole request and closes the connection, e.g. with a
     * {@code 413}, makes the write fail although its response arrived (RFC 9112 section 9.5 and
     * 9.6). So what the connection still holds is read before the request fails: a response goes
     * to the listener as usual, and the request fails with the failure of the write if there is
     * none.
     *
     * @param failure The failure. That of the write is the cause of a
     *                {@link ChannelOutputShutdownException}
     * @return {@code false} if this is an ordinary failure to the request in progress, or if there
     * is no request in progress
     */
    boolean outputShutdown(Throwable failure) {
        ResponseListener current = this.listener;
        ChannelHandlerContext context = this.ctx;
        if (current == null || context == null) {
            return false;
        }
        if (writeFailure != null) {
            // another part of the same request
            return true;
        }
        if (!current.outputShutdown()) {
            return false;
        }
        Throwable cause = failure instanceof ChannelOutputShutdownException ? failure.getCause() : null;
        writeFailure = cause == null ? failure : cause;
        if (isAwaitingResponse(state)) {
            writeFailureTimeLimit = context.executor().schedule(() -> {
                Throwable unanswered = writeFailure;
                if (unanswered != null && isAwaitingResponse(state)) {
                    state.exceptionCaught(context, unanswered);
                }
            }, WRITE_FAILURE_TIME_LIMIT_MILLIS, TimeUnit.MILLISECONDS);
        } else if (state instanceof UnbufferedContent content) {
            content.readAhead();
        }
        return true;
    }

    private static boolean isAwaitingResponse(ReaderState<?> state) {
        return state instanceof BeforeResponse || state instanceof DiscardingInterimContent;
    }

    /**
     * Fail the response whose body is being read, if any, because the TLS connection to the server
     * ended without {@code close_notify}. Must be called before the codec sees the end of the
     * connection, on which it would end a body without {@code Content-Length} or chunked encoding
     * successfully.
     */
    void tlsCutOff() {
        ChannelHandlerContext context = this.ctx;
        if (context != null && (state instanceof BufferedContent || state instanceof UnbufferedContent || state instanceof DiscardingContent)) {
            exceptionCaught(context, new ResponseClosedException("Connection closed without a TLS close_notify before the response body was received completely", true));
        }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        ResponseListener current = this.listener;
        if (current != null) {
            current.writabilityChanged(ctx);
        }
        ctx.fireChannelWritabilityChanged();
    }

    /**
     * The failure of a body whose response arrived: a read timeout says so, so that it is not
     * taken for a timeout while the response was awaited, and a stream reset that claims the
     * request was not processed (HTTP/2 {@code REFUSED_STREAM}, HTTP/3
     * {@code H3_REQUEST_REJECTED}) is a body cut off, since the server did respond.
     *
     * @param cause The failure while the body was read
     * @return The failure of the body
     */
    private static Throwable bodyFailure(Throwable cause) {
        if (cause instanceof io.netty.handler.timeout.ReadTimeoutException) {
            return ReadTimeoutException.BODY_TIMEOUT_EXCEPTION;
        }
        if (cause instanceof UnprocessedRequestException) {
            return new ResponseClosedException("Stream reset by the server after the response headers", true).initCause(cause);
        }
        return cause;
    }

    /**
     * @return The failure of a response whose headers were received, but whose body was cut off
     * by the connection closing
     */
    private static ResponseClosedException closedDuringBody() {
        return new ResponseClosedException("Connection closed before the response body was received completely", true);
    }

    private void transitionToState(ChannelHandlerContext ctx, ReaderState<?> fromState, ReaderState<?> nextState) {
        if (!ctx.executor().inEventLoop()) {
            throw new IllegalStateException("Not on event loop");
        }
        if (state != fromState) {
            throw new IllegalStateException("Wrong source state");
        }
        fromState.leave(ctx);
        state = nextState;
        ScheduledFuture<?> timeLimit = writeFailureTimeLimit;
        if (timeLimit != null && !isAwaitingResponse(nextState)) {
            writeFailureTimeLimit = null;
            timeLimit.cancel(false);
        }
        if (nextState == Idle.INSTANCE) {
            // the request is done. The listener is notified by the caller, after which the next
            // request may start on this handler
            this.listener = null;
            this.writeFailure = null;
            setPropagatedContext(PropagatedContext.empty());
        }
    }

    private abstract static sealed class ReaderState<M extends HttpObject> {
        abstract void read(ChannelHandlerContext ctx, M msg);

        void channelReadComplete(ChannelHandlerContext ctx) {
            ctx.read();
        }

        abstract void exceptionCaught(ChannelHandlerContext ctx, Throwable cause);

        void channelInactive(ChannelHandlerContext ctx) {
            exceptionCaught(ctx, new ResponseClosedException("Connection closed before response was received"));
        }

        void leave(ChannelHandlerContext ctx) {
        }
    }

    /**
     * Before any response data has been received.
     */
    private final class BeforeResponse extends ReaderState<HttpResponse> {
        private final ResponseListener listener;

        BeforeResponse(ResponseListener listener) {
            this.listener = listener;
        }

        @Override
        void read(ChannelHandlerContext ctx, HttpResponse msg) {
            ReaderState<HttpContent> nextState;
            int code = msg.status().code();
            boolean isContinue = code == HttpResponseStatus.CONTINUE.code();
            if (isContinue) {
                nextState = new DiscardingInterimContent(this);
            } else if (code >= 100 && code < 200 && code != HttpResponseStatus.SWITCHING_PROTOCOLS.code()) {
                // an interim response, e.g. 103 Early Hints: the final response follows
                listener.interimResponseReceived(ctx, msg);
                nextState = new DiscardingInterimContent(this);
            } else if (code == HttpResponseStatus.SWITCHING_PROTOCOLS.code() && listener.upgrade(ctx, msg)) {
                // the connection now carries another protocol, and the listener took it over
                transitionToState(ctx, this, Idle.INSTANCE);
                if (msg instanceof HttpContent c) {
                    c.release();
                }
                return;
            } else {
                nextState = new BufferedContent(listener, msg);
            }
            // commit the state before the callback, so that a failure it triggers sees it
            transitionToState(ctx, this, nextState);
            if (isContinue) {
                listener.continueReceived(ctx);
                if (state != nextState) {
                    // the callback already ended the exchange
                    if (msg instanceof HttpContent c) {
                        c.release();
                    }
                    return;
                }
            }

            if (msg instanceof HttpContent c) {
                nextState.read(ctx, c);
            }
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            fail(ctx, this, cause);
        }

        /**
         * Fail the response from the current state, which is this state or the state discarding
         * the content of an interim response that returns to it.
         *
         * @param ctx          The channel context
         * @param currentState The current state
         * @param cause        The failure
         */
        void fail(ChannelHandlerContext ctx, ReaderState<?> currentState, Throwable cause) {
            // the connection ended without a response after a write failed: the write failed first.
            // Unless nothing of the request was written, which allows to send it again
            Throwable failure = writeFailure == null || cause instanceof UnprocessedRequestException ? cause : writeFailure;
            transitionToState(ctx, currentState, Idle.INSTANCE);
            listener.fail(ctx, failure);
            listener.finish(ctx);
        }
    }

    /**
     * After the {@link HttpResponse}, but before the first {@link #channelReadComplete}. We
     * optimistically buffer data until {@link #channelReadComplete} so that we may return it as a
     * more efficient {@link io.micronaut.http.body.AvailableByteBody}. If there's too much data,
     * fall back to streaming.
     */
    private final class BufferedContent extends ReaderState<HttpContent> {
        private final ResponseListener listener;
        private final HttpResponse response;
        @Nullable
        private List<ByteBuf> buffered;
        private long bufferedBytes;

        BufferedContent(ResponseListener listener, HttpResponse response) {
            this.listener = listener;
            this.response = response;
        }

        @Override
        void read(ChannelHandlerContext ctx, HttpContent msg) {
            if (msg.content().isReadable()) {
                if (buffered == null) {
                    buffered = new ArrayList<>();
                }
                buffered.add(msg.content());
                bufferedBytes += msg.content().readableBytes();
            } else {
                msg.release();
            }
            if (!(msg instanceof LastHttpContent last)) {
                if (bufferedBytes > listener.sizeLimits().maxBufferSize() && !response.headers().contains(HttpHeaderNames.CONTENT_LENGTH)) {
                    // too much data in one read (e.g. a decompressed body, which has no
                    // Content-Length anymore): stream instead, so that the size limits of the
                    // streaming buffer apply. With a Content-Length, the decoder bounds the body
                    // and the length is checked when the body completes
                    devolveToStreaming(ctx);
                }
            } else {
                List<ByteBuf> buffered = this.buffered;
                this.buffered = null;
                transitionToState(ctx, this, Idle.INSTANCE);
                BodySizeLimits limits = listener.sizeLimits();
                NettyByteBodyFactory factory = new NettyByteBodyFactory(ctx.channel());
                CloseableByteBody body;
                if (buffered == null) {
                    body = NettyByteBodyFactory.empty();
                } else if (buffered.size() == 1) {
                    body = factory.createChecked(limits, buffered.get(0));
                } else {
                    CompositeByteBuf composite = ctx.alloc().compositeBuffer();
                    composite.addComponents(true, buffered);
                    body = factory.createChecked(limits, composite);
                }
                complete(factory.withTrailers(body, last.trailingHeaders()));
                listener.finish(ctx);
            }
        }

        @Override
        void channelReadComplete(ChannelHandlerContext ctx) {
            devolveToStreaming(ctx);
            state.channelReadComplete(ctx); // check if there's demand
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            devolveToStreaming(ctx);
            state.exceptionCaught(ctx, cause);
        }

        @Override
        void channelInactive(ChannelHandlerContext ctx) {
            exceptionCaught(ctx, closedDuringBody());
        }

        private void devolveToStreaming(ChannelHandlerContext ctx) {
            assert ctx.executor().inEventLoop();

            UnbufferedContent unbufferedContent = new UnbufferedContent(listener, response, ctx);
            transitionToState(ctx, this, unbufferedContent);
            // only now: if the Content-Length already exceeds the limit, this discards the body,
            // which needs the streaming state to be current
            if (!listener.isHeadResponse()) {
                unbufferedContent.streaming.setExpectedLengthFrom(response.headers());
            }
            if (buffered != null) {
                for (ByteBuf buf : buffered) {
                    unbufferedContent.add(NettyReadBufferFactory.of(ctx.alloc()).adapt(buf));
                }
            }
            complete(new StreamingNettyByteBody(unbufferedContent.streaming));
        }

        private void complete(CloseableByteBody body) {
            assert state != this : "should have been replaced already";
            listener.complete(response, body);
        }
    }

    /**
     * Normal content handler, streaming data into a {@link StreamingNettyByteBody}.
     */
    private final class UnbufferedContent extends ReaderState<HttpContent> implements BufferConsumer.Upstream {
        private final ResponseListener listener;
        /**
         * Whether the length of the body is known, and the buffer can take all of it. Decided
         * before the consumer gets the response, whose headers it may change.
         */
        private final boolean fitsBuffer;
        private final ChannelHandlerContext streamingContext;
        private final StreamingNettyByteBody.SharedBuffer streaming;
        private final boolean wasAutoRead;
        private long demand;
        @Nullable
        private ScheduledFuture<?> pauseLimit;

        UnbufferedContent(ResponseListener listener, HttpResponse response, ChannelHandlerContext ctx) {
            this.listener = listener;
            fitsBuffer = fitsBuffer(response, listener.sizeLimits());
            streaming = new NettyByteBodyFactory(ctx.channel()).createStreamingBuffer(listener.sizeLimits(), this);
            streamingContext = ctx;
            wasAutoRead = ctx.channel().config().isAutoRead();
            ctx.channel().config().setAutoRead(false);
        }

        @Override
        void leave(ChannelHandlerContext ctx) {
            ctx.channel().config().setAutoRead(wasAutoRead);
            cancelPauseLimit();
        }

        void add(ReadBuffer buf) {
            int n = buf.readable();
            if (n != 0) {
                demand -= n;
                streaming.add(buf);
            } else {
                buf.close();
            }
        }

        @Override
        void read(ChannelHandlerContext ctx, HttpContent msg) {
            add(NettyReadBufferFactory.of(ctx.alloc()).adapt(msg.content()));
            if (msg instanceof LastHttpContent last) {
                if (state != this) {
                    // the body was discarded while adding the content, e.g. over the size limit
                    //noinspection unchecked,rawtypes
                    ((ReaderState) state).read(ctx, LastHttpContent.EMPTY_LAST_CONTENT);
                    return;
                }
                transitionToState(ctx, this, Idle.INSTANCE);
                streaming.completeWithTrailers(last.trailingHeaders());
                listener.finish(ctx);
            }
        }

        @Override
        void channelReadComplete(ChannelHandlerContext ctx) {
            if (isReading()) {
                ctx.read();
            } else {
                limitPause();
            }
        }

        /**
         * @return Whether more data is read: the consumer asks for it, or it is read ahead
         */
        private boolean isReading() {
            return demand > 0 || isReadAhead();
        }

        /**
         * After a write failed, the rest of the body is read without waiting for the consumer,
         * because NIO keeps selecting a connection for the write that failed until it is closed.
         * What the consumer did not take yet counts towards the buffer limit, and one read may
         * deliver any amount, e.g. if it is decompressed. So this is only done for a body whose
         * length is known to fit. Otherwise, the consumer controls the reads as usual, and with
         * NIO, the event loop is busy while it waits for the consumer, see {@link #limitPause()}.
         *
         * @return Whether to read although the consumer does not ask for more
         */
        private boolean isReadAhead() {
            return writeFailure != null && fitsBuffer;
        }

        private static boolean fitsBuffer(HttpResponse response, BodySizeLimits limits) {
            // a body that is decompressed has no Content-Length anymore
            String contentLength = response.headers().get(HttpHeaderNames.CONTENT_LENGTH);
            if (contentLength == null) {
                return false;
            }
            try {
                long length = Long.parseLong(contentLength);
                return length >= 0 && length <= limits.maxBufferSize();
            } catch (NumberFormatException e) {
                return false;
            }
        }

        /**
         * A write failed while the body is received: start to {@link #isReadAhead() read ahead}.
         */
        void readAhead() {
            if (demand <= 0) {
                if (isReadAhead()) {
                    readAndFlush();
                } else {
                    limitPause();
                }
            }
        }

        /**
         * The reads are paused after a write failed: don't keep the event loop busy for a consumer
         * that takes nothing for a long time.
         */
        private void limitPause() {
            if (writeFailure != null && pauseLimit == null) {
                pauseLimit = streamingContext.executor().schedule(() -> {
                    if (state == this && !isReading()) {
                        exceptionCaught(streamingContext, io.netty.handler.timeout.ReadTimeoutException.INSTANCE);
                    }
                }, WRITE_FAILURE_PAUSE_LIMIT_MILLIS, TimeUnit.MILLISECONDS);
            }
        }

        private void cancelPauseLimit() {
            ScheduledFuture<?> limit = pauseLimit;
            if (limit != null) {
                pauseLimit = null;
                limit.cancel(false);
            }
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            // no read is pending while the consumer does not ask for more
            boolean readPaused = !isReading();
            transitionToState(ctx, this, Idle.INSTANCE);
            Throwable failure = bodyFailure(cause);
            listener.bodyFailed(ctx, failure, readPaused);
            streaming.error(failure);
            listener.finish(ctx);
        }

        @Override
        void channelInactive(ChannelHandlerContext ctx) {
            exceptionCaught(ctx, closedDuringBody());
        }

        @Override
        public void start() {
            if (streamingContext.executor().inEventLoop()) {
                start0();
            } else {
                streamingContext.executor().execute(this::start0);
            }
        }

        private void start0() {
            onBytesConsumed0(1);
        }

        @Override
        public void onBytesConsumed(long bytesConsumed) {
            if (streamingContext.executor().inEventLoop()) {
                onBytesConsumed0(bytesConsumed);
            } else {
                streamingContext.executor().execute(() -> onBytesConsumed0(bytesConsumed));
            }
        }

        private void onBytesConsumed0(long bytesConsumed) {
            if (state != this) {
                return;
            }

            boolean wasReading = isReading();
            long oldDemand = demand;
            long newDemand = oldDemand + bytesConsumed;
            if (newDemand < oldDemand) {
                // overflow
                newDemand = Long.MAX_VALUE;
            }
            this.demand = newDemand;
            if (!wasReading && isReading()) {
                cancelPauseLimit();
                readAndFlush();
            } else if (pauseLimit != null && bytesConsumed > 0) {
                // it did not take everything yet, but it is not stuck
                cancelPauseLimit();
                limitPause();
            }
        }

        @Override
        public void allowDiscard() {
            if (streamingContext.executor().inEventLoop()) {
                allowDiscard0();
            } else {
                streamingContext.executor().execute(this::allowDiscard0);
            }
        }

        private void allowDiscard0() {
            if (state == this) {
                transitionToState(streamingContext, this, new DiscardingContent(streamingContext, listener, streaming));
                disregardBackpressure();
            }
            listener.allowDiscard();
        }

        @Override
        public void disregardBackpressure() {
            if (streamingContext.executor().inEventLoop()) {
                disregardBackpressure0();
            } else {
                streamingContext.executor().execute(this::disregardBackpressure0);
            }
        }

        private void disregardBackpressure0() {
            long oldDemand = demand;
            demand = Long.MAX_VALUE;
            if (oldDemand <= 0 && state == this) {
                readAndFlush();
            }
        }

        /**
         * Requests more data outside of a read of the channel. On an HTTP/2 stream channel,
         * {@code read()} returns the flow control window of the data read so far, but only flushes
         * that window update when the channel is not still marked as reading, which it is after a
         * read was requested during the previous read. Without the flush the server never learns
         * about the window and the stream stalls.
         */
        private void readAndFlush() {
            streamingContext.read();
            streamingContext.flush();
        }
    }

    /**
     * Short-circuiting handler that discards incoming content.
     */
    private final class DiscardingContent extends ReaderState<HttpContent> {
        private final ResponseListener listener;
        private final StreamingNettyByteBody.SharedBuffer streaming;
        private final ScheduledFuture<?> timeLimit;
        private long discarded;
        private boolean limitReached;

        DiscardingContent(ChannelHandlerContext ctx, ResponseListener listener, StreamingNettyByteBody.SharedBuffer streaming) {
            this.listener = listener;
            this.streaming = streaming;
            this.timeLimit = ctx.executor().schedule(this::discardLimitReached, DISCARD_TIME_LIMIT_MILLIS, TimeUnit.MILLISECONDS);
        }

        @Override
        void read(ChannelHandlerContext ctx, HttpContent msg) {
            discarded += msg.content().readableBytes();
            msg.release();
            if (msg instanceof LastHttpContent) {
                transitionToState(ctx, this, Idle.INSTANCE);
                listener.finish(ctx);
            } else if (discarded > DISCARD_BYTE_LIMIT) {
                discardLimitReached();
            }
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            transitionToState(ctx, this, Idle.INSTANCE);
            Throwable failure = bodyFailure(cause);
            listener.bodyFailed(ctx, failure, false);
            streaming.error(failure);
            listener.finish(ctx);
        }

        @Override
        void leave(ChannelHandlerContext ctx) {
            timeLimit.cancel(false);
        }

        /**
         * The rest of the body is too long, or takes too long, to drain for the connection to be
         * reused, e.g. an endless stream.
         */
        private void discardLimitReached() {
            if (state == this && !limitReached) {
                limitReached = true;
                listener.discardLimitReached();
            }
        }
    }

    /**
     * Short-circuiting handler that discards the (empty) content of an interim (1xx) response,
     * and waits for the next response.
     */
    private final class DiscardingInterimContent extends ReaderState<HttpContent> {
        private final BeforeResponse beforeResponse;

        DiscardingInterimContent(BeforeResponse beforeResponse) {
            this.beforeResponse = beforeResponse;
        }

        @Override
        void read(ChannelHandlerContext ctx, HttpContent msg) {
            msg.release();
            if (msg instanceof LastHttpContent) {
                transitionToState(ctx, this, this.beforeResponse);
            }
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            this.beforeResponse.fail(ctx, this, cause);
        }
    }

    /**
     * State between requests, i.e. before {@link #startRequest} and after the
     * {@link LastHttpContent} (or the failure) of the previous response. Everything is passed on
     * to the next handler, as if this handler were not in the pipeline.
     */
    private static final class Idle extends ReaderState<HttpObject> {
        static final Idle INSTANCE = new Idle();

        @Override
        void read(ChannelHandlerContext ctx, HttpObject msg) {
            ctx.fireChannelRead(msg);
        }

        @Override
        void channelReadComplete(ChannelHandlerContext ctx) {
            ctx.fireChannelReadComplete();
        }

        @Override
        void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.fireExceptionCaught(cause);
        }

        @Override
        void channelInactive(ChannelHandlerContext ctx) {
            ctx.fireChannelInactive();
        }
    }

    /**
     * The response listener.
     */
    interface ResponseListener {
        /**
         * Size limits for the request body.
         *
         * @return The size limits
         */
        default BodySizeLimits sizeLimits() {
            return BodySizeLimits.UNLIMITED;
        }

        /**
         * {@code true} iff we expect a response to a HEAD request. This influences handling of
         * {@code Content-Length}.
         *
         * @return {@code true} iff this is a HEAD response
         */
        default boolean isHeadResponse() {
            return false;
        }

        /**
         * Called when the handler receives a {@code 101 Switching Protocols} response. A listener
         * that takes the connection over for the new protocol removes this handler and the HTTP
         * codec from the pipeline and returns {@code true}; the raw bytes that follow then reach
         * the handlers it added. Returns {@code false} by default: the response is then read like
         * any other.
         *
         * @param ctx      The handler context
         * @param response The response
         * @return Whether the listener took the connection over
         */
        default boolean upgrade(ChannelHandlerContext ctx, HttpResponse response) {
            return false;
        }

        /**
         * Called when the handler receives an interim (1xx) response other than
         * {@code CONTINUE}, e.g. {@code 103 Early Hints}. The final response follows. Ignored by
         * default.
         *
         * @param ctx      The handler context
         * @param response The interim response
         */
        default void interimResponseReceived(ChannelHandlerContext ctx, HttpResponse response) {
        }

        /**
         * Called when the handler receives a {@code CONTINUE} response, so the listener should
         * proceed with sending the request body.
         *
         * @param ctx The handler context
         */
        default void continueReceived(ChannelHandlerContext ctx) {
        }

        /**
         * Called when there is a failure <i>before</i>
         * {@link #complete(HttpResponse, CloseableByteBody)} is called, i.e. we didn't even
         * receive (valid) headers.
         *
         * @param ctx The handler context
         * @param t The failure
         */
        void fail(ChannelHandlerContext ctx, Throwable t);

        /**
         * Called when the headers (and potentially some or all of the body) are fully received.
         *
         * @param response The response status, headers...
         * @param body The response body, potentially streaming
         */
        void complete(HttpResponse response, CloseableByteBody body);

        /**
         * Called when the body passed to {@link #complete(HttpResponse, CloseableByteBody)}
         * fails before its last piece, e.g. the connection closed or the read timed out. The
         * failure is then passed to the body, and {@link #finish} is called.
         *
         * @param ctx        The handler context
         * @param cause      The failure
         * @param readPaused {@code true} iff the body was not being read when it failed, because
         *                   its consumer did not ask for more, e.g. so that a read timeout is not
         *                   taken for a failure of the server
         */
        default void bodyFailed(ChannelHandlerContext ctx, Throwable cause, boolean readPaused) {
        }

        /**
         * Called when writing the request failed, while the connection can still be read. The
         * listener must stop writing the request, and the connection must not be used for another
         * one.
         *
         * @return {@code true} to read the response that the server may have sent before the
         * write failed. {@code false} by default: the failure is then handled like any other
         */
        default boolean outputShutdown() {
            return false;
        }

        /**
         * Called when the last piece of the body is received, or the response or its body
         * failed. The handler is idle again and the connection can be returned to the connection
         * pool. The next request may be started on this handler from within this method.
         *
         * @param ctx The handler context
         */
        void finish(ChannelHandlerContext ctx);

        /**
         * Called when the writability of the channel changed, e.g. so that a streaming request
         * body can resume writing.
         *
         * @param ctx The handler context
         */
        default void writabilityChanged(ChannelHandlerContext ctx) {
        }

        /**
         * Called when the body passed to {@link #complete(HttpResponse, CloseableByteBody)} has
         * been discarded. We may want to close the connection in that case to avoid having to
         * receive unnecessary data.
         */
        default void allowDiscard() {
        }

        /**
         * Called when draining a discarded body takes too many bytes or too long, e.g. for an
         * endless stream. The connection should be closed, which ends the response.
         */
        default void discardLimitReached() {
        }
    }
}
