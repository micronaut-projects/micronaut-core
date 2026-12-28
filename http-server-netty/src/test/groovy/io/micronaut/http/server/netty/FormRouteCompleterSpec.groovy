package io.micronaut.http.server.netty

import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.micronaut.web.router.RouteMatch
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.DefaultEventLoop
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.multipart.InterfaceHttpData
import reactor.core.publisher.BaseSubscriber
import reactor.core.publisher.Sinks
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class FormRouteCompleterSpec extends Specification {
    private static final String BOUNDARY = "boundary"

    private static HttpContent content(String s, boolean last = false) {
        def buf = Unpooled.copiedBuffer(s, StandardCharsets.UTF_8)
        return last ? new DefaultLastHttpContent(buf) : new DefaultHttpContent(buf)
    }

    def 'a complete-field subscriber that cancels while its part is incomplete releases its reference once'() {
        given:
        def loop = new DefaultEventLoop()
        def configuration = new NettyHttpServerConfiguration()
        def nettyRequest = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/")
        nettyRequest.headers().set("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
        def request = new NettyHttpRequest(nettyRequest, NettyByteBodyFactory.empty(), Mock(ChannelHandlerContext), new DefaultMutableConversionService(), configuration)
        def routeMatch = Mock(RouteMatch) { getVariableValues() >> [:] }
        List<InterfaceHttpData> parts = []
        def source = Sinks.many().unicast().<HttpContent> onBackpressureBuffer()
        BaseSubscriber<Object> claimant = new BaseSubscriber<Object>() {}

        when: 'the field is claimed, the first chunk leaves its part incomplete, and the subscriber cancels'
        loop.submit {
            def completer = new FormRouteCompleter(routeMatch, loop)
            def flux = HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(new FormDataHttpContentProcessor(request, configuration), source.asFlux())
                .doOnNext { parts.add(it) }
            flux.subscribe(completer)
            completer.claimFieldsComplete("file").subscribe(claimant)
            source.tryEmitNext(content("--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"file\"; filename=\"f\"\r\n\r\nfirst half, "))
            claimant.cancel()
            // the second chunk completes the part, and another field keeps the request flowing
            source.tryEmitNext(content("second half\r\n--" + BOUNDARY + "--\r\n", true))
            source.tryEmitComplete()
            completer.release()
        }.get()

        then: 'the claimant gave back the reference it took exactly once, the other owners released theirs'
        parts.size() >= 1
        parts.every { it.refCnt() == 0 }

        cleanup:
        loop.shutdownGracefully()
    }
}
