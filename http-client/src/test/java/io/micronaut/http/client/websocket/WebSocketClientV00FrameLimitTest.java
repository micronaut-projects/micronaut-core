/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.http.client.websocket;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.client.netty.websocket.NettyWebSocketClientHandler;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.annotation.ClientWebSocket;
import io.micronaut.websocket.annotation.OnClose;
import io.micronaut.websocket.annotation.OnError;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.context.WebSocketBeanRegistry;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.EmptyHttpHeaders;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketClientHandshakerFactory;
import io.netty.handler.codec.http.websocketx.WebSocketVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A frame past the maxPayloadLength of a V00 client endpoint closes the connection, also if the
 * {@link OnError} handler returns normally: the decoder of that version does not close it.
 */
class WebSocketClientV00FrameLimitTest {
    private static final String SPEC_NAME = "WebSocketClientV00FrameLimitTest";
    private static final int MAX_PAYLOAD_LENGTH = 65536;

    private ApplicationContext ctx;
    private EmbeddedChannel channel;
    private NettyWebSocketClientHandler<Endpoint> handler;
    private Endpoint endpoint;

    @BeforeEach
    void setUp() {
        ctx = ApplicationContext.run(Map.of("spec.name", SPEC_NAME));
    }

    @AfterEach
    void tearDown() {
        if (channel != null) {
            channel.finishAndReleaseAll();
        }
        ctx.close();
    }

    @Test
    void frameAtTheLimitIsAccepted() throws Exception {
        connect(WebSocketVersion.V00, false);

        channel.writeInbound(frameHeader(MAX_PAYLOAD_LENGTH), Unpooled.wrappedBuffer(new byte[MAX_PAYLOAD_LENGTH]));

        assertEquals(List.of(MAX_PAYLOAD_LENGTH), endpoint.messages);
        assertTrue(endpoint.errors.isEmpty());
        assertTrue(channel.isOpen());
    }

    @Test
    void framesAboveTheLimitCloseTheConnectionOnce() throws Exception {
        connect(WebSocketVersion.V00, false);

        // the decoder reads the second frame when the channel closes
        channel.writeInbound(Unpooled.wrappedBuffer(frameHeader(MAX_PAYLOAD_LENGTH + 1), frameHeader(MAX_PAYLOAD_LENGTH + 1)));
        channel.runPendingTasks();

        assertFalse(channel.isOpen());
        assertEquals(1, endpoint.errors.size());
        assertInstanceOf(TooLongFrameException.class, endpoint.errors.get(0));
        assertEquals(List.of(CloseReason.MESSAGE_TO_BIG.getCode()), endpoint.closeCodes);
    }

    @Test
    void frameAboveTheLimitWhileOpeningClosesTheConnection() throws Exception {
        connect(WebSocketVersion.V00, true);
        CompletableFuture<Endpoint> connect = new CompletableFuture<>();
        handler.getHandshakeCompletedFlow().onComplete((e, t) -> {
            // the caller gives up on the open method once the connect has failed
            endpoint.opened.completeExceptionally(t);
            connect.completeExceptionally(t);
        });

        channel.writeInbound(frameHeader(MAX_PAYLOAD_LENGTH + 1));
        channel.runPendingTasks();

        assertTrue(connect.isDone());
        ExecutionException failure = assertThrows(ExecutionException.class, connect::get);
        assertInstanceOf(TooLongFrameException.class, failure.getCause());
        assertFalse(channel.isOpen());
        assertEquals(List.of(CloseReason.MESSAGE_TO_BIG.getCode()), endpoint.closeCodes);
    }

    @Test
    void laterVersionsLeaveTheExceptionToTheErrorHandler() throws Exception {
        connect(WebSocketVersion.V13, false);

        // e.g. of a frame aggregator that a customizer added
        TooLongFrameException exception = new TooLongFrameException("test");
        channel.pipeline().fireExceptionCaught(exception);
        channel.runPendingTasks();

        assertTrue(channel.isOpen());
        assertEquals(List.of(exception), endpoint.errors);
    }

    private void connect(WebSocketVersion version, boolean pendingOpen) throws Exception {
        handler = new NettyWebSocketClientHandler<>(
            HttpRequest.GET("/ws"),
            WebSocketBeanRegistry.forClient(ctx).getWebSocket(Endpoint.class),
            WebSocketClientHandshakerFactory.newHandshaker(URI.create("ws://localhost/ws"), version, null, true, EmptyHttpHeaders.INSTANCE, MAX_PAYLOAD_LENGTH),
            ctx.getBean(RequestBinderRegistry.class),
            ctx.getBean(MediaTypeCodecRegistry.class),
            ctx.getBean(MessageBodyHandlerRegistry.class),
            ctx.getBean(ConversionService.class));
        handler.awaitCompletionStages();
        endpoint = handler.getClientEndpoint();
        if (!pendingOpen) {
            endpoint.opened.complete(null);
        }
        channel = new EmbeddedChannel(new HttpClientCodec(), new HttpObjectAggregator(65536));
        channel.pipeline().addLast(handler);
        channel.writeInbound(version == WebSocketVersion.V00 ? v00Response(readOutbound()) : v13Response(readOutbound()));
        assertTrue(channel.isOpen());
    }

    private byte[] readOutbound() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (ByteBuf buf = channel.readOutbound(); buf != null; buf = channel.readOutbound()) {
            bytes.writeBytes(ByteBufUtil.getBytes(buf));
            buf.release();
        }
        return bytes.toByteArray();
    }

    private static ByteBuf v00Response(byte[] request) throws Exception {
        ByteBuffer challenge = ByteBuffer.allocate(16);
        challenge.putInt(keyNumber(header(request, "sec-websocket-key1")));
        challenge.putInt(keyNumber(header(request, "sec-websocket-key2")));
        // the third key is the body
        challenge.put(request, request.length - 8, 8);
        return Unpooled.wrappedBuffer(
            ("HTTP/1.1 101 WebSocket Protocol Handshake\r\nUpgrade: WebSocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Origin: http://localhost\r\nSec-WebSocket-Location: ws://localhost/ws\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII),
            MessageDigest.getInstance("MD5").digest(challenge.array()));
    }

    private static ByteBuf v13Response(byte[] request) throws Exception {
        String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(
            (header(request, "sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        return Unpooled.copiedBuffer("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n", StandardCharsets.US_ASCII);
    }

    private static String header(byte[] request, String name) {
        return new String(request, StandardCharsets.ISO_8859_1).lines()
            .filter(line -> line.regionMatches(true, 0, name + ":", 0, name.length() + 1))
            .findFirst().orElseThrow()
            .substring(name.length() + 1).trim();
    }

    /**
     * The number in a key of the V00 handshake: its digits, divided by the number of its spaces.
     */
    private static int keyNumber(String key) {
        long spaces = key.chars().filter(c -> c == ' ').count();
        return (int) (Long.parseLong(key.replaceAll("[^0-9]", "")) / spaces);
    }

    /**
     * The start of a V00 binary frame: the type, and the length with 7 bits per byte.
     */
    private static ByteBuf frameHeader(int length) {
        return Unpooled.wrappedBuffer(new byte[] {
            (byte) 0x80,
            (byte) (0x80 | (length >> 14)),
            (byte) (0x80 | ((length >> 7) & 0x7F)),
            (byte) (length & 0x7F)
        });
    }

    @ClientWebSocket("/ws")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Endpoint implements AutoCloseable {
        final CompletableFuture<Void> opened = new CompletableFuture<>();
        final List<Integer> messages = new ArrayList<>();
        final List<Throwable> errors = new ArrayList<>();
        final List<Integer> closeCodes = new ArrayList<>();

        @OnOpen
        CompletableFuture<Void> onOpen() {
            return opened;
        }

        @OnMessage(maxPayloadLength = MAX_PAYLOAD_LENGTH)
        void onMessage(byte[] message) {
            messages.add(message.length);
        }

        @OnError
        void onError(Throwable t) {
            errors.add(t);
        }

        @OnClose
        void onClose(CloseReason reason) {
            closeCodes.add(reason.getCode());
        }

        @Override
        public void close() {
            // the channel is closed by the test
        }
    }
}
