package io.micronaut.http.netty.websocket

import io.micronaut.http.MediaType
import io.netty.buffer.AbstractByteBufAllocator
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufAllocator
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.UnpooledByteBufAllocator
import java.nio.charset.StandardCharsets
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketFrame
import spock.lang.Issue
import spock.lang.Specification

class WebSocketMessageEncoderSpec extends Specification {

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/2842")
    void "test a gstring is encoded correctly"() {
        WebSocketMessageEncoder encoder = new WebSocketMessageEncoder(null)

        when:
        WebSocketFrame frame = encoder.encodeMessage("${1+1}", MediaType.TEXT_PLAIN_TYPE)

        then:
        frame instanceof TextWebSocketFrame
        new String(ByteBufUtil.getBytes(frame.content())) == "2"
    }

    void "text is written into a buffer of the given allocator"() {
        given:
        WebSocketMessageEncoder encoder = new WebSocketMessageEncoder(null)
        ByteBufAllocator allocator = new UnpooledByteBufAllocator(true)

        when:
        WebSocketFrame frame = encoder.encodeMessage(text, MediaType.TEXT_PLAIN_TYPE, allocator)

        then:
        frame instanceof TextWebSocketFrame
        frame.content().alloc().is(allocator)
        frame.content().readableBytes() == text.getBytes(StandardCharsets.UTF_8).length
        frame.content().toString(StandardCharsets.UTF_8) == text

        cleanup:
        frame?.release()

        where:
        text << ['hello', 'gr\u00fc\u00dfe \u20ac \ud83d\ude00', '']
    }

    void "the buffer is released when writing the text fails"() {
        given:
        WebSocketMessageEncoder encoder = new WebSocketMessageEncoder(null)
        List<ByteBuf> allocated = []
        ByteBufAllocator allocator = new AbstractByteBufAllocator(false) {
            @Override
            protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
                // cannot grow, so the write fails
                ByteBuf buf = UnpooledByteBufAllocator.DEFAULT.heapBuffer(1, 1)
                allocated << buf
                return buf
            }

            @Override
            protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
                return newHeapBuffer(initialCapacity, maxCapacity)
            }

            @Override
            boolean isDirectBufferPooled() {
                return false
            }
        }

        when:
        encoder.encodeMessage("hello", MediaType.TEXT_PLAIN_TYPE, allocator)

        then:
        thrown(IndexOutOfBoundsException)
        allocated.size() == 1
        allocated[0].refCnt() == 0
    }

    void "a byte array is a binary frame"() {
        WebSocketMessageEncoder encoder = new WebSocketMessageEncoder(null)

        when:
        WebSocketFrame frame = encoder.encodeMessage([1, 2] as byte[], MediaType.TEXT_PLAIN_TYPE)

        then:
        frame instanceof io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame
        ByteBufUtil.getBytes(frame.content()) == [1, 2] as byte[]
    }
}
