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
package io.micronaut.jackson.core.parser;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.type.Argument;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;
import tools.jackson.core.JsonParser;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.function.Function;

/**
 * Helper class for implementing
 * {@link io.micronaut.json.JsonMapper#readValue(ByteBuffer, Argument)} with optimizations for
 * netty ByteBufs.
 *
 * @author Jonas Konrad
 * @since 4.0.0
 * @deprecated Implement {@link io.micronaut.json.JsonMapper#readValue(ReadBuffer, Argument)} instead. The implementation can use {@link ReadBuffer#useFastHeapBuffer(Function)}.
 */
@Internal
@Deprecated(since = "5.0.0")
public final class JacksonCoreParserFactory {
    /**
     * Buffers without a backing array (direct or composite) of up to this size are copied to the
     * heap: the copy is cheaper than parsing through an {@link InputStream}, which is Jackson's
     * slowest input. Larger inputs are streamed, so that they are not held twice.
     */
    private static final int COPY_LIMIT = 16 * 1024;

    private static final boolean HAS_NETTY_BUFFER;

    private JacksonCoreParserFactory() {
    }

    static {
        boolean hasNettyBuffer;
        try {
            Class.forName("io.netty.buffer.ByteBuf", false, JacksonCoreParserFactory.class.getClassLoader());
            hasNettyBuffer = true;
        } catch (ClassNotFoundException e) {
            hasNettyBuffer = false;
        }
        HAS_NETTY_BUFFER = hasNettyBuffer;
    }

    /**
     * Create a jackson {@link JsonParser} for the given input bytes.
     *
     * @param factory The jackson {@link JsonFactory} for parse features
     * @param buffer The input data
     * @return The created parser
     * @throws IOException On failure of jackson createParser methods
     * @deprecated Use method with {@link ObjectReadContext} instead
     */
    @Deprecated(since = "5.0.0")
    public static JsonParser createJsonParser(JsonFactory factory, ByteBuffer<?> buffer) throws IOException {
        if (!HAS_NETTY_BUFFER || !(buffer.asNativeBuffer() instanceof ByteBuf byteBuf)) {
            return factory.createParser(buffer.toByteArray());
        }

        if (byteBuf.hasArray()) {
            return factory.createParser(byteBuf.array(), byteBuf.readerIndex() + byteBuf.arrayOffset(), byteBuf.readableBytes());
        } else if (byteBuf.readableBytes() <= COPY_LIMIT) {
            return factory.createParser(copy(byteBuf));
        } else {
            return factory.createParser(NettyStreams.open(byteBuf));
        }
    }

    /**
     * Create a jackson {@link JsonParser} for the given input bytes.
     *
     * @param factory     The jackson {@link JsonFactory} for parse features
     * @param readContext The jackson read context
     * @param buffer      The input data
     * @return The created parser
     * @throws IOException On failure of jackson createParser methods
     */
    public static JsonParser createJsonParser(JsonFactory factory, ObjectReadContext readContext, ByteBuffer<?> buffer) throws IOException {
        if (!HAS_NETTY_BUFFER || !(buffer.asNativeBuffer() instanceof ByteBuf byteBuf)) {
            return factory.createParser(readContext, buffer.toByteArray());
        }

        if (byteBuf.hasArray()) {
            return factory.createParser(readContext, byteBuf.array(), byteBuf.readerIndex() + byteBuf.arrayOffset(), byteBuf.readableBytes());
        } else if (byteBuf.readableBytes() <= COPY_LIMIT) {
            return factory.createParser(readContext, copy(byteBuf));
        } else {
            return factory.createParser(readContext, NettyStreams.open(byteBuf));
        }
    }

    private static byte[] copy(ByteBuf byteBuf) {
        byte[] bytes = new byte[byteBuf.readableBytes()];
        byteBuf.getBytes(byteBuf.readerIndex(), bytes);
        return bytes;
    }

    /**
     * Kept apart, so that verifying this class does not load {@link ByteBufInputStream}, which
     * fails without Netty on the class path.
     */
    private static final class NettyStreams {
        static InputStream open(ByteBuf byteBuf) {
            return new ByteBufInputStream(byteBuf);
        }
    }
}
