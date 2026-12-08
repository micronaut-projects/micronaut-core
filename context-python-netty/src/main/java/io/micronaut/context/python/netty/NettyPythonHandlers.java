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
package io.micronaut.context.python.netty;

import io.micronaut.context.python.netty.NettyPythonEventLoop.NettySocketTransport;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import io.netty.handler.ssl.SslHandshakeCompletionEvent;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Channel inbound handlers and client-tracking collaborators used by {@link NettyPythonEventLoop}.
 */
final class NettyPythonHandlers {
    private static final String ERROR_RECEIVED = "error_received";

    private NettyPythonHandlers() {
    }

    static Value toPythonBytes(Value bytesFactory, ByteBuf content) {
        if (content.nioBufferCount() == 1) {
            // bytes(ByteBuffer) performs one bulk copy straight from content during synchronous channelRead0
            return bytesFactory.execute(content.nioBuffer());
        }
        byte[] bytes = new byte[content.readableBytes()];
        content.getBytes(content.readerIndex(), bytes);
        return bytesFactory.execute(ByteBuffer.wrap(bytes));
    }

    static final class NettySocketHandler extends SimpleChannelInboundHandler<ByteBuf> {
        private final NettyPythonEventLoop loop;
        private final Value protocolFactory;
        private final @Nullable CompletableFuture<Object[]> connectedFuture;
        private final boolean tls;
        /** Created when the connection is established, as asyncio does; null until then. */
        private @Nullable Value protocol;
        private @Nullable NettySocketTransport transport;
        private boolean connectionLost;
        private boolean writingPaused;

        /** The Python bytes type, resolved inside the activation frame. */
        private @Nullable Value bytesType;

        NettySocketHandler(NettyPythonEventLoop loop,
                           Value protocolFactory,
                           @Nullable CompletableFuture<Object[]> connectedFuture,
                           boolean tls) {
            this.loop = loop;
            this.protocolFactory = protocolFactory;
            this.connectedFuture = connectedFuture;
            this.tls = tls;
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            if (!tls) {
                activate(ctx.channel());
            }
        }

        /*
         * For plain TCP, channelActive means asyncio can receive connection_made.
         * For TLS, activation is delayed until SslHandshakeCompletionEvent succeeds
         * so Python never sees an active transport before the secure session exists.
         *
         * Any failure, an Error included, closes the channel and fails the connection: asyncio would
         * otherwise wait for a connection that never completes.
         */
        @SuppressWarnings("java:S1181")
        void activate(Channel channel) {
            if (transport != null) {
                return;
            }
            try {
                // the connection exists: only now does asyncio call the protocol factory; one frame
                // covers the factory, the helpers and connection_made
                Object[] result = NettyPythonEventLoop.guest(loop, protocolFactory, () -> {
                    Value newProtocol = protocolFactory.execute();
                    protocol = newProtocol;
                    bytesType = NettyPythonEventLoop.pythonBytesType(newProtocol.getContext());
                    NettySocketTransport newTransport = loop.newSocketTransport(channel, newProtocol);
                    transport = newTransport;
                    // the protocol sees an asyncio.Transport: keyword arguments and isinstance checks work on it
                    Value pythonTransport = NettyPythonEventLoop.pythonTransport(newProtocol, NettyPythonEventLoop.TRANSPORT_WRAPPER).execute(newTransport);
                    newProtocol.invokeMember("connection_made", pythonTransport);
                    return new Object[] {pythonTransport, newProtocol};
                });
                if (connectedFuture != null) {
                    connectedFuture.complete(result);
                }
            } catch (Throwable e) {
                channel.close().addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
                if (connectedFuture != null) {
                    connectedFuture.completeExceptionally(e);
                }
            }
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, ByteBuf content) {
            Value current = protocol;
            Value bytesFactory = bytesType;
            NettySocketTransport currentTransport = transport;
            if (current == null || bytesFactory == null || (currentTransport != null && currentTransport.isClosing())) {
                // asyncio stops reading when close() is called: data that arrives while the buffered
                // data drains, or that was already read, is dropped
                return;
            }
            NettyPythonEventLoop.guestRun(loop, current, () -> current.invokeMember("data_received", toPythonBytes(bytesFactory, content)));
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
            if (evt instanceof SslHandshakeCompletionEvent handshake) {
                if (handshake.isSuccess()) {
                    activate(ctx.channel());
                } else {
                    if (connectedFuture != null) {
                        connectedFuture.completeExceptionally(handshake.cause());
                    }
                    ctx.close().addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
                }
                return;
            }
            super.userEventTriggered(ctx, evt);
        }

        /*
         * asyncio flow control: the protocol is told to pause writing when the queued bytes cross the
         * high-water mark and to resume once they drop below the low-water mark, once per transition.
         */
        @Override
        public void channelWritabilityChanged(ChannelHandlerContext ctx) {
            Value current = protocol;
            if (current != null && transport != null && !connectionLost) {
                boolean writable = ctx.channel().isWritable();
                if (!writable && !writingPaused) {
                    writingPaused = true;
                    NettyPythonEventLoop.guestRun(loop, current, () -> current.invokeMember("pause_writing"));
                } else if (writable && writingPaused) {
                    writingPaused = false;
                    NettyPythonEventLoop.guestRun(loop, current, () -> current.invokeMember("resume_writing"));
                }
            }
            ctx.fireChannelWritabilityChanged();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            fireConnectionLost(null);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            try {
                fireConnectionLost(cause);
            } finally {
                // a connection_lost that throws must not keep the channel open
                ctx.close().addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
            }
        }

        private void fireConnectionLost(@Nullable Throwable cause) {
            Value current = protocol;
            if (connectionLost || current == null) {
                // a connection that never activated made no protocol, so there is nothing to tell
                return;
            }
            connectionLost = true;
            NettyPythonEventLoop.guestRun(loop, current, () -> current.invokeMember("connection_lost", cause));
        }
    }

    static final class NettyDatagramHandler extends SimpleChannelInboundHandler<DatagramPacket> {
        private final NettyPythonEventLoop loop;
        /** Created once the endpoint is bound and connected, as asyncio does; reads start then. */
        private final AtomicReference<@Nullable BoundProtocol> bound = new AtomicReference<>();
        private boolean connectionLost;

        NettyDatagramHandler(NettyPythonEventLoop loop) {
            this.loop = loop;
        }

        void protocol(Value protocol, Value bytesType) {
            bound.set(new BoundProtocol(protocol, bytesType));
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) {
            BoundProtocol current = bound.get();
            if (current == null) {
                return;
            }
            NettyPythonEventLoop.guestRun(loop, current.protocol(), () -> current.protocol().invokeMember(
                "datagram_received",
                toPythonBytes(current.bytesType(), packet.content()),
                NettyPythonAddresses.toPythonAddress(packet.sender())
            ));
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            BoundProtocol current = bound.get();
            if (current != null) {
                NettyPythonEventLoop.guestRun(loop, current.protocol(), () -> current.protocol().invokeMember(ERROR_RECEIVED, cause));
            }
        }

        /** connection_lost once, whether the transport closed the channel or the provider did at shutdown. */
        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            BoundProtocol current = bound.get();
            if (connectionLost || current == null) {
                return;
            }
            connectionLost = true;
            NettyPythonEventLoop.guestRun(loop, current.protocol(), () -> current.protocol().invokeMember("connection_lost", (Object) null));
        }

        /**
         * The protocol of a bound endpoint and the {@code bytes} type of its context.
         *
         * @param protocol The protocol
         * @param bytesType The {@code bytes} type
         */
        private record BoundProtocol(Value protocol, Value bytesType) {
        }
    }

    /** The connections a server accepted, so {@code wait_closed()} can wait for them. */
    static final class AcceptedClients {
        final Set<Channel> channels = ConcurrentHashMap.newKeySet();
        final AtomicReference<@Nullable Runnable> onChange = new AtomicReference<>();

        void add(Channel channel) {
            channels.add(channel);
            channel.closeFuture().addListener(ignored -> {
                channels.remove(channel);
                Runnable listener = onChange.get();
                if (listener != null) {
                    listener.run();
                }
            });
        }
    }
}
