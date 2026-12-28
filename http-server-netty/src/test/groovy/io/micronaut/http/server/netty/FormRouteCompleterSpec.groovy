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

    private NettyHttpRequest request(NettyHttpServerConfiguration configuration) {
        def nettyRequest = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/")
        nettyRequest.headers().set("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
        return new NettyHttpRequest(nettyRequest, NettyByteBodyFactory.empty(), Mock(ChannelHandlerContext), new DefaultMutableConversionService(), configuration)
    }

    private static final String FIRST = "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"file\"; filename=\"f\"\r\n\r\nfirst half, "
    private static final String SECOND = "second half\r\n--" + BOUNDARY + "--\r\n"

    def 'a complete-field subscriber that cancels while its part is incomplete releases its reference once'() {
        given:
        def loop = new DefaultEventLoop()
        def configuration = new NettyHttpServerConfiguration()
        def request = request(configuration)
        def routeMatch = Mock(RouteMatch) { getVariableValues() >> [:] }
        List<InterfaceHttpData> parts = []
        def source = Sinks.many().unicast().<HttpContent> onBackpressureBuffer()
        BaseSubscriber<Object> claimant = new BaseSubscriber<Object>() {}
        FormRouteCompleter completer

        when: 'the field is claimed and the first chunk leaves its part incomplete'
        loop.submit {
            completer = new FormRouteCompleter(routeMatch, loop)
            HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(new FormDataHttpContentProcessor(request, configuration), source.asFlux())
                .doOnNext { parts.add(it) }
                .subscribe(completer)
            completer.claimFieldsComplete("file").subscribe(claimant)
            source.tryEmitNext(content(FIRST))
        }.get()

        then: 'the file is there and incomplete'
        parts.size() == 1
        !parts[0].completed

        when: 'the subscriber cancels, and the next chunk completes the part'
        loop.submit {
            claimant.cancel()
            source.tryEmitNext(content(SECOND, true))
            source.tryEmitComplete()
        }.get()

        then: 'the same file was emitted again, complete'
        parts.size() >= 2
        parts.every { it.is(parts[0]) }
        parts.last().completed

        when: 'the other owners release theirs'
        loop.submit { completer.release() }.get()

        then: 'the claimant gave back the reference it took exactly once'
        parts[0].refCnt() == 0

        cleanup:
        loop.shutdownGracefully()
    }

    def 'cancelling off the event loop releases the pending reference on the event loop'() {
        given:
        def loop = new DefaultEventLoop()
        def configuration = new NettyHttpServerConfiguration()
        def request = request(configuration)
        def routeMatch = Mock(RouteMatch) { getVariableValues() >> [:] }
        List<InterfaceHttpData> parts = []
        def source = Sinks.many().unicast().<HttpContent> onBackpressureBuffer()
        BaseSubscriber<Object> claimant = new BaseSubscriber<Object>() {}
        FormRouteCompleter completer
        def blocked = new java.util.concurrent.CountDownLatch(1)
        def unblock = new java.util.concurrent.CountDownLatch(1)

        loop.submit {
            completer = new FormRouteCompleter(routeMatch, loop)
            HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(new FormDataHttpContentProcessor(request, configuration), source.asFlux())
                .doOnNext { parts.add(it) }
                .subscribe(completer)
            completer.claimFieldsComplete("file").subscribe(claimant)
            source.tryEmitNext(content(FIRST))
        }.get()
        def before = parts[0].refCnt()

        when: 'the event loop is busy, for example in send, and another thread cancels'
        loop.execute { blocked.countDown(); unblock.await() }
        blocked.await()
        claimant.cancel()

        then: 'the cleanup waits for the event loop, so it cannot interleave with send'
        parts[0].refCnt() == before

        when: 'the event loop is free again'
        unblock.countDown()
        loop.submit { }.get()

        then: 'the claimant gave back its reference'
        parts[0].refCnt() == before - 1

        when: 'the part completes, which fails to emit but must not release again'
        loop.submit {
            source.tryEmitNext(content(SECOND, true))
            source.tryEmitComplete()
            completer.release()
        }.get()

        then:
        parts[0].refCnt() == 0

        cleanup:
        loop.shutdownGracefully()
    }
}
