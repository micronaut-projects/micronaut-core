package io.micronaut.http.server.netty.websocket

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.TypeConverter
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.ServerWebSocket
import io.netty.buffer.ByteBuf
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import spock.lang.Specification

import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

class WebSocketManyFragmentsSpec extends Specification {

    void "the fragments of a message are collected in a single buffer"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ['spec.name': 'WebSocketManyFragmentsSpec'])
        HttpClient httpClient = HttpClient.newHttpClient()
        def answer = new CompletableFuture<String>()
        WebSocket ws = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:${embeddedServer.port}/many-fragments"), new WebSocket.Listener() {
                    private final StringBuilder text = new StringBuilder()

                    @Override
                    CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        text.append(data)
                        if (last) {
                            answer.complete(text.toString())
                        }
                        webSocket.request(1)
                        return null
                    }
                })
                .get(10, TimeUnit.SECONDS)

        when:
        for (String fragment : fragments) {
            ws.sendText(fragment, false).get(10, TimeUnit.SECONDS)
        }
        ws.sendText('z', true).get(10, TimeUnit.SECONDS)

        then: 'the payload is one piece, however many fragments it had'
        answer.get(10, TimeUnit.SECONDS) == expected

        cleanup:
        ws?.abort()
        httpClient?.close()
        embeddedServer?.close()

        where:
        fragments                       | expected
        ['a'] + [''] * 100              | '1 az'
        [''] * 100                      | '1 z'
        ['a'] * 100                     | '1 ' + 'a' * 100 + 'z'
        ['', 'a', '', 'b', '']          | '1 abz'
    }

    @Requires(property = 'spec.name', value = 'WebSocketManyFragmentsSpec')
    @ServerWebSocket("/many-fragments")
    static class ManyFragmentsServer {
        @OnMessage
        Publisher<String> onMessage(Payload message, WebSocketSession session) {
            return session.send(message.description)
        }
    }

    static class Payload {
        String description
    }

    /**
     * Looks at the payload before it is copied for the handler.
     */
    @Requires(property = 'spec.name', value = 'WebSocketManyFragmentsSpec')
    @Singleton
    static class PayloadConverter implements TypeConverter<ByteBuf, Payload> {
        @Override
        Optional<Payload> convert(ByteBuf content, Class<Payload> targetType, ConversionContext context) {
            return Optional.of(new Payload(description: content.nioBufferCount() + ' ' + content.toString(StandardCharsets.UTF_8)))
        }
    }
}
