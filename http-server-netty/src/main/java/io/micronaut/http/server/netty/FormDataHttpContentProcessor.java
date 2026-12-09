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

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.MediaType;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration;
import io.netty.buffer.ByteBufHolder;
import io.netty.contrib.multipart.DecoderQuirk;
import io.netty.contrib.multipart.TooManyFormFieldsException;
import io.netty.contrib.multipart.UndecodedDataLimitExceededException;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;
import io.netty.handler.codec.http.multipart.HttpDataFactory;
import io.netty.handler.codec.http.multipart.HttpPostMultipartRequestDecoder;
import io.netty.handler.codec.http.multipart.HttpPostRequestDecoder;
import io.netty.handler.codec.http.multipart.HttpPostStandardRequestDecoder;
import io.netty.handler.codec.http.multipart.InterfaceHttpData;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;
import io.netty.util.ReferenceCountUtil;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * <p>Decodes {@link MediaType#MULTIPART_FORM_DATA} in a non-blocking manner.</p>
 *
 * <p>Designed to be used by a single thread</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public final class FormDataHttpContentProcessor {

    private static boolean contribCodecMissing;

    protected final NettyHttpRequest<?> nettyHttpRequest;
    protected final long advertisedLength;
    protected final long requestMaxSize;
    protected final AtomicLong receivedLength = new AtomicLong();
    protected final NettyHttpServerConfiguration configuration;
    private final InterfaceHttpPostRequestDecoder decoder;
    private final long partMaxSize;

    /**
     * Set to true to request a destroy by any thread.
     */
    private volatile boolean pleaseDestroy = false;
    /**
     * {@code true} during {@link #onData}, can't destroy while that's running.
     */
    private volatile boolean inFlight = false;
    /**
     * {@code true} if the decoder has been destroyed or will be destroyed in the near future.
     */
    private boolean destroyed = false;
    /**
     * Whether we received a LastHttpContent.
     */
    private boolean receivedLast = false;
    /**
     * The unfinished data that was last passed downstream, see {@link #forwardPartial}.
     */
    private InterfaceHttpData forwardedPartial;

    /**
     * @param nettyHttpRequest The {@link NettyHttpRequest}
     * @param configuration    The {@link NettyHttpServerConfiguration}
     */
    public FormDataHttpContentProcessor(NettyHttpRequest<?> nettyHttpRequest, NettyHttpServerConfiguration configuration) {
        this.nettyHttpRequest = nettyHttpRequest;
        this.advertisedLength = nettyHttpRequest.getContentLength();
        this.requestMaxSize = configuration.getMaxRequestSize();
        this.configuration = configuration;
        Charset characterEncoding = nettyHttpRequest.getCharacterEncoding();
        HttpServerConfiguration.MultipartConfiguration multipart = configuration.getMultipart();
        HttpDataFactory factory = new MicronautHttpData.Factory(multipart, characterEncoding);
        // prevent the decoders from immediately parsing the content
        HttpRequest nativeRequest = nettyHttpRequest.toHttpRequestWithoutBody();
        this.decoder = createDecoder(factory, nativeRequest, characterEncoding, configuration);
        this.partMaxSize = multipart.getMaxFileSize();
    }

    private static InterfaceHttpPostRequestDecoder createDecoder(HttpDataFactory factory, HttpRequest request, Charset charset, NettyHttpServerConfiguration configuration) {
        boolean isMultipart = HttpPostRequestDecoder.isMultipart(request);
        boolean hasQuirks = !configuration.getFormDecoderQuirks().isEmpty();
        // Use the contrib decoder for multipart (better chunk-boundary handling) or when quirks are configured.
        // For URL-encoded without quirks, the standard Netty decoder correctly enforces maxBufferedBytes via TooLongFormFieldException.
        if (!contribCodecMissing && (isMultipart || hasQuirks)) {
            try {
                var builder = io.netty.contrib.multipart.vintage.HttpPostRequestDecoder.builder()
                    .dataFactory(factory)
                    .charset(charset)
                    .maxFields(configuration.getFormMaxFields())
                    .undecodedLimit(configuration.getFormMaxBufferedBytes())
                    .enableQuirks(configuration.getFormDecoderQuirks().stream()
                        .map(name -> ConversionService.SHARED.convertRequired(name, DecoderQuirk.class))
                        .toArray(DecoderQuirk[]::new));
                if (isMultipart) {
                    return builder.buildMultipart(request);
                } else {
                    return builder.buildStandard(request);
                }
            } catch (LinkageError e) {
                if (hasQuirks) {
                    throw new ConfigurationException("Configuration contained form-decoder-quirks, but failed to load new decoder implementation", e);
                }
                contribCodecMissing = true;
            }
        }
        if (isMultipart) {
            return new HttpPostMultipartRequestDecoder(factory, request, charset, configuration.getFormMaxFields(), configuration.getFormMaxBufferedBytes());
        } else {
            return new HttpPostStandardRequestDecoder(factory, request, charset, configuration.getFormMaxFields(), configuration.getFormMaxBufferedBytes());
        }
    }

    protected void onData(ByteBufHolder message, Collection<? super InterfaceHttpData> out) {
        boolean skip;
        synchronized (this) {
            if (destroyed) {
                skip = true;
            } else {
                skip = false;
                inFlight = true;
            }
        }
        if (skip) {
            message.release();
            return;
        }
        try {
            if (message instanceof HttpContent httpContent) {
                try {
                    InterfaceHttpPostRequestDecoder postRequestDecoder = this.decoder;
                    postRequestDecoder.offer(httpContent);

                    while (postRequestDecoder.hasNext()) {
                        InterfaceHttpData data = postRequestDecoder.next();
                        data.touch();
                        switch (data.getHttpDataType()) {
                            case Attribute -> {
                                Attribute attribute = (Attribute) data;
                                forwardCompleted(attribute, out);
                                postRequestDecoder.removeHttpDataFromClean(attribute);
                            }
                            case FileUpload -> {
                                FileUpload fileUpload = (FileUpload) data;
                                if (fileUpload.isCompleted()) {
                                    forwardCompleted(fileUpload, out);
                                    postRequestDecoder.removeHttpDataFromClean(fileUpload);
                                }
                            }
                            default -> {
                                // ignore
                            }
                        }
                    }

                    InterfaceHttpData currentPartialHttpData = postRequestDecoder.currentPartialHttpData();
                    if (currentPartialHttpData != null) {
                        forwardPartial(currentPartialHttpData, out);
                    }

                } catch (RuntimeException e) {
                    RuntimeException mapped = mapFormException(e);
                    if (mapped != null) {
                        throw mapped;
                    }
                } finally {
                    httpContent.release();
                }
            } else {
                message.release();
            }
        } finally {
            inFlight = false;
            destroyIfRequested();
        }
    }

    /**
     * Pass completed data downstream. The decoder keeps the data in its body list and releases it
     * on destroy, so downstream gets a reference of its own.
     */
    private void forwardCompleted(InterfaceHttpData data, Collection<? super InterfaceHttpData> out) {
        if (data == forwardedPartial) {
            // downstream already holds its reference, from forwardPartial
            forwardedPartial = null;
        } else {
            data.retain();
        }
        out.add(data);
    }

    /**
     * Pass unfinished data downstream. The same data is passed again with each piece of input,
     * and once more when it completes, but downstream gets only one reference to it.<br>
     * The other reference stays on the decoder side, and the data stays registered with the
     * factory. If the decoder is destroyed before the data completes, that reference is released
     * either by the decoder itself (the netty 4.2.22 url-encoded decoder and the
     * netty-codec-multipart 1.0.1 decoders release the data they are still working on, after
     * taking it away from the factory) or by the factory, which the other decoders clean.
     */
    private void forwardPartial(InterfaceHttpData data, Collection<? super InterfaceHttpData> out) {
        if (data != forwardedPartial) {
            data.retain();
            forwardedPartial = data;
        }
        out.add(data);
    }

    private RuntimeException mapFormException(RuntimeException original) {
        if (original instanceof HttpPostRequestDecoder.EndOfDataDecoderException ||
            instanceOfSafe(original, () -> io.netty.contrib.multipart.vintage.HttpPostRequestDecoder.EndOfDataDecoderException.class)) {
            // ok, ignore
            return null;
        } else if (original instanceof HttpPostRequestDecoder.ErrorDataDecoderException ||
            instanceOfSafe(original, () -> io.netty.contrib.multipart.vintage.HttpPostRequestDecoder.ErrorDataDecoderException.class)) {
            Throwable cause = original.getCause();
            if (cause instanceof IOException && cause.getMessage().equals("Size exceed allowed maximum capacity")) {
                String partName = decoder.currentPartialHttpData().getName();
                return new ContentLengthExceededException("The part named [" + partName + "] exceeds the maximum allowed content length [" + partMaxSize + "]");
            } else {
                return original;
            }
        } else if (original instanceof HttpPostRequestDecoder.TooManyFormFieldsException ||
            instanceOfSafe(original, () -> TooManyFormFieldsException.class)) {
            return new ContentLengthExceededException("Number of form fields exceeds configured limit of [" + configuration.getFormMaxFields() + "]");
        } else if (original instanceof HttpPostRequestDecoder.TooLongFormFieldException ||
            instanceOfSafe(original, () -> UndecodedDataLimitExceededException.class)) {
            return new ContentLengthExceededException("Length of buffered form field exceeds configured limit of [" + configuration.getFormMaxBufferedBytes() + "]");
        } else {
            return original;
        }
    }

    private static <B> boolean instanceOfSafe(B object, Supplier<Class<? extends B>> type) {
        Class<? extends B> cl;
        try {
            cl = type.get();
        } catch (LinkageError e) {
            return false;
        }
        return cl.isInstance(object);
    }

    public void add(ByteBufHolder message, Collection<? super InterfaceHttpData> out) throws Throwable {
        try {
            receivedLast |= message instanceof LastHttpContent;
            long receivedLength1 = this.receivedLength.addAndGet(message.content().readableBytes());

            ReferenceCountUtil.touch(message);
            if (advertisedLength > requestMaxSize) {
                fireExceedsLength(advertisedLength, requestMaxSize, message);
            } else if (receivedLength1 > requestMaxSize) {
                fireExceedsLength(receivedLength1, requestMaxSize, message);
            } else {
                onData(message, out);
            }
        } catch (Throwable e) {
            cancel();
            throw e;
        }
    }

    public void complete(Collection<? super InterfaceHttpData> out) throws Throwable {
        if (!receivedLast) {
            add(LastHttpContent.EMPTY_LAST_CONTENT, out);
        }
        cancel();
    }

    public void cancel() {
        pleaseDestroy = true;
        destroyIfRequested();
    }

    private void destroyIfRequested() {
        boolean destroy;
        synchronized (this) {
            if (pleaseDestroy && !destroyed && !inFlight) {
                destroy = true;
                destroyed = true;
            } else {
                destroy = false;
            }
        }
        if (destroy) {
            InterfaceHttpData partial = forwardedPartial;
            if (partial != null && decoder.currentPartialHttpData() != partial) {
                // the data completed but was never taken from the decoder, e.g. because a later
                // field failed. It is in the body list now, which the decoder releases. Don't let
                // the factory release it as well, that would take the reference downstream holds.
                decoder.removeHttpDataFromClean(partial);
            }
            forwardedPartial = null;
            decoder.destroy();
        }
    }

    /**
     * @param receivedLength The length of the content received
     * @param expected The expected length of the content
     * @param message The message to release
     */
    protected void fireExceedsLength(long receivedLength, long expected, ByteBufHolder message) {
        message.release();
        throw new ContentLengthExceededException(expected, receivedLength);
    }
}
