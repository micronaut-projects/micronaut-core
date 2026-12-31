package io.micronaut.json.body

import io.micronaut.buffer.netty.NettyByteBufferFactory
import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.http.body.ChunkedMessageBodyReader
import io.micronaut.http.codec.CodecException
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class JsonStreamMessageHandlerSpec extends Specification {
    def parse(Class<? extends ChunkedMessageBodyReader<?>> readerType, Argument<?> type, String input, Object expected) {
        given:
        def ctx = ApplicationContext.run()
        def reader = ctx.getBean(readerType)

        when:
        def buf = NettyByteBufferFactory.DEFAULT.wrap(input.getBytes(StandardCharsets.UTF_8))
        def actual = Flux.from(reader.readChunked(type, null, null, Flux.just(buf)))
                .collectList()
                .block()
        then:
        actual == expected

        cleanup:
        ctx.close()

        where:
        readerType             | type                    | input              | expected
        JsonMessageHandler       | Argument.STRING         | '["foo","bar"]'    | ["foo", "bar"]
        JsonMessageHandler       | Argument.listOf(String) | '["foo","bar"]'    | [["foo", "bar"]]
        JsonStreamMessageHandler | Argument.STRING         | '"foo"\n"bar"'     | ["foo", "bar"]
        JsonStreamMessageHandler | Argument.listOf(String) | '["foo"]\n["bar"]' | [["foo"], ["bar"]]
    }

    def "a JSON null in a JSON stream read as a list is not an element"() {
        given:
        def ctx = ApplicationContext.run()
        def reader = ctx.getBean(JsonStreamMessageHandler)
        // a failed read leaves the buffer to the caller
        def buf = NettyByteBufferFactory.DEFAULT.wrap('1 null 2'.getBytes(StandardCharsets.UTF_8))

        when:
        reader.read(Argument.listOf(Integer), null, null, buf)

        then:
        thrown(CodecException)

        cleanup:
        buf.release()
        ctx.close()
    }

    def "a JSON stream without a null is read as a list"() {
        given:
        def ctx = ApplicationContext.run()
        def reader = ctx.getBean(JsonStreamMessageHandler)

        when:
        def buf = NettyByteBufferFactory.DEFAULT.wrap('1 2 3'.getBytes(StandardCharsets.UTF_8))
        def list = reader.read(Argument.listOf(Integer), null, null, buf)

        then:
        list == [1, 2, 3]

        cleanup:
        ctx.close()
    }

    def "a JSON stream is refused the same way whether its values are read in one batch or one by one"() {
        given:
        def ctx = ApplicationContext.run()
        def reader = ctx.getBean(JsonStreamMessageHandler)
        // a failed read leaves the buffer to the caller
        def buf = NettyByteBufferFactory.DEFAULT.wrap(bytes as byte[])

        when:
        // Integer is read in one batch, Object one value at a time
        reader.read(Argument.listOf(type), null, null, buf)

        then:
        def e = thrown(CodecException)
        e.message.contains(message)

        cleanup:
        buf.release()
        ctx.close()

        where:
        type    | bytes                                                           | message
        Integer | [0xef, 0xbb, 0xbf] + ('1 2'.getBytes(StandardCharsets.UTF_8) as List) | 'UTF-8 BOM not allowed'
        Object  | [0xef, 0xbb, 0xbf] + ('1 2'.getBytes(StandardCharsets.UTF_8) as List) | 'UTF-8 BOM not allowed'
        Integer | '1 2'.getBytes(StandardCharsets.UTF_16BE) as List               | 'Input must be legal UTF-8 JSON'
        Object  | '1 2'.getBytes(StandardCharsets.UTF_16BE) as List               | 'Input must be legal UTF-8 JSON'
        Integer | '1 2'.getBytes(StandardCharsets.UTF_16LE) as List               | 'Input must be legal UTF-8 JSON'
        Object  | '1 2'.getBytes(StandardCharsets.UTF_16LE) as List               | 'Input must be legal UTF-8 JSON'
    }
}
