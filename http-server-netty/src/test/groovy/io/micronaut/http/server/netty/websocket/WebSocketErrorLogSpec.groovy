package io.micronaut.http.server.netty.websocket

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.http.client.netty.websocket.NettyWebSocketClientHandler
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketPongMessage
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnClose
import io.micronaut.websocket.annotation.OnError
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.OnOpen
import io.micronaut.websocket.annotation.ServerWebSocket
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Messages that cannot be decoded and pong handlers that fail go to the @OnError handler, and are
 * only logged at debug level.
 */
class WebSocketErrorLogSpec extends Specification {

    void "undecodable server messages reach @OnError without an error log per message"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'WebSocketErrorLogSpec'])
        WebSocketClient wsClient = server.applicationContext.createBean(WebSocketClient, server.URI)
        Logger logger = (Logger) LoggerFactory.getLogger(NettyWebSocketClientHandler)
        List<ILoggingEvent> events = new CopyOnWriteArrayList<>()
        AppenderBase<ILoggingEvent> appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent e) {
                events.add(e)
            }
        }
        appender.start()
        logger.addAppender(appender)
        Level previousLevel = logger.level
        logger.level = Level.DEBUG

        DecodeClient client = Flux.from(wsClient.connect(DecodeClient, '/ws/client-decode-error')).blockFirst()

        when: 'the server sends messages the client cannot decode, then a valid one'
        client.send('go')

        then: 'each failure reaches @OnError and the valid message is still delivered'
        new PollingConditions(timeout: 10).eventually {
            client.errors.size() == BadMessageServer.BAD_COUNT
            client.received == [[value: 'ok']]
        }

        and: 'each failure is logged at debug level only'
        events.findAll { it.level.isGreaterOrEqual(Level.ERROR) }.isEmpty()
        events.count { it.level == Level.DEBUG && it.formattedMessage.startsWith('Error Processing WebSocket Message') } == BadMessageServer.BAD_COUNT

        cleanup:
        logger.level = previousLevel
        logger.detachAppender(appender)
        client?.close()
        wsClient?.close()
        server?.close()
    }

    void "without @OnError, undecodable server messages are logged at error level once and close the session"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'WebSocketErrorLogSpec'])
        WebSocketClient wsClient = server.applicationContext.createBean(WebSocketClient, server.URI)
        Logger logger = (Logger) LoggerFactory.getLogger(NettyWebSocketClientHandler)
        List<ILoggingEvent> events = new CopyOnWriteArrayList<>()
        AppenderBase<ILoggingEvent> appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent e) {
                events.add(e)
            }
        }
        appender.start()
        logger.addAppender(appender)

        NoErrorHandlerClient client = Flux.from(wsClient.connect(NoErrorHandlerClient, '/ws/client-decode-error')).blockFirst()

        when: 'the server sends messages the client cannot decode'
        client.send('go')

        then: 'the session closes with an internal error'
        new PollingConditions(timeout: 10).eventually {
            client.closeReason != null
            client.closeReason.code == CloseReason.INTERNAL_ERROR.code
        }

        and: 'the failure is logged at error level exactly once'
        events.findAll { it.level.isGreaterOrEqual(Level.ERROR) }.size() == 1

        cleanup:
        logger.detachAppender(appender)
        wsClient?.close()
        server?.close()
    }

    void "a pong handler that #failure reaches @OnError and is only logged at debug level"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'WebSocketErrorLogSpec'])
        PongServer bean = server.applicationContext.getBean(type)
        Logger logger = (Logger) LoggerFactory.getLogger(NettyServerWebSocketHandler)
        List<ILoggingEvent> events = new CopyOnWriteArrayList<>()
        AppenderBase<ILoggingEvent> appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent e) {
                events.add(e)
            }
        }
        appender.start()
        logger.addAppender(appender)
        Level previousLevel = logger.level
        logger.level = Level.DEBUG
        HttpClient httpClient = HttpClient.newHttpClient()
        WebSocket ws = httpClient.newWebSocketBuilder()
            .buildAsync(URI.create("ws://localhost:${server.port}/ws/$path"), new WebSocket.Listener() {})
            .get(10, TimeUnit.SECONDS)

        when:
        ws.sendPong(ByteBuffer.allocate(0)).get(10, TimeUnit.SECONDS)

        then:
        new PollingConditions(timeout: 10).eventually {
            bean.errors*.class == [error]
        }

        and:
        events.findAll { it.level.isGreaterOrEqual(Level.ERROR) }.isEmpty()
        events.count { it.level == Level.DEBUG && it.formattedMessage.startsWith('Error Processing WebSocket') } == 1

        cleanup:
        logger.level = previousLevel
        logger.detachAppender(appender)
        ws?.abort()
        httpClient?.close()
        server?.close()

        where:
        failure                       | type               | path                  | error
        'returns a failed stage'      | FailingPongServer  | 'pong-error/failed'   | IllegalStateException
        'is rejected by its executor' | RejectedPongServer | 'pong-error/rejected' | RejectedExecutionException
    }

    static abstract class PongServer {
        final List<Throwable> errors = new CopyOnWriteArrayList<>()
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @ServerWebSocket('/ws/pong-error/failed')
    static class FailingPongServer extends PongServer {
        @OnMessage
        CompletableFuture<Void> onPong(WebSocketPongMessage message) {
            return CompletableFuture.failedFuture(new IllegalStateException('pong failed'))
        }

        @OnMessage
        void onMessage(String message) {
            // the test sends only pongs
        }

        @OnError
        void onError(Throwable error) {
            errors.add(error)
        }
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @ServerWebSocket('/ws/pong-error/rejected')
    static class RejectedPongServer extends PongServer {
        @OnMessage
        @ExecuteOn('rejecting')
        void onPong(WebSocketPongMessage message) {
            // never runs, the executor rejects it
        }

        @OnMessage
        void onMessage(String message) {
            // the test sends only pongs
        }

        @OnError
        void onError(Throwable error) {
            errors.add(error)
        }
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @Factory
    static class RejectingExecutorFactory {
        @Singleton
        @Named('rejecting')
        ExecutorService rejectingExecutor() {
            ExecutorService executor = Executors.newSingleThreadExecutor()
            executor.shutdown()
            return executor
        }
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @ServerWebSocket('/ws/client-decode-error')
    static class BadMessageServer {
        static final int BAD_COUNT = 5

        @OnMessage
        void onMessage(String message, WebSocketSession session) {
            for (int i = 0; i < BAD_COUNT; i++) {
                session.sendSync('{x')
            }
            session.sendSync('{"value":"ok"}')
        }
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @ClientWebSocket
    static abstract class DecodeClient implements AutoCloseable {
        final List<Map<String, String>> received = new CopyOnWriteArrayList<>()
        final List<Throwable> errors = new CopyOnWriteArrayList<>()

        @OnOpen
        void onOpen(WebSocketSession session) {
        }

        @OnMessage
        void onMessage(Map<String, String> message) {
            received.add(message)
        }

        @OnError
        void onError(Throwable error) {
            errors.add(error)
        }

        abstract void send(String message)
    }

    @Requires(property = 'spec.name', value = 'WebSocketErrorLogSpec')
    @ClientWebSocket
    static abstract class NoErrorHandlerClient {
        volatile CloseReason closeReason

        @OnMessage
        void onMessage(Map<String, String> message) {
        }

        @OnClose
        void onClose(CloseReason reason) {
            closeReason = reason
        }

        abstract void send(String message)
    }
}
