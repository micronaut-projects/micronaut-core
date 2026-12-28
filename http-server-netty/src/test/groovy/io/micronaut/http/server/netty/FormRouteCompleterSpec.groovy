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

    def 'cancelling off the event loop releases the pending reference at once, even if the loop is busy or full'() {
        given:
        def loop = new DefaultEventLoop() {
            @Override
            protected Queue<Runnable> newTaskQueue(int maxPendingTasks) {
                return new java.util.concurrent.LinkedBlockingQueue<Runnable>(1)
            }
        }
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

        when: 'the event loop is busy (its queue full or not), and another thread cancels'
        loop.execute { blocked.countDown(); unblock.await() }
        blocked.await()
        if (fillQueue) {
            try { 10.times { loop.execute { } } } catch (java.util.concurrent.RejectedExecutionException ignored) { }
        }
        claimant.cancel()

        then: 'the reference is given back without waiting for the event loop'
        parts[0].refCnt() == before - 1

        when: 'the event loop is free again, and the part completes, which must not release again'
        unblock.countDown()
        def done = false
        while (!done) {
            try {
                loop.submit {
                    source.tryEmitNext(content(SECOND, true))
                    source.tryEmitComplete()
                    completer.release()
                }.get()
                done = true
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // the queue is still draining
                Thread.sleep(1)
            }
        }

        then:
        parts[0].refCnt() == 0

        cleanup:
        unblock.countDown()
        loop.shutdownGracefully()

        where:
        fillQueue << [false, true]
    }

    def 'a cancel racing with the first chunk neither leaks nor double releases the reference'() {
        given:
        def loop = new DefaultEventLoop()
        def configuration = new NettyHttpServerConfiguration()
        def routeMatch = Mock(RouteMatch) { getVariableValues() >> [:] }
        def bad = 0

        when:
        3000.times {
            def request = request(configuration)
            List<InterfaceHttpData> parts = []
            def source = Sinks.many().unicast().<HttpContent> onBackpressureBuffer()
            // the subscriber owns what it is given
            BaseSubscriber<Object> claimant = new BaseSubscriber<Object>() {
                @Override
                protected void hookOnNext(Object value) {
                    ((io.netty.util.ReferenceCounted) value).release()
                }
            }
            FormRouteCompleter completer
            loop.submit {
                completer = new FormRouteCompleter(routeMatch, loop)
                HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(new FormDataHttpContentProcessor(request, configuration), source.asFlux())
                    .doOnNext { parts.add(it) }
                    .subscribe(completer)
                completer.claimFieldsComplete("file").subscribe(claimant)
            }.get()
            def go = new java.util.concurrent.CountDownLatch(1)
            def canceller = Thread.start { go.await(); claimant.cancel() }
            loop.submit {
                go.countDown()
                source.tryEmitNext(content(FIRST))
            }.get()
            canceller.join()
            // the completing chunk is sent after the cancel, which is what a late chunk looks like
            loop.submit {
                source.tryEmitNext(content(SECOND, true))
                source.tryEmitComplete()
                completer.release()
            }.get()
            if (parts[0].refCnt() != 0) {
                bad++
            }
        }

        then:
        bad == 0

        cleanup:
        loop.shutdownGracefully()
    }
}
