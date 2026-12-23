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
package io.micronaut.http.netty.websocket

import io.micronaut.core.convert.ConversionService
import io.micronaut.core.io.Readable
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.bind.RequestBinderRegistry
import io.micronaut.http.body.MessageBodyHandlerRegistry
import io.micronaut.http.codec.MediaTypeCodecRegistry
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.MethodExecutionHandle
import io.micronaut.websocket.context.WebSocketBean
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import spock.lang.Specification

import java.nio.charset.StandardCharsets

/**
 * The handler that the client and the server share, without the converters of the server module.
 */
class ReadableWebSocketMessageSpec extends Specification {

    void "a Readable message is the content of the message"() {
        given:
        def channel = new EmbeddedChannel()
        def session = new NettyWebSocketSession('test', channel, HttpRequest.GET('/'), null, null, '13', false)
        MethodExecutionHandle message = Stub() {
            intValue(_, _) >> OptionalInt.empty()
            getExecutableMethod() >> Stub(ExecutableMethod) {
                getArguments() >> ([Argument.of(Readable)] as Argument[])
            }
        }
        WebSocketBean bean = Stub() {
            messageMethod() >> Optional.of(message)
            closeMethod() >> Optional.empty()
            openMethod() >> Optional.empty()
            errorMethod() >> Optional.empty()
        }
        def handler = new ReadableHandler(session, bean, Stub(RequestBinderRegistry), Stub(MediaTypeCodecRegistry), Stub(MessageBodyHandlerRegistry), ConversionService.SHARED)
        channel.pipeline().addLast(handler)
        def content = Unpooled.copiedBuffer("classpath:é", StandardCharsets.UTF_8)

        when:
        channel.writeInbound(new TextWebSocketFrame(content))
        channel.runPendingTasks()

        then:
        ((Readable) handler.received).asReader().text == "classpath:é"
        content.refCnt() == 0

        cleanup:
        channel.finishAndReleaseAll()
    }

    static class ReadableHandler extends WebSocketCloseOnceSpec.TestHandler {
        Object received

        ReadableHandler(NettyWebSocketSession session, WebSocketBean bean, RequestBinderRegistry binders,
                        MediaTypeCodecRegistry codecs, MessageBodyHandlerRegistry bodies, ConversionService conversion) {
            super(session, bean, null, binders, codecs, bodies, conversion)
        }

        @Override
        Argument<?> getBodyArgument() { Argument.of(Readable) }

        @Override
        protected void messageHandled(ChannelHandlerContext ctx, Object message) { received = message }
    }
}
