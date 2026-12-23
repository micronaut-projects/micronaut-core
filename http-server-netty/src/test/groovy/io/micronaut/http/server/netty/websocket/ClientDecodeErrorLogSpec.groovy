package io.micronaut.http.server.netty.websocket

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.client.netty.websocket.NettyWebSocketClientHandler
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.CloseReason
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnClose
import io.micronaut.websocket.annotation.OnError
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.OnOpen
import io.micronaut.websocket.annotation.ServerWebSocket
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Messages from the server that the client cannot decode go to the client's @OnError handler,
 * and are only logged at debug level.
 */
class ClientDecodeErrorLogSpec extends Specification {

    void "undecodable server messages reach @OnError without an error log per message"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ClientDecodeErrorLogSpec'])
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
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ClientDecodeErrorLogSpec'])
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

    @Requires(property = 'spec.name', value = 'ClientDecodeErrorLogSpec')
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

    @Requires(property = 'spec.name', value = 'ClientDecodeErrorLogSpec')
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

    @Requires(property = 'spec.name', value = 'ClientDecodeErrorLogSpec')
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
