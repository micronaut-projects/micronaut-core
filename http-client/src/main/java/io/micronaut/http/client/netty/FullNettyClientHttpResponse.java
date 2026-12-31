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

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValuesMap;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.client.internal.RedecodedResponse;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.Cookies;
import io.micronaut.http.netty.NettyHttpHeaders;
import io.micronaut.http.netty.NettyHttpResponseBuilder;
import io.micronaut.http.netty.cookies.NettyCookies;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpHeadersFactory;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.EmptyHttpHeaders;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Wraps a Netty {@link FullHttpResponse} for consumption by the {@link io.micronaut.http.client.HttpClient}.
 *
 * @param <B> The response type
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public class FullNettyClientHttpResponse<B> implements HttpResponse<B>, NettyHttpResponseBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(NettyHttpClient.class);
    private static final byte[] EMPTY_BYTES = new byte[0];

    private final NettyHttpHeaders headers;
    /**
     * The headers the body is decoded with: those of this response, or of its mutable copy.
     */
    private final HttpHeaders decodingHeaders;
    private final NettyCookies nettyCookies;
    private final MutableConvertibleValues<Object> attributes;
    private final io.netty.handler.codec.http.HttpResponse nettyHttpResponse;
    private final ByteBuf unpooledContent;
    private final Map<Argument, Optional> convertedBodies = new ConcurrentHashMap<>();
    private final MessageBodyHandlerRegistry handlerRegistry;
    /**
     * The type the body is decoded into when it is read, or {@code null} if it is not decoded.
     */
    @Nullable
    private final Argument<B> decodedType;
    /**
     * The failure to report when the body cannot be decoded into the {@link #decodedType}.
     */
    private final @Nullable BiFunction<Exception, FullHttpResponse, RuntimeException> decodingFailure;
    /**
     * The body decoded into the {@link #decodedType}, set before {@link #bodyDecoded}.
     */
    private @Nullable B body;
    private volatile boolean bodyDecoded;
    private final ConversionService conversionService;

    /**
     * @param fullHttpResponse       The full Http response
     * @param handlerRegistry        The message body handler registry
     * @param bodyType               The body type
     * @param convertBody            Whether to auto convert the body to bodyType
     * @param conversionService      The conversion service
     */
    FullNettyClientHttpResponse(
        FullHttpResponse fullHttpResponse,
        MessageBodyHandlerRegistry handlerRegistry,
        @Nullable
        Argument<B> bodyType,
        boolean convertBody,
        ConversionService conversionService
    ) {
        this(fullHttpResponse, handlerRegistry, conversionService, decodedType(bodyType, convertBody), null);
        // decoded right away
        getBody();
    }

    /**
     * A response whose body is decoded into the body type when it is read first.
     *
     * @param fullHttpResponse  The full Http response
     * @param handlerRegistry   The message body handler registry
     * @param bodyType          The body type
     * @param conversionService The conversion service
     * @param decodingFailure   The failure to report when the body cannot be decoded into the body type
     */
    FullNettyClientHttpResponse(
        FullHttpResponse fullHttpResponse,
        MessageBodyHandlerRegistry handlerRegistry,
        @Nullable
        Argument<B> bodyType,
        ConversionService conversionService,
        BiFunction<Exception, FullHttpResponse, RuntimeException> decodingFailure
    ) {
        this(fullHttpResponse, handlerRegistry, conversionService, decodedType(bodyType, true), decodingFailure);
    }

    private FullNettyClientHttpResponse(
        FullHttpResponse fullHttpResponse,
        MessageBodyHandlerRegistry handlerRegistry,
        ConversionService conversionService,
        @Nullable
        Argument<B> decodedType,
        @Nullable
        BiFunction<Exception, FullHttpResponse, RuntimeException> decodingFailure
    ) {
        this.decodedType = decodedType;
        this.decodingFailure = decodingFailure;
        this.conversionService = conversionService;
        this.headers = new NettyHttpHeaders(fullHttpResponse.headers(), conversionService);
        this.decodingHeaders = headers;
        this.attributes = new MutableConvertibleValuesMap<>();
        this.nettyHttpResponse = fullHttpResponse;
        if (fullHttpResponse instanceof DetachedFullHttpResponse) {
            // already copied by detach(), share it instead of copying again
            this.unpooledContent = fullHttpResponse.content();
        } else {
            // this class doesn't really have lifecycle management (we don't make the user release()
            // it), so we have to copy the data to a non-refcounted buffer.
            this.unpooledContent = detachContent(fullHttpResponse.content());
        }
        this.handlerRegistry = handlerRegistry;
        this.nettyCookies = new NettyCookies(fullHttpResponse.headers(), conversionService);
    }

    /**
     * The given response, decoding its body with the current values of other headers. What it
     * decoded already is kept for the same {@code Content-Type}.
     *
     * @param received        The response
     * @param decodingHeaders The headers
     */
    private FullNettyClientHttpResponse(FullNettyClientHttpResponse<B> received, HttpHeaders decodingHeaders) {
        this.headers = received.headers;
        this.decodingHeaders = decodingHeaders;
        this.nettyCookies = received.nettyCookies;
        this.attributes = received.attributes;
        this.nettyHttpResponse = received.nettyHttpResponse;
        this.unpooledContent = received.unpooledContent;
        this.handlerRegistry = received.handlerRegistry;
        this.conversionService = received.conversionService;
        this.decodedType = received.decodedType;
        this.decodingFailure = received.decodingFailure;
        if (Objects.equals(headers.get(HttpHeaders.CONTENT_TYPE), decodingHeaders.get(HttpHeaders.CONTENT_TYPE))) {
            this.convertedBodies.putAll(received.convertedBodies);
        }
    }

    /**
     * Build a response whose content is an unreleasable heap copy of the given (possibly pooled)
     * buffer. The copy is made exactly once: the returned response does not need to be released
     * and can be passed to any number of {@link FullNettyClientHttpResponse} constructors without
     * further copies. The given buffer is not released.
     *
     * @param original The response line and headers
     * @param content  The body, not released by this method
     * @return A response backed by a detached copy of the content
     */
    static FullHttpResponse detach(io.netty.handler.codec.http.HttpResponse original, ByteBuf content) {
        var copy = new DetachedFullHttpResponse(
            original.protocolVersion(),
            original.status(),
            detachContent(content),
            original.headers(),
            EmptyHttpHeaders.INSTANCE
        );
        copy.setDecoderResult(original.decoderResult());
        return copy;
    }

    private static ByteBuf detachContent(ByteBuf content) {
        int n = content.readableBytes();
        byte[] bytes = n == 0 ? EMPTY_BYTES : ByteBufUtil.getBytes(content, content.readerIndex(), n, true);
        return Unpooled.unreleasableBuffer(Unpooled.wrappedBuffer(bytes));
    }

    @Override
    public String reason() {
        return this.nettyHttpResponse.status().reasonPhrase();
    }

    @Override
    public int code() {
        return this.nettyHttpResponse.status().code();
    }

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }

    @Override
    public Cookies getCookies() {
        return nettyCookies;
    }

    @Override
    public Optional<Cookie> getCookie(String name) {
        return nettyCookies.findCookie(name);
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        return attributes;
    }

    @Override
    public Optional<B> getBody() {
        if (!bodyDecoded) {
            body = decodedType == null ? null : getBody(decodedType).orElse(null);
            bodyDecoded = true;
        }
        return Optional.ofNullable(body);
    }

    @Override
    public <T> Optional<T> getBody(Class<T> type) {
        if (type == null) {
            return Optional.empty();
        }
        return getBody(Argument.of(type));
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Optional<T> getBody(Argument<T> type) {
        if (type == null) {
            return Optional.empty();
        }

        if (type.getType() == void.class) {
            return Optional.empty();
        }

        if (decodingFailure == null || !type.equals(decodedType)) {
            return decodeBody(type);
        }
        try {
            return decodeBody(type);
        } catch (Exception e) {
            throw decodingFailure.apply(e, toDecodedResponse());
        }
    }

    @SuppressWarnings("unchecked")
    private <T> Optional<T> decodeBody(Argument<T> type) {
        Optional<T> result = convertedBodies.computeIfAbsent(type, argument -> {
            final boolean isOptional = argument.getType() == Optional.class;
            final Argument finalArgument = isOptional ? argument.getFirstTypeVariable().orElse(argument) : argument;
            Optional<T> converted;
            try {
                converted = convertByteBuf(finalArgument);
            } catch (RuntimeException e) {
                if (code() < 400) {
                    throw e;
                }
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Error decoding HTTP error response body: {}", e.getMessage(), e);
                }
                converted = Optional.empty();
            }
            if (isOptional) {
                return Optional.of(converted);
            } else {
                return converted;
            }
        });

        if (LOG.isTraceEnabled() && result.isEmpty()) {
            LOG.trace("Unable to convert response body to target type {}", type.getType());
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static <B> @Nullable Argument<B> decodedType(@Nullable Argument<B> bodyType, boolean convertBody) {
        if (bodyType == null || HttpStatus.class.isAssignableFrom(bodyType.getType())) {
            return null;
        }
        Argument<B> type = HttpResponse.class.isAssignableFrom(bodyType.getType())
            ? (Argument<B>) bodyType.getFirstTypeVariable().orElse(null)
            : bodyType;
        return type != null && (convertBody || isParseableBodyType(type.getType())) ? type : null;
    }

    private static boolean isParseableBodyType(Class<?> rawBodyType) {
        return CharSequence.class.isAssignableFrom(rawBodyType) || Map.class.isAssignableFrom(rawBodyType);
    }

    private <T> Optional<T> convertByteBuf(Argument<T> type) {
        if (unpooledContent.refCnt() == 0 || unpooledContent.readableBytes() == 0) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Full HTTP response received an empty body");
            }
            if (!convertedBodies.isEmpty()) {
                for (Map.Entry<Argument, Optional> entry : convertedBodies.entrySet()) {
                    Argument existing = entry.getKey();
                    if (type.getType().isAssignableFrom(existing.getType())) {
                        //noinspection unchecked
                        return entry.getValue();
                    }
                }
            }
            return Optional.empty();
        }
        // All content operation should call slice to prevent reading the buffer completely
        Optional<MediaType> contentType = decodingHeaders.contentType();
        if (contentType.isPresent()) {
            Optional<MessageBodyReader<T>> reader = handlerRegistry.findReader(type, List.of(contentType.get()));
            if (reader.isPresent()) {
                MessageBodyReader<T> r = reader.get();
                MediaType ct = contentType.get();
                if (r.isReadable(type, ct)) {
                    return Optional.ofNullable(r.read(type, ct, decodingHeaders, NettyByteBufferFactory.DEFAULT.wrap(unpooledContent.slice())));
                }
            }
        } else if (LOG.isTraceEnabled()) {
            LOG.trace("Missing or unknown Content-Type received from server.");
        }
        // last chance, try type conversion
        Optional<T> converted = conversionService.convert(unpooledContent.slice(), ByteBuf.class, type);
        if (converted.isPresent()) {
            return converted;
        }
        // Fall back to text only after the existing conversions had their chance: a global
        // ByteBuf -> Object converter would win over Object -> List and turn a list of buffers
        // into a list of their text. Use the response charset, not the context default.
        // Limit the fallback to textual media types: decoding arbitrary binary with a charset
        // and offering it as a String would let String converters claim octet-stream bodies.
        if (!isTextual(contentType.orElse(null))) {
            return Optional.empty();
        }
        Charset charset = contentType.flatMap(MediaType::getCharset).orElse(StandardCharsets.UTF_8);
        return conversionService.convert(
                unpooledContent.slice().toString(charset), ConversionContext.of(type, null, charset));
    }

    private static boolean isTextual(@Nullable MediaType mediaType) {
        if (mediaType == null) {
            return false;
        }
        String type = mediaType.getType();
        if ("text".equalsIgnoreCase(type)) {
            return true;
        }
        if (!"application".equalsIgnoreCase(type)) {
            return false;
        }
        String subtype = mediaType.getSubtype().toLowerCase(Locale.ROOT);
        return "json".equals(subtype) || "xml".equals(subtype)
                || subtype.endsWith("+json") || subtype.endsWith("+xml");
    }

    /**
     * {@inheritDoc}
     * <p>The returned message's content is a non-reference-counted copy of the response body
     * owned by this object, so the caller does not need to (and cannot) release it.
     */
    @Override
    public FullHttpResponse toFullHttpResponse() {
        var copy = new DefaultFullHttpResponse(
            nettyHttpResponse.protocolVersion(),
            nettyHttpResponse.status(),
            unpooledContent,
            nettyHttpResponse.headers(),
            DefaultLastHttpContent.EMPTY_LAST_CONTENT.trailingHeaders()
        );
        copy.setDecoderResult(nettyHttpResponse.decoderResult());
        return copy;
    }

    /**
     * @return This response with the headers its body is decoded with
     */
    private FullHttpResponse toDecodedResponse() {
        FullHttpResponse response = toFullHttpResponse();
        if (decodingHeaders == headers) {
            return response;
        }
        var changed = DefaultHttpHeadersFactory.headersFactory().withValidation(false).newHeaders();
        decodingHeaders.forEach((name, values) -> changed.add(name, values));
        var copy = new DefaultFullHttpResponse(response.protocolVersion(), response.status(), response.content(), changed, response.trailingHeaders());
        copy.setDecoderResult(response.decoderResult());
        return copy;
    }

    /**
     * {@inheritDoc}
     * <p>The original Netty response is released by the client once this object is built, so
     * this returns {@link #toFullHttpResponse()}, whose content is backed by the copied body.
     */
    @Override
    public io.netty.handler.codec.http.HttpResponse toHttpResponse() {
        return toFullHttpResponse();
    }

    /**
     * {@inheritDoc}
     * <p>The returned response keeps a copy of the received body bytes, so they can still be read
     * or converted (e.g. the body of an error response that was not converted to the expected
     * type), and are relayed unchanged if the response is returned by a server. The body is decoded
     * per the headers the returned response has when the body is read. Setting an object body
     * replaces the bytes.
     */
    @Override
    public MutableHttpResponse<?> toMutableResponse() {
        byte[] bytes = ByteBufUtil.getBytes(unpooledContent, unpooledContent.readerIndex(), unpooledContent.readableBytes(), true);
        return RedecodedResponse.mutable(this, bytes, newHeaders -> new FullNettyClientHttpResponse<>(this, newHeaders));
    }

    @Override
    public boolean isStream() {
        return false;
    }

    /**
     * Response whose content is an unreleasable heap copy made by {@link #detach}.
     */
    private static final class DetachedFullHttpResponse extends DefaultFullHttpResponse {
        DetachedFullHttpResponse(HttpVersion version, HttpResponseStatus status, ByteBuf content, io.netty.handler.codec.http.HttpHeaders headers, io.netty.handler.codec.http.HttpHeaders trailingHeaders) {
            super(version, status, content, headers, trailingHeaders);
        }
    }
}
