package io.micronaut.http.netty.stream

import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import spock.lang.Specification

import java.nio.charset.StandardCharsets

/**
 * Content the handler discards must only lose the handler's own reference. An upstream decoder
 * may hold another one.
 */
class HttpStreamsHandlerDiscardSpec extends Specification {

    def 'content without a body subscriber releases one reference'() {
        given:
        def ch = new EmbeddedChannel(new HttpStreamsServerHandler())
        def content = retainedContent(new DefaultHttpContent(Unpooled.copiedBuffer("stray", StandardCharsets.UTF_8)))

        when:
        ch.writeInbound(content)

        then:
        ch.checkException()
        ch.inboundMessages().isEmpty()
        content.refCnt() == 1

        cleanup:
        if (content.refCnt() > 0) {
            content.release(content.refCnt())
        }
        ch.finishAndReleaseAll()
    }

    def 'ignored body content releases one reference'() {
        given:
        def ch = new EmbeddedChannel(new HttpStreamsServerHandler())
        // no content-length and no transfer-encoding: the request has no body
        def request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/")
        def content = retainedContent(new DefaultLastHttpContent(Unpooled.copiedBuffer("ignored", StandardCharsets.UTF_8)))

        when:
        ch.writeInbound(request)
        ch.writeInbound(content)

        then:
        ch.checkException()
        ch.readInbound() instanceof FullHttpRequest
        ch.inboundMessages().isEmpty()
        content.refCnt() == 1

        cleanup:
        if (content.refCnt() > 0) {
            content.release(content.refCnt())
        }
        ch.finishAndReleaseAll()
    }

    private static <T extends HttpContent> T retainedContent(T content) {
        // a second reference, owned by an upstream handler
        content.retain()
        assert content.refCnt() == 2
        return content
    }
}
