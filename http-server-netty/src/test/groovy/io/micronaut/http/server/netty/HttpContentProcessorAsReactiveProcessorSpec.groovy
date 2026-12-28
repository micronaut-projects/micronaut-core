package io.micronaut.http.server.netty

import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.multipart.InterfaceHttpData
import reactor.core.publisher.Flux
import reactor.core.publisher.BaseSubscriber
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class HttpContentProcessorAsReactiveProcessorSpec extends Specification {
    private static final String BOUNDARY = "boundary"

    private FormDataHttpContentProcessor processor() {
        def nettyRequest = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/")
        nettyRequest.headers().set("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
        def configuration = new NettyHttpServerConfiguration()
        def request = new NettyHttpRequest(nettyRequest, NettyByteBodyFactory.empty(), Mock(ChannelHandlerContext), new DefaultMutableConversionService(), configuration)
        return new FormDataHttpContentProcessor(request, configuration)
    }

    private static DefaultHttpContent content(String s) {
        return new DefaultHttpContent(Unpooled.copiedBuffer(s, StandardCharsets.UTF_8))
    }

    private static final List<String> CHUNKS = [
        "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"foo\"\r\n\r\nfirst half, ",
        "second half, not complete yet"
    ]

    def 'a notification of a part that was delivered before is not released when it is discarded'() {
        given:
        List<InterfaceHttpData> delivered = []
        def subscriber = new BaseSubscriber<InterfaceHttpData>() {
            @Override
            protected void hookOnSubscribe(org.reactivestreams.Subscription s) {
                s.request(1)
            }

            @Override
            protected void hookOnNext(InterfaceHttpData value) {
                delivered.add(value)
            }
        }

        when: 'the first notification is delivered, the second one waits for demand, and then the route cancels'
        HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(processor(), Flux.fromIterable(CHUNKS.collect { content(it) })).subscribe(subscriber)
        subscriber.cancel()

        then: 'the delivered reference is still owned by the downstream'
        delivered.size() == 1
        delivered[0].refCnt() == 1

        when:
        delivered[0].release()

        then:
        delivered[0].refCnt() == 0
    }

    def 'a part that was never delivered is released once'() {
        given:
        List<InterfaceHttpData> discarded = []
        def subscriber = new BaseSubscriber<InterfaceHttpData>() {
            @Override
            protected void hookOnSubscribe(org.reactivestreams.Subscription s) {
            }
        }

        when: 'the route cancels before it demanded anything'
        HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(processor(), Flux.fromIterable(CHUNKS.collect { content(it) }))
            .doOnDiscard(InterfaceHttpData) { discarded.add(it) }
            .subscribe(subscriber)
        subscriber.cancel()

        then: 'neither the decoder nor the downstream reference is left'
        discarded.every { it.refCnt() == 0 }
    }
}
