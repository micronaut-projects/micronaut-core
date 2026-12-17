/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.http.server.netty.multipart;

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.buffer.netty.NettyReadBufferFactory;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BaseSharedBuffer;
import io.micronaut.http.body.stream.BaseStreamingByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.body.stream.NoTrailers;
import io.micronaut.http.body.stream.SizeLimitTracker;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.FormFieldMetadata;
import io.micronaut.http.multipart.RawFormField;
import io.micronaut.http.netty.NettyHttpHeaders;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.WrappedByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.contrib.multipart.ContentDisposition;
import io.netty.contrib.multipart.FormDecoderException;
import io.netty.contrib.multipart.ParsedHeaderValue;
import io.netty.contrib.multipart.PostBodyDecoder;
import io.netty.contrib.multipart.VintageAccess;
import io.netty.contrib.multipart.TooManyFormFieldsException;
import io.netty.contrib.multipart.UndecodedDataLimitExceededException;
import io.netty.handler.codec.http.DefaultHttpHeadersFactory;
import io.netty.handler.codec.http.HttpHeaderNames;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * This class parses a {@link ByteBody} into a sequence of {@link RawFormField}s.
 *
 * @since 5.0.0
 * @author Jonas Konrad
 */
@Internal
public final class FormDemuxer implements BufferConsumer {
    private static final Logger LOG = LoggerFactory.getLogger(FormDemuxer.class);
    /**
     * The input the decoder holds without an event before {@link #feedDecoder} collects input.
     */
    private static final int MIN_DEFERRED_INPUT = 8192;
    private static final DefaultHttpHeadersFactory PART_HEADERS_FACTORY = DefaultHttpHeadersFactory.headersFactory().withValidation(false);
    private final PostBodyDecoder decoder;
    // the URL-encoded decoder whose content is kept as it appears, or null to decode the content
    private final VintageAccess.@Nullable UrlEncodedDecoder undecoded;
    // whether the undecoded content is validated like the decoded content would be
    private final boolean validateUndecoded;
    /**
     * Finds the close delimiter of a multipart body, {@code null} for another body.
     */
    @Nullable
    private final CloseDelimiter closeDelimiter;
    private final ByteBodyFactory byteBodyFactory;
    @Nullable
    private final EventLoop eventLoop;
    private final SizeLimitTracker.TrackerPair totalTracker;
    private final BodySizeLimits fieldLimits;
    private final boolean singleBuffer;
    @Nullable
    private final Upstream upstream;

    /**
     * The fields, buffered until they are requested. The upstream is started when the fields are
     * subscribed to, and the fields that are not delivered are closed.
     */
    private final UnicastFieldPublisher<RawFormField> sink = new UnicastFieldPublisher<>(RawFormField::close, this::startUpstream, this::cancel);

    @Nullable
    private State state = new BeforeField(null);

    private boolean fieldsPublisherCancelled = false;
    private long unacknowledged = 0;
    private boolean decodeFailure = false;
    /**
     * Input that has not been given to the decoder yet, see {@link #feedDecoder}.
     */
    @Nullable
    private ByteBuf pendingInput;
    /**
     * The number of bytes given to the decoder since it last produced an event.
     */
    private long heldInput = 0;
    /**
     * The undecoded limit of the decoder, see {@link #feedDecoder}.
     */
    private final long undecodedLimit;

    /**
     * @param decoder           The decoder
     * @param multipartBoundary The boundary of a multipart body, whose close delimiter must end
     *                          the body: a body that ends before it, e.g. a truncated upload, fails
     *                          like a malformed body. {@code null} for a body without one, e.g.
     *                          URL-encoded data
     * @param charset           The charset of the decoder, which it encodes the boundary with
     * @param channel           The channel
     * @param fieldLimits       The limits of a field
     * @param totalLimits       The limits of the form
     * @param byteBody          The body
     */
    public FormDemuxer(PostBodyDecoder decoder, @Nullable String multipartBoundary, Charset charset, Channel channel, BodySizeLimits fieldLimits, BodySizeLimits totalLimits, ByteBody byteBody) {
        this(decoder, multipartBoundary, charset, channel, fieldLimits, totalLimits, byteBody, Content.DECODED);
    }

    /**
     * @param decoder           The decoder
     * @param multipartBoundary The boundary of a multipart body, {@code null} for URL-encoded data
     * @param charset           The charset of the decoder, which it encodes the boundary with
     * @param channel           The channel
     * @param fieldLimits       The limits of a field
     * @param totalLimits       The limits of the form
     * @param byteBody          The body
     * @param content           Whether the content of the fields is decoded, e.g. percent-decoded for
     *                          URL-encoded data, or kept as it appears in the body. The limits and the
     *                          validation of the form apply either way
     */
    public FormDemuxer(PostBodyDecoder decoder, @Nullable String multipartBoundary, Charset charset, Channel channel, BodySizeLimits fieldLimits,
                       BodySizeLimits totalLimits, ByteBody byteBody, Content content) {
        this.decoder = decoder;
        // a multipart field is not encoded: its content is the same either way
        this.undecoded = content != Content.DECODED && decoder instanceof VintageAccess.UrlEncodedDecoder urlEncoded ? urlEncoded : null;
        this.validateUndecoded = content == Content.UNDECODED_VALIDATED;
        this.closeDelimiter = multipartBoundary == null ? null : CloseDelimiter.of(multipartBoundary, charset);
        this.fieldLimits = fieldLimits;
        this.undecodedLimit = Math.min(fieldLimits.maxBufferSize(), totalLimits.maxBufferSize());
        if (byteBody instanceof AvailableByteBody abb) {
            // NettyBodyAnnotationBinder triggers this branch from outside the EventLoop sometimes,
            // and requires immediate results, without waiting for the EventLoop. That means we
            // need to take some special measures.

            this.singleBuffer = true;
            this.eventLoop = null;
            // we need to use a reactive byteBodyFactory here so we don't need to wait for the event loop
            this.byteBodyFactory = new ByteBodyFactory(NettyByteBufferFactory.DEFAULT, NettyReadBufferFactory.of(channel.alloc())) {
            };
            this.totalTracker = SizeLimitTracker.notThreadSafe(totalLimits);
            upstream = null;
            add(abb.toReadBuffer());
            complete();
        } else {
            this.singleBuffer = false;
            this.eventLoop = channel.eventLoop();
            this.byteBodyFactory = new NettyByteBodyFactory(channel);
            this.totalTracker = SizeLimitTracker.notThreadSafe(totalLimits).makeBothAtomic();
            try (var s = byteBodyFactory.toStreaming(byteBody)) {
                this.upstream = s.primary(this);
            }
            // we delay streaming until the upstream is set, so let's do that now.
            if (eventLoop.inEventLoop()) {
                devolveIfStillBuffering();
            } else {
                eventLoop.execute(this::devolveIfStillBuffering);
            }
        }
    }

    private void devolveIfStillBuffering() {
        assert eventLoop == null || eventLoop.inEventLoop();
        if (state instanceof OptimisticBufferingContent opt) {
            try {
                opt.devolveToStreaming(false);
            } catch (Exception e) {
                handleDecoderException(e);
                return;
            }
        }
        // the data the body had buffered was added before the upstream was set, so it has not
        // been acknowledged. If no part is waiting for a consumer, nothing else would acknowledge
        // it, and the upstream would stop reading once that much is outstanding. If that data
        // already failed the form, the upstream is told here that the rest may be discarded. A
        // form that the buffered data already completed needs neither
        if (state != null || decodeFailure) {
            updateUpstreamDemand();
        }
    }

    /**
     * The fields of the form, for a single subscriber.
     *
     * @return The fields
     */
    public Publisher<RawFormField> fields() {
        return sink;
    }

    private void startUpstream() {
        if (upstream != null) {
            upstream.start();
        }
    }

    private void cancel() {
        if (eventLoop != null && !eventLoop.inEventLoop()) {
            eventLoop.execute(this::cancel);
            return;
        }

        fieldsPublisherCancelled = true;
        updateUpstreamDemand();
    }

    private void handleDecoderException(Exception e) {
        assert eventLoop == null || eventLoop.inEventLoop();
        decodeFailure = true;

        if (e instanceof TooManyFormFieldsException) {
            e = new ContentLengthExceededException("Number of form fields exceeds configured limit");
        } else if (e instanceof UndecodedDataLimitExceededException) {
            e = new ContentLengthExceededException("Length of buffered form field exceeds configured limit");
        } else if (e instanceof FormDecoderException) {
            // a malformed body. The message of the decoder stays in the cause, out of the response
            HttpStatusException badRequest = new HttpStatusException(HttpStatus.BAD_REQUEST, "Malformed form body");
            badRequest.initCause(e);
            e = badRequest;
        }

        if (state instanceof StreamingContent sc) {
            sc.baseSharedBuffer.error(e);
        }
        if (!sink.error(e)) {
            LOG.debug("Failed to forward decoder failure", e);
        }
        updateUpstreamDemand();
        eof();
    }

    /**
     * @return {@code true} iff the decoder produced an event
     */
    private boolean forwardOutput() {
        assert eventLoop == null || eventLoop.inEventLoop();
        boolean produced = false;
        while (state != null) {
            PostBodyDecoder.Event event = decoder.next();
            if (event == null) {
                // delay until all available input is processed
                if (upstream != null && state instanceof OptimisticBufferingContent opt) {
                    opt.devolveToStreaming(false);
                }
                break;
            } else {
                produced = true;
                state.accept(event);
            }
        }
        return produced;
    }

    /**
     * Give input to the decoder. When the decoder has no event for some input, e.g. a long field
     * name, it scans all of that input again for every piece that follows. Input that arrives in
     * small pieces is therefore collected until there is at least as much as the decoder is
     * holding, so the decoder scans each byte only a few times, however small the pieces are.
     * While the decoder holds less than {@link #MIN_DEFERRED_INPUT}, input is given to it right
     * away, so a short field name or header is decoded as soon as it is complete.
     *
     * @param buf The input
     */
    private void feedDecoder(ByteBuf buf) {
        ByteBuf pending = pendingInput;
        long pendingBytes = pending == null ? 0 : pending.readableBytes();
        if (heldInput + pendingBytes + buf.readableBytes() > undecodedLimit) {
            // the decoder enforces the undecoded limit on the input it holds, so it is given all
            // input that may exceed the limit
            if (pending != null) {
                pendingInput = null;
                try {
                    decode(pending);
                } catch (RuntimeException e) {
                    buf.release();
                    throw e;
                }
            }
            decode(buf);
            return;
        }
        if (pending == null) {
            if (heldInput < MIN_DEFERRED_INPUT || buf.readableBytes() >= heldInput) {
                decode(buf);
                return;
            }
            pending = buf.alloc().buffer(buf.readableBytes());
            pendingInput = pending;
        }
        try {
            pending.writeBytes(buf);
        } finally {
            buf.release();
        }
        if (pending.readableBytes() >= heldInput) {
            pendingInput = null;
            decode(pending);
        }
    }

    private void decode(ByteBuf buf) {
        if (state == null) {
            // the form has ended, e.g. the input decoded just before made its reader cancel:
            // the decoder is closed and would keep this input without ever releasing it
            buf.release();
            return;
        }
        int n = buf.readableBytes();
        decoder.add(buf);
        if (forwardOutput()) {
            heldInput = 0;
        } else {
            heldInput += n;
        }
    }

    private void releasePendingInput() {
        ByteBuf pending = pendingInput;
        if (pending != null) {
            pendingInput = null;
            pending.release();
        }
    }

    private void updateUpstreamDemand() {
        if (upstream == null) {
            return;
        }

        if (decodeFailure || state == null) {
            upstream.allowDiscard();
            return;
        }

        if (state instanceof StreamingContent sc) {
            if (fieldsPublisherCancelled && sc.cancelled) {
                eof();
                upstream.allowDiscard();
                return;
            }
            // check whether there's backpressure from the streaming state.
            if (!sc.hasDemand()) {
                return;
            }
        } else {
            if (fieldsPublisherCancelled) {
                eof();
                upstream.allowDiscard();
                return;
            }
            // non-streaming states have infinite demand.
        }

        long unacknowledged = this.unacknowledged;
        if (unacknowledged > 0) {
            this.unacknowledged = 0;
            upstream.onBytesConsumed(unacknowledged);
        }
    }

    private void emit(FormFieldMetadata metadata, ByteBody content) {
        assert eventLoop == null || eventLoop.inEventLoop();
        CloseableByteBody moved = content.move();
        if (!sink.offer(new RawFormField(metadata, moved))) {
            moved.close();
        }
    }

    /**
     * The form is decoded as it arrives, and held to the limits of a form: those of the decoder,
     * of a field and of the form. The bytes of the request that arrived before the form is read,
     * e.g. with the headers, are not held to the buffer limit of the request as a whole.
     *
     * @return {@code true}
     */
    @Override
    public boolean isUnbuffered() {
        return true;
    }

    @Override
    public void add(ReadBuffer rb) {
        assert eventLoop == null || eventLoop.inEventLoop();

        if (state == null) {
            rb.close();
            return;
        }

        unacknowledged += rb.readable();
        try {
            ByteBuf buf = NettyReadBufferFactory.toByteBuf(rb);
            if (closeDelimiter != null) {
                closeDelimiter.scan(buf);
            }
            // the decoder input is a view the decoder may write into; feedDecoder collects small pieces
            feedDecoder(decoderInput(buf));
        } catch (Exception e) {
            handleDecoderException(e);
            return;
        }
        updateUpstreamDemand();
    }

    /**
     * The input for the decoder. The decoder cumulates into the first buffer it is given: it
     * writes the next input into that buffer and compacts it in place. The bytes of a body can be
     * shared with another reader, e.g. a copy of the form that a filter decodes as it arrives
     * while the bytes are buffered for the route: writing into them corrupts the form the route
     * reads. The multipart decoder is given a composite view of the input, which it extends with
     * components and compacts by dropping them, without writing into the bytes. The URL-encoded
     * decoder also percent-decodes the names, and the values that end its input, in place: it is
     * given a private copy of the input, which is small, as the form is buffered.
     *
     * @param input The input, owned by the view
     * @return The view
     */
    private ByteBuf decoderInput(ByteBuf input) {
        if (decoder instanceof VintageAccess.UrlEncodedDecoder) {
            try {
                return input.alloc().buffer(input.readableBytes()).writeBytes(input);
            } finally {
                input.release();
            }
        }
        if (singleBuffer) {
            // The entire body is in a single buffer and decoder.add is called once, so no
            // cumulation occurs. Avoid CompositeByteBuf overhead during delimiter scanning and
            // slice large parts directly without copying.
            return new SlicingByteBuf(input);
        }
        // a composite of its own for every input: the decoder replaces its buffer by the next input
        // once it has read all of it, which it can do without an event, e.g. in the epilogue, so
        // an input given as it is could become the buffer that the decoder writes into
        return new SlicingCompositeByteBuf(input.alloc(), input.isDirect(), 16).addComponent(true, input);
    }

    @Override
    public void complete() {
        assert eventLoop == null || eventLoop.inEventLoop();
        try {
            ByteBuf pending = pendingInput;
            if (pending != null) {
                pendingInput = null;
                decoder.add(pending);
            }
            decoder.endInput();
            // the end of the input completes the last field, which the decoder validates then,
            // e.g. a percent escape it was waiting on the rest of
            forwardOutput();
        } catch (Exception e) {
            handleDecoderException(e);
            return;
        }
        if (state == null) {
            return;
        }
        if (closeDelimiter != null && (!closeDelimiter.found() || !(state instanceof BeforeField bf && bf.mixedHeaders == null))) {
            // the decoder ends the last part with the end of the input: a truncated body, or one
            // with another closing boundary, would be read as a shorter form. The scan for the
            // close delimiter does not know where in the body it is, e.g. in the headers of a
            // part, so a part that is still open fails the body too
            handleDecoderException(new HttpStatusException(HttpStatus.BAD_REQUEST, "The multipart body ended before its closing boundary"));
            return;
        }
        eof();
    }

    @Override
    public void discard() {
        assert eventLoop == null || eventLoop.inEventLoop();
        if (state instanceof StreamingContent sc) {
            sc.baseSharedBuffer.discard();
        }
        eof();
    }

    @Override
    public void error(Throwable e) {
        assert eventLoop == null || eventLoop.inEventLoop();
        if (decodeFailure) {
            // the decoder failure is forwarded to the consumers. Forwarding it allows the upstream
            // to discard the rest of the body, which must not replace the failure
            return;
        }
        if (state instanceof StreamingContent sc) {
            sc.baseSharedBuffer.error(e);
        }
        if (!sink.error(e)) {
            LOG.debug("Failed to forward failure", e);
        }
        eof();
    }

    private void eof() {
        if (state != null) {
            if (state instanceof OptimisticBufferingContent opt) {
                opt.close();
            }
            state = null;
            releasePendingInput();
            decoder.close();
            sink.complete();
        }
    }

    /**
     * How the content of the fields is read.
     */
    public enum Content {
        /**
         * Decoded, e.g. percent-decoded for URL-encoded data.
         */
        DECODED,
        /**
         * As it appears in the body, for a decoder that validates nothing when it decodes the
         * content, e.g. without the quirks that refuse malformed percent escapes.
         */
        UNDECODED,
        /**
         * As it appears in the body, validated like the decoded content, for a decoder that
         * refuses malformed percent escapes.
         */
        UNDECODED_VALIDATED
    }

    /**
     * @return The content of the current {@link PostBodyDecoder.Event#CONTENT} event, decoded or as
     * it appears in the body
     */
    private ByteBuf content() {
        VintageAccess.UrlEncodedDecoder urlEncoded = undecoded;
        if (urlEncoded == null) {
            return decoder.decodedContent();
        }
        ByteBuf content = urlEncoded.undecodedContent();
        if (!validateUndecoded) {
            return content;
        }
        // validated like the decoded content, e.g. the percent escapes the decoder refuses: the
        // decoder does not split an escape between two contents. The decoder reads the content
        // without changing it and returns the decoded bytes in a buffer of their own; a duplicate
        // keeps the reader index of the content
        try {
            urlEncoded.decodeComponent(content.duplicate(), false, true).release();
        } catch (RuntimeException e) {
            content.release();
            throw e;
        }
        return content;
    }

    private static RuntimeException unexpectedEvent(PostBodyDecoder.Event event) {
        return new IllegalStateException("Unexpected event " + event);
    }

    /**
     * Finds the close delimiter of a multipart body ({@code --boundary--} at the start of a line)
     * in the bytes of the body as they arrive, see RFC 2046, section 5.1.1. The boundary does not
     * occur in the content of a part, so its first occurrence ends the body; the epilogue that
     * may follow is ignored. Like the decoder, a line may end with CRLF or with a bare LF, and the
     * boundary is encoded with the charset of the decoder.
     */
    private static final class CloseDelimiter {
        /**
         * The delimiter that follows the LF, {@code --boundary--}.
         */
        private final byte[] delimiter;
        /**
         * The number of bytes of {@code LF--boundary--} matched so far, at the end of the bytes
         * that were scanned. The boundary contains no LF, so a match can only start at an LF. The
         * first delimiter of a body that has no preamble is not preceded by a line break: the
         * body starts as if it followed one.
         */
        private int matched = 1;
        private boolean found;

        private CloseDelimiter(byte[] delimiter) {
            this.delimiter = delimiter;
        }

        /**
         * @param boundary The boundary of the body
         * @param charset  The charset the decoder encodes the boundary with
         * @return The matcher, or {@code null} if the boundary is not usable, i.e. it contains a
         * line break, which the decoder could never match either, or the charset cannot encode
         */
        @Nullable
        static CloseDelimiter of(String boundary, Charset charset) {
            if (!charset.canEncode()) {
                // the decoder fails on such a body when it searches for the boundary
                return null;
            }
            byte[] encoded = ("--" + boundary).getBytes(charset);
            for (byte b : encoded) {
                if (b == '\n' || b == '\r') {
                    return null;
                }
            }
            byte[] delimiter = Arrays.copyOf(encoded, encoded.length + 2);
            delimiter[encoded.length] = '-';
            delimiter[encoded.length + 1] = '-';
            return new CloseDelimiter(delimiter);
        }

        boolean found() {
            return found;
        }

        void scan(ByteBuf buf) {
            if (found) {
                return;
            }
            int i = buf.readerIndex();
            int end = buf.writerIndex();
            int m = matched;
            while (i < end) {
                if (m == 0) {
                    // jump to the next line
                    int lf = buf.indexOf(i, end, (byte) '\n');
                    if (lf == -1) {
                        break;
                    }
                    m = 1;
                    i = lf + 1;
                    continue;
                }
                byte b = buf.getByte(i++);
                if (b == delimiter[m - 1]) {
                    if (++m > delimiter.length) {
                        found = true;
                        return;
                    }
                } else {
                    m = b == '\n' ? 1 : 0;
                }
            }
            matched = m;
        }
    }

    private abstract static sealed class State {
        abstract void accept(PostBodyDecoder.Event event);
    }

    private final class BeforeField extends State {
        private final @Nullable Headers mixedHeaders;

        BeforeField(@Nullable Headers mixedHeaders) {
            this.mixedHeaders = mixedHeaders;
        }

        @Override
        void accept(PostBodyDecoder.Event event) {
            if (event == PostBodyDecoder.Event.BEGIN_FIELD) {
                state = new Headers(mixedHeaders);
            } else if (event == PostBodyDecoder.Event.FIELD_COMPLETE && mixedHeaders != null) {
                state = new BeforeField(null);
            } else {
                throw unexpectedEvent(event);
            }
        }
    }

    private final class Headers extends State {
        private final @Nullable Headers mixedHeaders;
        /**
         * The headers of a multipart part, created for the first one. A url-encoded field has
         * none of its own, so it does not allocate them.
         */
        private io.netty.handler.codec.http.@Nullable HttpHeaders partHeaders = null;

        @Nullable
        private ContentDisposition disposition = null;
        /**
         * The Content-Length of the part as sent, not validated yet.
         */
        @Nullable
        private String contentLength = null;
        @Nullable
        private MediaType mediaType = null;

        Headers(@Nullable Headers mixedHeaders) {
            this.mixedHeaders = mixedHeaders;
        }

        FormFieldMetadata computeMetadata() {
            FormFieldMetadata fromMixed = mixedHeaders == null ? FormFieldMetadata.EMPTY : mixedHeaders.computeMetadata();
            return new FormFieldMetadata(
                Optional.ofNullable(disposition).map(ContentDisposition::name).orElse(fromMixed.name()),
                disposition == null ? null : disposition.fileName(),
                Optional.ofNullable(mediaType).orElse(fromMixed.mediaType()),
                partHeaders == null || partHeaders.isEmpty() ? NoTrailers.HEADERS : new NettyHttpHeaders(partHeaders, ConversionService.SHARED)
            );
        }

        @Override
        void accept(PostBodyDecoder.Event event) {
            if (event == PostBodyDecoder.Event.HEADER) {
                if (!(decoder instanceof VintageAccess.UrlEncodedDecoder)) {
                    // the headers of a multipart part; a url-encoded field has none of its own
                    io.netty.handler.codec.http.HttpHeaders h = partHeaders;
                    if (h == null) {
                        // not validated, as before: the decoder has parsed them already
                        h = PART_HEADERS_FACTORY.newHeaders();
                        partHeaders = h;
                    }
                    h.add(decoder.headerName(), decoder.headerValue());
                }
                ParsedHeaderValue parsedHeaderValue = decoder.parsedHeaderValue();
                if (parsedHeaderValue instanceof ContentDisposition cd) {
                    this.disposition = cd;
                } else if (HttpHeaderNames.CONTENT_TYPE.contentEqualsIgnoreCase(decoder.headerName())) {
                    this.mediaType = MediaType.of(decoder.headerValue());
                } else if (HttpHeaderNames.CONTENT_LENGTH.contentEqualsIgnoreCase(decoder.headerName())) {
                    this.contentLength = decoder.headerValue();
                }
            } else if (event == PostBodyDecoder.Event.HEADERS_COMPLETE) {
                state = new OptimisticBufferingContent(this);
            } else if (event == PostBodyDecoder.Event.BEGIN_MIXED && mixedHeaders == null) {
                state = new Headers(this);
            } else {
                throw unexpectedEvent(event);
            }
        }
    }

    private final class OptimisticBufferingContent extends State {
        private final Headers headers;
        private final List<ByteBuf> buffers = new ArrayList<>(1);
        private final SizeLimitTracker.TrackerPair tracker = SizeLimitTracker.combine(SizeLimitTracker.notThreadSafe(fieldLimits), totalTracker);

        OptimisticBufferingContent(Headers headers) {
            this.headers = headers;
        }

        @Override
        void accept(PostBodyDecoder.Event event) {
            if (event == PostBodyDecoder.Event.CONTENT) {
                ByteBuf content = content();
                buffers.add(content);
                if (tracker.add(content.readableBytes()) != null) {
                    this.devolveToStreaming(true);
                }
            } else if (event == PostBodyDecoder.Event.FIELD_COMPLETE) {
                ByteBuf combined;
                if (buffers.isEmpty()) {
                    combined = Unpooled.EMPTY_BUFFER;
                } else if (buffers.size() == 1) {
                    combined = buffers.getFirst();
                } else {
                    CompositeByteBuf composite = buffers.getFirst().alloc().compositeBuffer(buffers.size());
                    for (ByteBuf buffer : buffers) {
                        composite.addComponent(true, buffer);
                    }
                    combined = composite;
                }
                FormFieldMetadata metadata = headers.computeMetadata();
                buffers.clear(); // avoid double release
                // sizes already checked above
                try (CloseableByteBody body = byteBodyFactory.adapt(((NettyReadBufferFactory) byteBodyFactory.readBufferFactory()).adapt(combined))) {
                    emit(metadata, body);
                }

                state = new BeforeField(headers.mixedHeaders);
            } else {
                throw unexpectedEvent(event);
            }
        }

        void close() {
            for (ByteBuf buffer : buffers) {
                buffer.release();
            }
            buffers.clear();
        }

        void devolveToStreaming(boolean fromOverflow) {
            StreamingContent sc = new StreamingContent(headers);
            state = sc;
            try (sc.rootBody) {
                // do this early in case there's an error
                FormFieldMetadata metadata = headers.computeMetadata();

                for (int i = 0; i < buffers.size(); i++) {
                    if (!fromOverflow || i != buffers.size() - 1) {
                        // remove the buffer from the tracker, the SC will track on its own.
                        // on overflow, we didn't add the last buffer to the tracker, so skip that one.
                        tracker.subtract(buffers.get(i).readableBytes());
                    }
                }

                // before any content is added: the declared length is charged to the field and
                // form limits in full, and the content that follows is not charged again
                sc.baseSharedBuffer.setExpectedLengthFrom(headers.contentLength);

                for (int i = 0; i < buffers.size(); i++) {
                    ByteBuf buffer = buffers.get(i);
                    // the SC owns the buffer from here, also if the add fails, e.g. on more
                    // content than the declared length
                    buffers.set(i, Unpooled.EMPTY_BUFFER);
                    sc.add(buffer);
                }
                buffers.clear();

                emit(metadata, sc.rootBody);
            } finally {
                close();
            }
        }
    }

    private final class StreamingContent extends State implements Upstream {
        private final @Nullable Headers mixedHeaders;
        private final BaseSharedBuffer baseSharedBuffer;
        private final BaseStreamingByteBody<?> rootBody;
        private long unacknowledged = 0;
        private boolean cancelled = false;

        StreamingContent(Headers headers) {
            this.mixedHeaders = headers.mixedHeaders;

            ByteBodyFactory.StreamingBody streamingBody = byteBodyFactory.createStreamingBody(fieldLimits, this);
            this.baseSharedBuffer = streamingBody.sharedBuffer();
            this.baseSharedBuffer.addSizeLimitTrackers(totalTracker);
            this.rootBody = streamingBody.rootBody();
        }

        void add(ByteBuf content) {
            unacknowledged += content.readableBytes();
            baseSharedBuffer.add(((NettyReadBufferFactory) byteBodyFactory.readBufferFactory()).adapt(content));
        }

        @Override
        void accept(PostBodyDecoder.Event event) {
            if (event == PostBodyDecoder.Event.CONTENT) {
                add(content());
            } else if (event == PostBodyDecoder.Event.FIELD_COMPLETE) {
                baseSharedBuffer.complete();
                if (fieldsPublisherCancelled) {
                    eof();
                } else {
                    state = new BeforeField(mixedHeaders);
                }
            } else {
                throw unexpectedEvent(event);
            }
        }

        @Override
        public void onBytesConsumed(long bytesConsumed) {
            if (eventLoop != null && !eventLoop.inEventLoop()) {
                eventLoop.execute(() -> onBytesConsumed(bytesConsumed));
                return;
            }
            long newUnacknowledged = unacknowledged - bytesConsumed;
            if (newUnacknowledged > unacknowledged) {
                // guard against underflow
                unacknowledged = Long.MIN_VALUE;
            } else {
                unacknowledged = newUnacknowledged;
            }
            updateUpstreamDemand();
        }

        @Override
        public void allowDiscard() {
            if (state != this) {
                // shortcut
                return;
            }
            if (eventLoop != null && !eventLoop.inEventLoop()) {
                eventLoop.execute(this::allowDiscard);
                return;
            }
            unacknowledged = Long.MIN_VALUE;
            cancelled = true;
            updateUpstreamDemand();
        }

        boolean hasDemand() {
            return unacknowledged <= 0;
        }
    }

    /**
     * Wraps a single flat {@link ByteBuf} for {@link io.netty.contrib.multipart.PostBodyDecoder}
     * when the full body is already available: large {@link #readBytes(int)} calls return a
     * zero-copy retained slice instead of allocating and copying into a new buffer, while small
     * reads copy so a tiny field cannot pin a large request buffer.
     */
    private static final class SlicingByteBuf extends WrappedByteBuf {
        private static final int SLICE_THRESHOLD = 1024;

        SlicingByteBuf(ByteBuf buf) {
            super(buf);
        }

        @Override
        public ByteBuf readBytes(int length) {
            if (length >= SLICE_THRESHOLD) {
                return buf.readRetainedSlice(length);
            }
            return super.readBytes(length);
        }
    }

    /**
     * A {@link CompositeByteBuf} for streaming multipart decoding whose large
     * {@link #readBytes(int)} calls slice directly from the underlying component when the requested
     * range fits within a single component, avoiding buffer allocation and copying without pinning
     * the composite or other components.
     */
    static final class SlicingCompositeByteBuf extends CompositeByteBuf {
        private static final int SLICE_THRESHOLD = 1024;

        SlicingCompositeByteBuf(ByteBufAllocator alloc, boolean direct, int maxNumComponents) {
            super(alloc, direct, maxNumComponents);
        }

        @Override
        public ByteBuf readBytes(int length) {
            if (length >= SLICE_THRESHOLD) {
                checkReadableBytes(length);
                int rIdx = readerIndex();
                int startComp = toComponentIndex(rIdx);
                int endComp = toComponentIndex(rIdx + length - 1);
                if (startComp == endComp) {
                    int compOffset = toByteIndex(startComp);
                    // a view of the bytes of the component, which may start anywhere in the
                    // buffer that was added: component(int) is a duplicate of that whole buffer
                    ByteBuf slice = componentSlice(startComp).retainedSlice(rIdx - compOffset, length);
                    readerIndex(rIdx + length);
                    return slice;
                }
            }
            return super.readBytes(length);
        }
    }
}
