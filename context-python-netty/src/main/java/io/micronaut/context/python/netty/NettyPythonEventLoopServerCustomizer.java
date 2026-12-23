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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.python.PythonAsyncioConfiguration;
import io.micronaut.http.netty.channel.ChannelPipelineCustomizer;
import io.micronaut.http.server.netty.NettyServerCustomizer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.socket.DatagramChannel;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * Registers Netty event-loop binding for Micronaut server request processing.
 */
@Singleton
@Requires(classes = NettyServerCustomizer.class)
@Requires(property = PythonAsyncioConfiguration.ENABLED_PROPERTY, notEquals = "false")
final class NettyPythonEventLoopServerCustomizer implements BeanCreatedEventListener<NettyServerCustomizer.Registry> {
    static final String HANDLER_NAME = "python-asyncio-event-loop";
    static final String IDLE_HANDLER_NAME = HANDLER_NAME + "-idle";

    private final NettyPythonEventLoopProvider provider;

    /**
     * @param provider The provider whose channel tracking request handling binds to
     */
    NettyPythonEventLoopServerCustomizer(NettyPythonEventLoopProvider provider) {
        this.provider = provider;
    }

    @Override
    public NettyServerCustomizer.Registry onCreated(BeanCreatedEvent<NettyServerCustomizer.Registry> event) {
        NettyServerCustomizer.Registry registry = event.getBean();
        registry.register(binderCustomizer(provider));
        return registry;
    }

    static NettyServerCustomizer binderCustomizer(NettyPythonEventLoopProvider provider) {
        return new BinderCustomizer(new NettyPythonEventLoopBindingHandler(provider), new IdleEventBindingHandler(provider), null);
    }

    private record BinderCustomizer(NettyPythonEventLoopBindingHandler handler,
                                    IdleEventBindingHandler idleHandler,
                                    @Nullable Channel channel) implements NettyServerCustomizer {

        @Override
        public NettyServerCustomizer specializeForChannel(Channel channel, ChannelRole role) {
            return switch (role) {
                case CONNECTION -> {
                    if (!(channel instanceof DatagramChannel)) {
                        // TLS with ALPN builds the HTTP pipeline only once the handshake is done, from inside the
                        // read that completed it, and replays the application data of that read (often the first
                        // HTTP/2 request) before the next one: bound from the start, those requests are bound too
                        bindFirst(channel);
                    }
                    yield new BinderCustomizer(handler, idleHandler, channel);
                }
                case REQUEST_STREAM -> new BinderCustomizer(handler, idleHandler, channel);
                case LISTENER, PUSH_PROMISE_STREAM -> this;
            };
        }

        /**
         * The connection pipeline: HTTP/1, HTTP/2 over ALPN and h2c dispatch requests from handlers of
         * the connection itself (the HTTP/2 connection handler and the h2c upgrade or prior-knowledge
         * handlers have no stable name to insert before), so the loop is bound at the head of the
         * pipeline, around every inbound event of the connection. The idle state handler fires its
         * events from its own timer, past the head, so they are bound after it as well.
         */
        @Override
        public void onInitialPipelineBuilt() {
            if (channel != null && !(channel instanceof DatagramChannel)) {
                bindFirst(channel);
                if (channel.pipeline().get(ChannelPipelineCustomizer.HANDLER_IDLE_STATE) != null
                    && channel.pipeline().get(IDLE_HANDLER_NAME) == null) {
                    channel.pipeline().addAfter(ChannelPipelineCustomizer.HANDLER_IDLE_STATE, IDLE_HANDLER_NAME, idleHandler);
                }
            }
        }

        /**
         * An HTTP/3 request stream: its events come from the QUIC codec of the datagram listener,
         * which has no binding, so the stream is bound before the Micronaut inbound handler.
         */
        @Override
        public void onStreamPipelineBuilt() {
            if (channel == null || channel.pipeline().get(HANDLER_NAME) != null) {
                return;
            }
            if (channel.pipeline().get(ChannelPipelineCustomizer.HANDLER_MICRONAUT_INBOUND) == null) {
                return;
            }
            channel.pipeline().addBefore(
                ChannelPipelineCustomizer.HANDLER_MICRONAUT_INBOUND,
                HANDLER_NAME,
                handler
            );
        }

        private void bindFirst(Channel connection) {
            if (connection.pipeline().get(HANDLER_NAME) == null) {
                connection.pipeline().addFirst(HANDLER_NAME, handler);
            }
        }
    }

    /**
     * Binds the channel's event loop around every inbound event, not only reads: a request whose body
     * spans several reads is routed from {@code channelReadComplete}, and close, idle and error
     * handling (WebSocket {@code @OnClose}, {@code @OnError}) runs from {@code channelInactive},
     * {@code userEventTriggered} and {@code exceptionCaught}.
     */
    @ChannelHandler.Sharable
    private static final class NettyPythonEventLoopBindingHandler extends ChannelInboundHandlerAdapter {
        private final NettyPythonEventLoopProvider provider;

        private NettyPythonEventLoopBindingHandler(NettyPythonEventLoopProvider provider) {
            this.provider = provider;
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            provider.run(ctx.channel().eventLoop(), ctx::fireChannelActive);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            provider.run(ctx.channel().eventLoop(), () -> ctx.fireChannelRead(msg));
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {
            provider.run(ctx.channel().eventLoop(), ctx::fireChannelReadComplete);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            provider.run(ctx.channel().eventLoop(), ctx::fireChannelInactive);
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            provider.run(ctx.channel().eventLoop(), () -> ctx.fireUserEventTriggered(evt));
        }

        @Override
        public void channelWritabilityChanged(ChannelHandlerContext ctx) {
            provider.run(ctx.channel().eventLoop(), ctx::fireChannelWritabilityChanged);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            provider.run(ctx.channel().eventLoop(), () -> ctx.fireExceptionCaught(cause));
        }
    }

    /**
     * Binds the channel's event loop around the events the idle state handler fires when its timer
     * runs: they start at that handler, past the binding at the head of the pipeline, and reach the
     * idle handling of the connection (a WebSocket's close on idle). An event that came through the
     * head is bound already and passes on as it is.
     */
    @ChannelHandler.Sharable
    private static final class IdleEventBindingHandler extends ChannelInboundHandlerAdapter {
        private final NettyPythonEventLoopProvider provider;

        private IdleEventBindingHandler(NettyPythonEventLoopProvider provider) {
            this.provider = provider;
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
            if (provider.currentLoop() != null) {
                ctx.fireUserEventTriggered(evt);
            } else {
                provider.run(ctx.channel().eventLoop(), () -> ctx.fireUserEventTriggered(evt));
            }
        }
    }
}
