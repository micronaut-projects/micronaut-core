package io.micronaut.http.server.netty

import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.http.exceptions.ContentLengthExceededException
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.multipart.HttpData
import io.netty.handler.codec.http.multipart.InterfaceHttpData
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class FormDataHttpContentProcessorSpec extends Specification {
    private static final String BOUNDARY = "boundary"

    def cleanup() {
        FormDataHttpContentProcessor.contribCodecMissing = false
    }

    private FormDataHttpContentProcessor processor(boolean multipart, boolean contrib, NettyHttpServerConfiguration configuration = new NettyHttpServerConfiguration()) {
        FormDataHttpContentProcessor.contribCodecMissing = !contrib
        def nettyRequest = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/")
        nettyRequest.headers().set("Content-Type", multipart ? "multipart/form-data; boundary=" + BOUNDARY : "application/x-www-form-urlencoded")
        def request = new NettyHttpRequest(nettyRequest, NettyByteBodyFactory.empty(), Mock(ChannelHandlerContext), new DefaultMutableConversionService(), configuration)
        return new FormDataHttpContentProcessor(request, configuration)
    }

    private static DefaultHttpContent content(String s, boolean last = false) {
        def buf = Unpooled.copiedBuffer(s, StandardCharsets.UTF_8)
        return last ? new DefaultLastHttpContent(buf) : new DefaultHttpContent(buf)
    }

    private static String part(String name, String value) {
        return "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
    }

    def 'unfinished data is released once when the decoder is destroyed first'(boolean multipart, boolean contrib) {
        given:
        def processor = processor(multipart, contrib)
        List<InterfaceHttpData> out = []

        when:
        processor.add(content(multipart ? part("foo", "some content that is not ") : "foo=some+content+that+is+not+"), out)
        processor.add(content("complete yet, and never will be"), out)
        then:
        !out.isEmpty()
        out.every { it.is(out[0]) }
        !((HttpData) out[0]).completed

        when: 'the request fails, and then downstream releases what it got'
        processor.cancel()
        then:
        out[0].refCnt() == 1

        when:
        out[0].release()
        then:
        out[0].refCnt() == 0

        where:
        multipart | contrib
        false     | false
        true      | false
        true      | true
    }

    def 'unfinished data is released once when downstream releases first'(boolean multipart, boolean contrib) {
        given:
        def processor = processor(multipart, contrib)
        List<InterfaceHttpData> out = []

        when:
        processor.add(content(multipart ? part("foo", "some content that is not complete") : "foo=some+content+that+is+not+complete"), out)
        then:
        !out.isEmpty()
        !((HttpData) out[0]).completed

        when:
        out[0].release()
        then:
        out[0].refCnt() == 1

        when:
        processor.cancel()
        then:
        out[0].refCnt() == 0

        where:
        multipart | contrib
        false     | false
        true      | false
        true      | true
    }

    def 'data that was passed on before it completed is released once'(boolean multipart, boolean contrib) {
        given:
        def processor = processor(multipart, contrib)
        List<InterfaceHttpData> out = []

        when:
        processor.add(content(multipart ? part("foo", "first half, ") : "foo=first+half%2C+"), out)
        processor.add(content(multipart ? "second half\r\n--" + BOUNDARY + "--\r\n" : "second+half", true), out)
        processor.complete(out)
        def distinct = out.unique(false) { a, b -> a.is(b) ? 0 : 1 }
        then:
        distinct.size() == 1
        ((HttpData) distinct[0]).completed
        ((HttpData) distinct[0]).getString(StandardCharsets.UTF_8) == "first half, second half"
        distinct[0].refCnt() == 1

        when:
        distinct[0].release()
        then:
        distinct[0].refCnt() == 0

        where:
        multipart | contrib
        false     | false
        true      | false
        true      | true
    }

    def 'data that completed while a later field failed is released once'(boolean multipart, boolean contrib) {
        given:
        def configuration = new NettyHttpServerConfiguration()
        configuration.formMaxFields = 1
        def processor = processor(multipart, contrib, configuration)
        List<InterfaceHttpData> out = []

        when:
        processor.add(content(multipart ? part("foo", "first half, ") : "foo=first+half%2C+"), out)
        then:
        out.size() == 1

        when:
        processor.add(content(multipart ?
                "second half\r\n" + part("bar", "x") + "\r\n" + part("baz", "y") + "\r\n--" + BOUNDARY + "--\r\n" :
                "second+half&bar=x&baz=y", true), out)
        then:
        thrown(ContentLengthExceededException)
        out.every { it.is(out[0]) }
        out[0].refCnt() == 1

        when:
        out[0].release()
        then:
        out[0].refCnt() == 0

        where:
        multipart | contrib
        false     | false
        true      | false
        true      | true
    }
}
