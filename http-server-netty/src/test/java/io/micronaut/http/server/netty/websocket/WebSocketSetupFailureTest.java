package io.micronaut.http.server.netty.websocket;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.server.netty.NettyServerCustomizer;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.ServerWebSocket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerAdapter;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A WebSocket whose session cannot be set up after the handshake reports the failure to the
 * callbacks of the upgrade request.
 */
class WebSocketSetupFailureTest {
    private static final String SPEC_NAME = "WebSocketSetupFailureTest";

    @Test
    void failureToInstallTheSessionIsReported() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.getOutputStream().write(("GET /setup-failure-ws HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            Optional<Throwable> failure = server.getApplicationContext().getBean(CompletionFilter.class).completed.get(10, TimeUnit.SECONDS);
            assertTrue(failure.isPresent(), "the request was reported as successful");
            // the duplicate handler name
            assertInstanceOf(IllegalArgumentException.class, failure.get());
        }
    }

    /**
     * Takes the name of the WebSocket handler, so that it cannot be added.
     */
    @Singleton
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class OccupyHandlerName implements BeanCreatedEventListener<NettyServerCustomizer.Registry> {
        @Override
        public NettyServerCustomizer.Registry onCreated(BeanCreatedEvent<NettyServerCustomizer.Registry> event) {
            event.getBean().register(new NettyServerCustomizer() {
                @Override
                public NettyServerCustomizer specializeForChannel(Channel channel, ChannelRole role) {
                    if (role != ChannelRole.CONNECTION) {
                        return this;
                    }
                    return new NettyServerCustomizer() {
                        @Override
                        public NettyServerCustomizer specializeForChannel(Channel c, ChannelRole r) {
                            return this;
                        }

                        @Override
                        public void onStreamPipelineBuilt() {
                            channel.pipeline().addLast(NettyServerWebSocketHandler.ID, new ChannelHandlerAdapter() {
                            });
                        }
                    };
                }
            });
            return event.getBean();
        }
    }

    @ServerFilter("/setup-failure-ws")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class CompletionFilter {
        final CompletableFuture<Optional<Throwable>> completed = new CompletableFuture<>();

        @RequestFilter
        void filter(ServerHttpRequest<?> request) {
            request.whenResponseCompleted(failure -> completed.complete(Optional.ofNullable(failure)));
        }
    }

    @ServerWebSocket("/setup-failure-ws")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class EchoSocket {
        @OnMessage
        String onMessage(String message) {
            return message;
        }
    }
}
