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
package io.micronaut.http.server.netty.handler;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.micronaut.http.netty.compression.DefaultNettyZlibCodecFactory;
import io.micronaut.http.netty.compression.NettyZlibCodecFactory;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.netty.http2.Http2ConnectionWindow;
import io.micronaut.http.server.netty.HttpCompressionStrategy;
import io.micronaut.http.server.netty.handler.accesslog.Http2AccessLogConnectionEncoder;
import io.micronaut.http.server.netty.handler.accesslog.Http2AccessLogFrameListener;
import io.micronaut.http.server.netty.handler.accesslog.Http2AccessLogManager;
import io.micronaut.http.server.netty.handler.accesslog.HttpAccessLogHandler;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.DefaultHttpHeadersFactory;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpServerUpgradeHandler;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.AbstractHttp2ConnectionHandlerBuilder;
import io.netty.handler.codec.http2.DefaultHttp2Connection;
import io.netty.handler.codec.http2.DelegatingDecompressorFrameListener;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2ConnectionAdapter;
import io.netty.handler.codec.http2.Http2ConnectionDecoder;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2ConnectionHandler;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Flags;
import io.netty.handler.codec.http2.Http2FrameListener;
import io.netty.handler.codec.http2.Http2FrameLogger;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2RemoteFlowController;
import io.netty.handler.codec.http2.Http2Settings;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.Attribute;
import org.jspecify.annotations.Nullable;

import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * HTTP/2-specific server handler.
 *
 * @since 4.4.0
 * @author Jonas Konrad
 */
@Internal
public final class Http2ServerHandler extends MultiplexedServerHandler implements Http2FrameListener {
    private static final Map<Http2Error, Exception> HTTP2_ERRORS;

    @Nullable
    private ConnectionHandler connectionHandler;
    private Http2Connection. @Nullable PropertyKey streamKey;
    private boolean reading = false;
    private boolean upgradedFromHttp1 = false;
    /**
     * Whether to expose the stream attachment in {@link HttpAccessLogHandler#RESPONSE_REQUEST}
     * while response headers are written. Set when the access log is enabled.
     */
    private boolean exposeResponseRequest = false;
    /**
     * {@link System#nanoTime()} of the last frame that makes progress on a stream: a request
     * frame read or a response frame written. PING and SETTINGS frames do not count.
     */
    private long lastStreamActivity = System.nanoTime();
    /**
     * Streams whose request headers were read since the last read complete, without the end of
     * the stream. These are the only streams that can still need {@link MultiplexedStream#devolveToStreaming()}
     * at the next read complete: that call accepts every such stream, so none survive it.
     */
    private final List<Http2Stream> pendingStreams = new ArrayList<>();

    static {
        Http2Error[] errors = Http2Error.values();
        HTTP2_ERRORS = CollectionUtils.newEnumMap(errors);
        for (Http2Error value : errors) {
            Exception e;
            if (value == Http2Error.CANCEL) {
                e = StacklessStreamClosedChannelException.INSTANCE;
            } else {
                e = new StacklessHttp2Exception(value);
            }
            HTTP2_ERRORS.put(value, e);
        }
    }

    Http2ServerHandler(RequestHandler requestHandler) {
        super(requestHandler);
    }

    private void init(ConnectionHandler connectionHandler) {
        this.connectionHandler = connectionHandler;
        Http2Connection.PropertyKey key = connectionHandler.connection().newKey();
        streamKey = key;
        connectionHandler.connection().addListener(new Http2ConnectionAdapter() {
            @Override
            public void onStreamClosed(io.netty.handler.codec.http2.Http2Stream s) {
                // A stream can close before read complete hands its buffered data to a request:
                // reset by the peer in the same read, reset by us, or closed with the
                // connection. Netty's local flow controller returns the unconsumed bytes of a
                // closed stream to the connection window itself.
                Http2Stream stream = s.getProperty(key);
                if (stream != null) {
                    stream.discardBufferedContent();
                    stream.onStreamClosed();
                }
            }
        });
        Http2RemoteFlowController remoteFlowController = connectionHandler.encoder().flowController();
        remoteFlowController.listener(s -> {
            Http2Stream stream = s.getProperty(key);
            if (stream != null && remoteFlowController.isWritable(s)) {
                stream.onOutboundWritable();
            }
        });
    }

    private Http2ConnectionHandler requiredConnectionHandler() {
        return Objects.requireNonNull(connectionHandler, "Connection handler not initialized");
    }

    @Override
    void flush() {
        // while reading, hold back flushes for efficiency.
        // Http2ConnectionHandler.readComplete does a flush.
        if (!reading) {
            requiredConnection().flushCoalescer().schedule();
        }
    }

    /**
     * Perform a flush that was scheduled by the {@link ConnectionContext#flushCoalescer()}.
     */
    private void flushNow() {
        endTurn();
        requiredConnectionHandler().flush(requiredCtx());
    }

    @Override
    public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data, int padding, boolean endOfStream) throws Http2Exception {
        lastStreamActivity = System.nanoTime();
        io.netty.handler.codec.http2.Http2Stream str = requiredConnectionHandler().connection().stream(streamId);
        // the stream is gone when the decompressor of a stream that was closed before its end
        // (e.g. reset) signals the end of the body in its cleanup
        MultiplexedStream stream = str == null ? null : str.getProperty(streamKey);
        if (stream == null) {
            return padding; // data not consumed
        }
        return stream.onDataRead(data.retain(), endOfStream) + padding;
    }

    /**
     * Called when the request body of a stream fails to decompress.
     *
     * @param streamId The stream ID
     * @param cause    The decompression error
     */
    private void onRequestBodyError(int streamId, Throwable cause) {
        io.netty.handler.codec.http2.Http2Stream str = requiredConnectionHandler().connection().stream(streamId);
        MultiplexedStream stream = str == null ? null : str.getProperty(streamKey);
        if (stream != null) {
            stream.onRequestBodyError(cause);
        }
    }

    @Override
    public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding, boolean endOfStream) throws Http2Exception {
        onHeadersRead(ctx, streamId, headers, 0, Http2CodecUtil.DEFAULT_PRIORITY_WEIGHT, false, padding, endOfStream); // defaults from vertx
    }

    @Override
    public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int streamDependency, short weight, boolean exclusive, int padding, boolean endOfStream) throws Http2Exception {
        lastStreamActivity = System.nanoTime();
        io.netty.handler.codec.http2.Http2Stream str = requiredConnectionHandler().connection().stream(streamId);
        Http2Stream existing = str.getProperty(streamKey);
        if (existing != null) {
            // second HEADERS frame on the stream: the trailers of the request. Netty only accepts
            // these with END_STREAM set, so this completes the request body. A value with a line
            // break, or a header that frames the message (content-length, transfer-encoding,
            // trailer), is a stream error. This is stricter than HTTP/1, where Netty's
            // HttpObjectDecoder silently drops the framing headers from the trailers; the reset
            // matches Netty's Http2StreamFrameToHttpObjectCodec.
            HttpHeaders trailers = DefaultHttpHeadersFactory.trailersFactory().newHeaders();
            HttpConversionUtil.addHttp2ToHttpHeaders(streamId, headers, trailers, HttpVersion.HTTP_1_1, true, true);
            existing.onTrailersRead(trailers, endOfStream);
            return;
        }
        Http2Stream stream = new Http2Stream(requiredConnection(), requiredConnectionHandler(), str);
        str.setProperty(streamKey, stream);
        HttpRequest request;
        try {
            request = HttpConversionUtil.toHttpRequest(streamId, headers, true);
        } catch (Http2Exception e) {
            str.removeProperty(streamKey);
            throw e;
        } catch (RuntimeException e) {
            // e.g. a missing :method or :path pseudo-header. RFC 9113 §8.1.1: a malformed
            // request is a stream error, it must not fail the other streams of the connection.
            str.removeProperty(streamKey);
            throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR, e, "Malformed request headers");
        }
        stream.onHeadersRead(request, endOfStream);
        if (!endOfStream) {
            pendingStreams.add(stream);
        }
    }

    /**
     * Devolve the streams whose body did not arrive in full during this read batch to streaming.
     * Streams that were closed in the meantime (reset by either side, or by a connection error)
     * are skipped, like the previous walk over the active streams skipped them.
     */
    private void devolvePendingStreams() {
        // devolveToStreaming calls into the request handler, which may close a later pending
        // stream synchronously, hence the state check per stream. The list itself is only
        // changed by onHeadersRead, which the decoder cannot call while read complete runs.
        for (int i = 0; i < pendingStreams.size(); i++) {
            Http2Stream stream = pendingStreams.get(i);
            if (stream.stream.state() != io.netty.handler.codec.http2.Http2Stream.State.CLOSED) {
                stream.devolveToStreaming();
            }
        }
        pendingStreams.clear();
    }

    @Override
    public void onPriorityRead(ChannelHandlerContext ctx, int streamId, int streamDependency, short weight, boolean exclusive) {
        // frame deprecated by HTTP/2 spec
    }

    @Override
    public void onRstStreamRead(ChannelHandlerContext ctx, int streamId, long errorCode) {
        MultiplexedStream stream = requiredConnectionHandler().connection().stream(streamId).getProperty(streamKey);
        if (stream != null) {
            Http2Error http2Error = Http2Error.valueOf(errorCode);
            if (http2Error == null) {
                http2Error = Http2Error.INTERNAL_ERROR;
            }
            stream.onRstStreamRead(Objects.requireNonNull(HTTP2_ERRORS.get(http2Error)));
        }
    }

    @Override
    public void onSettingsAckRead(ChannelHandlerContext ctx) {
        // ignore
    }

    @Override
    public void onSettingsRead(ChannelHandlerContext ctx, Http2Settings settings) {
        // handled by netty (autoAckSettingsFrame=true)
    }

    @Override
    public void onPingRead(ChannelHandlerContext ctx, long data) {
        // handled by netty (autoAckPingFrame=true)
    }

    @Override
    public void onPingAckRead(ChannelHandlerContext ctx, long data) {
        // ignore
    }

    @Override
    public void onPushPromiseRead(ChannelHandlerContext ctx, int streamId, int promisedStreamId, Http2Headers headers, int padding) {
        // should not happen on server
    }

    @Override
    public void onGoAwayRead(ChannelHandlerContext ctx, int lastStreamId, long errorCode, ByteBuf debugData) throws Http2Exception {
        Http2Error http2Error = Http2Error.valueOf(errorCode);
        if (http2Error == null) {
            http2Error = Http2Error.INTERNAL_ERROR;
        }
        // RFC 9113 section 6.8: a graceful GOAWAY only forbids the receiver from opening new
        // streams. The streams the client has already opened "might still complete
        // successfully", so leave them alone. lastStreamId refers to streams initiated by the
        // receiver, i.e. server push: pushed streams above it were rejected and Netty closes
        // them, so abort their responses.
        // GOAWAY with an error code: the peer has detected a connection error and MUST close
        // the connection (section 5.4.1). Abort all in-flight streams now instead of waiting
        // for the TCP close.
        boolean graceful = http2Error == Http2Error.NO_ERROR;
        Exception e = HTTP2_ERRORS.get(http2Error);
        Http2Connection h2Connection = requiredConnectionHandler().connection();
        h2Connection.forEachActiveStream(s -> {
            if (graceful && (s.id() <= lastStreamId || !h2Connection.local().isValidStreamId(s.id()))) {
                return true;
            }
            Http2ServerHandler.Http2Stream stream = s.getProperty(streamKey);
            if (stream != null) {
                stream.onGoAwayRead(Objects.requireNonNull(e));
            }
            return true;
        });
    }

    @Override
    public void onWindowUpdateRead(ChannelHandlerContext ctx, int streamId, int windowSizeIncrement) {
        // handled by netty. This is not activity by itself: a peer could send a connection
        // WINDOW_UPDATE every idle period while all stream windows stay at zero. Response data
        // that the update lets through is seen by the idle check as a smaller send window.
        if (streamId == Http2CodecUtil.CONNECTION_STREAM_ID && connectionHandler != null) {
            connectionHandler.outputProgress.onConnectionWindowUpdate(windowSizeIncrement);
        }
    }

    @Override
    public void onUnknownFrame(ChannelHandlerContext ctx, byte frameType, int streamId, Http2Flags flags, ByteBuf payload) {
        // §5.5 "Implementations MUST discard frames that have unknown or unsupported types."
    }

    /**
     * {@link Http2ConnectionHandler} implementation containing the {@link Http2ServerHandler}.
     */
    public static final class ConnectionHandler extends Http2ConnectionHandler {
        private final Http2ServerHandler handler;
        @Nullable
        private final Http2AccessLogManager accessLogManager;
        private final int connectionWindowSize;
        private boolean connectionWindowRaised;
        private long idleTimeoutNanos = -1;
        private final Http2OutputProgress outputProgress = new Http2OutputProgress();

        private ConnectionHandler(Http2ConnectionDecoder decoder, Http2ConnectionEncoder encoder, Http2Settings initialSettings, boolean decoupleCloseAndGoAway, boolean flushPreface, ConnectionHandlerBuilder builder) {
            super(decoder, encoder, initialSettings, decoupleCloseAndGoAway, flushPreface);
            this.handler = builder.frameListener;
            this.accessLogManager = builder.accessLogManager;
            this.connectionWindowSize = Http2ConnectionWindow.effectiveWindowSize(initialSettings, builder.initialConnectionWindowSize);
        }

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            // flushes requested outside a read are coalesced into one per event loop turn
            handler.connection = ConnectionContext.of(ctx, handler::flushNow);
            IdleStateHandler idleStateHandler = ctx.pipeline().get(IdleStateHandler.class);
            if (idleStateHandler != null && idleStateHandler.getAllIdleTimeInMillis() > 0) {
                idleTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(idleStateHandler.getAllIdleTimeInMillis());
            }
            super.handlerAdded(ctx);
            // the preface has been sent if the channel is active, the WINDOW_UPDATE must come after it
            raiseConnectionWindow(ctx);
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) throws Exception {
            super.channelActive(ctx);
            raiseConnectionWindow(ctx);
        }

        private void raiseConnectionWindow(ChannelHandlerContext ctx) throws Http2Exception {
            if (!connectionWindowRaised && ctx.channel().isActive()) {
                connectionWindowRaised = true;
                Http2ConnectionWindow.raise(ctx, connection(), connectionWindowSize);
            }
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            handler.reading = true;
            super.channelRead(ctx, msg);
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
            handler.devolvePendingStreams();
            handler.endTurn();
            handler.reading = false;
            // the superclass flushes now, which also covers a flush scheduled before this read
            handler.requiredConnection().flushCoalescer().cancel();
            super.channelReadComplete(ctx);
            if (idleTimeoutNanos > 0) {
                long now = System.nanoTime();
                if (outputProgress.progressed(ctx.channel(), this)) {
                    // a response is still being drained to the peer
                    handler.lastStreamActivity = now;
                } else if (now - handler.lastStreamActivity >= idleTimeoutNanos) {
                    // only PING, SETTINGS and the like for the whole idle timeout. These reset the
                    // idle state handler, but must not keep a stalled connection open.
                    ctx.close();
                }
            }
        }

        @Override
        protected void handlerRemoved0(ChannelHandlerContext ctx) throws Exception {
            super.handlerRemoved0(ctx);
            connection().forEachActiveStream(s -> {
                Http2ServerHandler.Http2Stream stream = s.getProperty(handler.streamKey);
                if (stream != null) {
                    stream.onGoAwayRead(StacklessStreamClosedChannelException.INSTANCE);
                    // nothing is read after the handler is removed, so there is no read complete
                    stream.discardBufferedContent();
                }
                return true;
            });
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
            if (evt instanceof HttpServerUpgradeHandler.UpgradeEvent upgrade) {
                handler.upgradedFromHttp1 = true;
                FullHttpRequest fhr = upgrade.upgradeRequest();
                if (accessLogManager != null) {
                    accessLogManager.logHeaders(ctx, 1, fhr);
                }
                io.netty.handler.codec.http2.Http2Stream cs = connection().stream(1);
                handleFakeRequest(cs, fhr);
            } else {
                if (evt instanceof IdleStateEvent idle && idle.state() == IdleState.ALL_IDLE) {
                    // consumed: the connection is going away. On a real channel close() only
                    // schedules the teardown, so without the return the event would still be
                    // forwarded to whatever is behind us.
                    ctx.close();
                    return;
                }
                // forward everything we do not consume ourselves. Our superclass
                // ByteToMessageDecoder needs ChannelInputShutdownEvent, and handlers further down
                // the pipeline may be interested in other events, e.g. SslCloseCompletionEvent or
                // CleartextHttp2ServerUpgradeHandler.PriorKnowledgeUpgradeEvent.
                super.userEventTriggered(ctx, evt);
            }
        }

        /**
         * Handle a request on the given stream that did not actually come in as an HTTP/2 request.
         * This is used for the h2c upgrade request which is an HTTP/1.1 request that expects an
         * HTTP/2 response, and for push promises where the request is initiated by the application.
         *
         * @param onStream The stream that the response should be sent on
         * @param fhr      The fake request
         */
        public void handleFakeRequest(io.netty.handler.codec.http2.Http2Stream onStream, FullHttpRequest fhr) {
            Http2Stream stream = handler.new Http2Stream(handler.requiredConnection(), handler.requiredConnectionHandler(), onStream);
            onStream.setProperty(handler.streamKey, stream);
            boolean empty = !fhr.content().isReadable();
            stream.onHeadersRead(fhr, empty);
            if (!empty) {
                stream.onDataRead(fhr.content(), true);
            } else {
                fhr.content().release();
            }
        }
    }

    /**
     * {@link Http2ConnectionHandler} builder for the {@link Http2ServerHandler}.
     */
    public static final class ConnectionHandlerBuilder extends AbstractHttp2ConnectionHandlerBuilder<ConnectionHandler, ConnectionHandlerBuilder> {
        private final Http2ServerHandler frameListener;
        private Http2AccessLogManager.@Nullable Factory accessLogManagerFactory;
        @Nullable
        private Http2AccessLogManager accessLogManager;
        private boolean decompress = true;
        private NettyZlibCodecFactory zlibCodecFactory = DefaultNettyZlibCodecFactory.INSTANCE;

        @Nullable
        private Integer initialConnectionWindowSize;

        public ConnectionHandlerBuilder(RequestHandler requestHandler) {
            frameListener = new Http2ServerHandler(requestHandler);
        }

        /**
         * @param zlibCodecFactory The streaming request decoder factory
         * @return This builder
         */
        public ConnectionHandlerBuilder zlibCodecFactory(NettyZlibCodecFactory zlibCodecFactory) {
            this.zlibCodecFactory = zlibCodecFactory;
            return this;
        }

        @Override
        public ConnectionHandlerBuilder frameLogger(Http2FrameLogger frameLogger) {
            return super.frameLogger(frameLogger);
        }

        @Override
        public ConnectionHandlerBuilder validateHeaders(boolean validateHeaders) {
            return super.validateHeaders(validateHeaders);
        }

        @Override
        public ConnectionHandlerBuilder initialSettings(Http2Settings settings) {
            return super.initialSettings(settings);
        }

        public ConnectionHandlerBuilder accessLogManagerFactory(Http2AccessLogManager.@Nullable Factory accessLogManagerFactory) {
            this.accessLogManagerFactory = accessLogManagerFactory;
            return this;
        }

        public ConnectionHandlerBuilder compressor(HttpCompressionStrategy compressionStrategy) {
            return compressor(Compressor.create(compressionStrategy, zlibCodecFactory));
        }

        /**
         * Set the response compressor. The server shares one instance between its connections.
         *
         * @param compressor The compressor, or {@code null} to disable compression
         * @return This builder
         */
        public ConnectionHandlerBuilder compressor(@Nullable Compressor compressor) {
            frameListener.compressor(compressor);
            return this;
        }

        public ConnectionHandlerBuilder bodySizeLimits(BodySizeLimits bodySizeLimits) {
            frameListener.bodySizeLimits = bodySizeLimits;
            return this;
        }

        public ConnectionHandlerBuilder decompress(boolean decompress) {
            this.decompress = decompress;
            return this;
        }

        /**
         * Set the receive window of the connection as a whole (stream 0). The window is derived
         * from the stream window in the initial settings when this is {@code null} or smaller
         * than that, see {@link Http2ConnectionWindow#effectiveWindowSize(Http2Settings, Integer)}.
         *
         * @param initialConnectionWindowSize The connection window size, or {@code null} for the default
         * @return This builder
         */
        public ConnectionHandlerBuilder initialConnectionWindowSize(@Nullable Integer initialConnectionWindowSize) {
            this.initialConnectionWindowSize = initialConnectionWindowSize;
            return this;
        }

        @Override
        public ConnectionHandler build() {
            connection(new DefaultHttp2Connection(isServer(), maxReservedStreams()));
            Http2FrameListener fl = decompress ? new DelegatingDecompressorFrameListener(connection(), frameListener, false, 0) {
                /**
                 * The stream whose headers are read, for {@link #newContentDecompressor}.
                 */
                private int headersStreamId;

                @Override
                public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding, boolean endStream) throws Http2Exception {
                    headersStreamId = streamId;
                    super.onHeadersRead(ctx, streamId, headers, padding, endStream);
                }

                @Override
                public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int streamDependency, short weight, boolean exclusive, int padding, boolean endStream) throws Http2Exception {
                    headersStreamId = streamId;
                    super.onHeadersRead(ctx, streamId, headers, streamDependency, weight, exclusive, padding, endStream);
                }

                @Override
                protected @Nullable EmbeddedChannel newContentDecompressor(ChannelHandlerContext ctx, CharSequence contentEncoding) throws Http2Exception {
                    ZlibWrapper wrapper;
                    if (HttpHeaderValues.GZIP.contentEqualsIgnoreCase(contentEncoding) || HttpHeaderValues.X_GZIP.contentEqualsIgnoreCase(contentEncoding)) {
                        wrapper = ZlibWrapper.GZIP;
                    } else if (HttpHeaderValues.DEFLATE.contentEqualsIgnoreCase(contentEncoding) || HttpHeaderValues.X_DEFLATE.contentEqualsIgnoreCase(contentEncoding)) {
                        wrapper = ZlibWrapper.ZLIB_OR_NONE;
                    } else if (HttpHeaderValues.BR.contentEqualsIgnoreCase(contentEncoding) && zlibCodecFactory.isBrotliAvailable()) {
                        return newDecoderChannel(ctx, zlibCodecFactory.newBrotliDecoder(0));
                    } else if (HttpHeaderValues.ZSTD.contentEqualsIgnoreCase(contentEncoding) && zlibCodecFactory.isZstdAvailable()) {
                        return newDecoderChannel(ctx, zlibCodecFactory.newZstdDecoder(0));
                    } else if (HttpHeaderValues.SNAPPY.contentEqualsIgnoreCase(contentEncoding)) {
                        return newDecoderChannel(ctx, zlibCodecFactory.newSnappyFrameDecoder());
                    } else {
                        return null;
                    }
                    return newDecoderChannel(ctx, zlibCodecFactory.newZlibDecoder(wrapper, 0));
                }

                private EmbeddedChannel newDecoderChannel(ChannelHandlerContext ctx, ChannelHandler decoder) {
                    EmbeddedChannel channel = new EmbeddedChannel(ctx.channel().id(), ctx.channel().metadata().hasDisconnect(), ctx.channel().config(), decoder);
                    // the decoder is the only handler so far, netty adds its own reader behind ours
                    ChannelHandler decoderHandler = channel.pipeline().first();
                    channel.pipeline().addLast(new DecompressionErrorHandler(frameListener, headersStreamId, decoderHandler));
                    return channel;
                }
            } : frameListener;
            if (accessLogManagerFactory != null) {
                accessLogManager = new Http2AccessLogManager(accessLogManagerFactory, connection());
                fl = new Http2AccessLogFrameListener(fl, accessLogManager);
                frameListener.exposeResponseRequest = true;
            }
            frameListener(fl);
            return super.build();
        }

        @Override
        protected ConnectionHandler build(Http2ConnectionDecoder decoder, Http2ConnectionEncoder encoder, Http2Settings initialSettings) throws Exception {
            if (accessLogManager != null) {
                encoder = new Http2AccessLogConnectionEncoder(encoder, accessLogManager);
            }
            ConnectionHandler ch = new ConnectionHandler(decoder, encoder, initialSettings, decoupleCloseAndGoAway(), flushPreface(), this);
            frameListener.init(ch);
            return ch;
        }
    }

    /**
     * Handler behind the decoder in the decompression channel of a stream. Netty's
     * {@link DelegatingDecompressorFrameListener} turns a decoder failure into a stream reset
     * with {@code INTERNAL_ERROR}. Instead, this hands the failure to the request body, like
     * the HTTP/1 path does, so that the application can answer it (e.g. with a 400). The
     * decoder is removed, so that the rest of the body passes through to the stream, which
     * drops it and returns it to flow control.
     */
    private static final class DecompressionErrorHandler extends ChannelInboundHandlerAdapter {
        private final Http2ServerHandler handler;
        private final int streamId;
        private final ChannelHandler decoder;
        private boolean failed;

        DecompressionErrorHandler(Http2ServerHandler handler, int streamId, ChannelHandler decoder) {
            this.handler = handler;
            this.streamId = streamId;
            this.decoder = decoder;
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (!(cause instanceof DecoderException)) {
                ctx.fireExceptionCaught(cause);
                return;
            }
            if (failed) {
                return;
            }
            failed = true;
            // Note: an error that a decoder raised only at the end of the stream would arrive
            // after netty's reader already completed the body, and be lost here. None of the
            // decoders in use fail on end of stream.
            try {
                handler.onRequestBodyError(streamId, cause);
            } finally {
                // the decoder is removed after the stream knows the body failed: removing it
                // forwards the remaining compressed input, which the stream must drop
                if (ctx.pipeline().context(decoder) != null) {
                    ctx.pipeline().remove(decoder);
                }
            }
        }
    }

    private final class Http2Stream extends MultiplexedStream {
        final io.netty.handler.codec.http2.Http2Stream stream;
        private final Http2ConnectionHandler connectionHandler;
        private boolean closeInput = false;

        Http2Stream(ConnectionContext connection, Http2ConnectionHandler connectionHandler, io.netty.handler.codec.http2.Http2Stream stream) {
            super(connection, stream.id());
            this.connectionHandler = connectionHandler;
            this.stream = stream;
        }

        @Override
        void notifyDataConsumed(int n) {
            if (stream.id() == 1 && upgradedFromHttp1) {
                // ignore for upgrade stream
                return;
            }
            try {
                connectionHandler.connection().local().flowController().consumeBytes(stream, n);
            } catch (Http2Exception e) {
                throw new IllegalArgumentException("n > unconsumedBytes", e);
            }
        }

        @Override
        boolean reset(Throwable cause) {
            if (cause instanceof Http2Exception h2e) {
                connectionHandler.encoder().writeRstStream(connection.ctx(), stream.id(), h2e.error().code(), connection.ctx().voidPromise());
                return true;
            } else if (cause instanceof ByteBody.BodyDiscardedException) {
                connectionHandler.encoder().writeRstStream(connection.ctx(), stream.id(), Http2Error.CANCEL.code(), connection.ctx().voidPromise());
                return true;
            } else {
                connectionHandler.encoder().writeRstStream(connection.ctx(), stream.id(), Http2Error.INTERNAL_ERROR.code(), connection.ctx().voidPromise());
                return false;
            }
        }

        @Override
        boolean isOutboundWritable() {
            return connectionHandler.encoder().flowController().isWritable(stream);
        }

        @Override
        void closeInput() {
            closeInput = true;
            if (stream.state() == io.netty.handler.codec.http2.Http2Stream.State.HALF_CLOSED_LOCAL) {
                // We have sent a complete response, but the peer is still sending the request body.
                // RFC 9113 §8.1 allows us to stop reading it, but the response was delivered in
                // full, so this is not an error: NO_ERROR keeps clients from reporting the request
                // as failed. Genuine cancellation is signalled with CANCEL in reset(Throwable).
                connectionHandler.encoder().writeRstStream(connection.ctx(), stream.id(), Http2Error.NO_ERROR.code(), connection.ctx().voidPromise());
                flush();
            }
        }

        @Override
        void writeHeaders(HttpResponse headers, boolean endStream, ChannelPromise promise) {
            lastStreamActivity = System.nanoTime();
            if (endStream) {
                promise = closeInputWhenWritten(promise);
            }
            Http2Headers http2Headers = toHttp2Headers(headers, promise);
            if (exposeResponseRequest) {
                Attribute<Object> attribute = connection.channel().attr(HttpAccessLogHandler.RESPONSE_REQUEST);
                attribute.set(attachment());
                try {
                    connectionHandler.encoder().writeHeaders(connection.ctx(), stream.id(), http2Headers, 0, endStream, promise);
                } finally {
                    attribute.set(null);
                }
            } else {
                connectionHandler.encoder().writeHeaders(connection.ctx(), stream.id(), http2Headers, 0, endStream, promise);
            }
        }

        @Override
        void writeData0(ByteBuf data, boolean endStream, ChannelPromise promise) {
            lastStreamActivity = System.nanoTime();
            if (endStream) {
                promise = closeInputWhenWritten(promise);
            }
            connectionHandler.encoder().writeData(connection.ctx(), stream.id(), data, 0, endStream, promise);
        }

        @Override
        void writeTrailers(HttpHeaders trailers, ChannelPromise promise) {
            lastStreamActivity = System.nanoTime();
            promise = closeInputWhenWritten(promise);
            connectionHandler.encoder().writeHeaders(connection.ctx(), stream.id(), toHttp2Headers(trailers, promise), 0, true, promise);
        }

        /**
         * Convert the headers, failing the promise of the write if they cannot be converted, e.g.
         * with an invalid {@code te} header: the promise never reaches the connection then.
         */
        private static Http2Headers toHttp2Headers(HttpResponse response, ChannelPromise promise) {
            try {
                return HttpConversionUtil.toHttp2Headers(response, true);
            } catch (RuntimeException e) {
                promise.tryFailure(e);
                throw e;
            }
        }

        private static Http2Headers toHttp2Headers(HttpHeaders trailers, ChannelPromise promise) {
            try {
                return HttpConversionUtil.toHttp2Headers(trailers, true);
            } catch (RuntimeException e) {
                promise.tryFailure(e);
                throw e;
            }
        }

        /**
         * The response is complete once the frame with the given promise has been written. If
         * the application has discarded the request body by then, tell the client to stop
         * sending it. The check happens on completion rather than up front because the body is
         * usually closed after the response was written, while the final frame may still be
         * queued in the flow controller.
         *
         * @param promise The promise of the END_STREAM frame
         * @return The promise to use for the write
         */
        private ChannelPromise closeInputWhenWritten(ChannelPromise promise) {
            ChannelPromise unvoided = promise.unvoid();
            unvoided.addListener(future -> {
                if (closeInput) {
                    closeInput();
                }
            });
            return unvoided;
        }
    }

    private static final class StacklessStreamClosedChannelException extends ClosedChannelException {
        // a shared instance by design: the exception is stackless
        @SuppressWarnings("StaticAssignmentOfThrowable")
        static final StacklessStreamClosedChannelException INSTANCE = new StacklessStreamClosedChannelException();

        @Override
        public String getMessage() {
            return "HTTP2 peer cancelled request stream";
        }

        @Override
        public Throwable fillInStackTrace() {
            return this;
        }
    }

    private static final class StacklessHttp2Exception extends Http2Exception {
        StacklessHttp2Exception(Http2Error error) {
            super(error, "HTTP/2 peer sent error: " + error);
        }

        @Override
        public Throwable fillInStackTrace() {
            // no stack trace
            return this;
        }
    }
}
