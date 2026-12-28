package io.micronaut.http.server.netty

import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.HttpContent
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
        given: 'one chunk with a complete part and the start of another one'
        def chunk = content("--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"foo\"\r\n\r\nbar\r\n"
            + "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"baz\"\r\n\r\nnot complete")
        List<InterfaceHttpData> delivered = []
        List<InterfaceHttpData> discarded = []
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

        when: 'the route takes the first part and cancels'
        HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(processor(), Flux.just(chunk))
            .doOnDiscard(InterfaceHttpData) { discarded.add(it.retain()) }
            .subscribe(subscriber)
        subscriber.cancel()

        then: 'the second part was really discarded, and released once by the discard hook and once by the decoder (only our own retain is left)'
        delivered.size() == 1
        discarded.size() == 1
        !discarded[0].is(delivered[0])
        discarded[0].refCnt() == 1

        when:
        discarded[0].release()
        delivered[0].release()

        then:
        discarded[0].refCnt() == 0
        delivered[0].refCnt() == 0
    }

    def 'every input entry that arrives after the route cancelled is released'() {
        given: 'a chunk that decodes to two parts, and an entry that arrives twice after the cancel, with one reference for each'
        def first = content("--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"foo\"\r\n\r\nbar\r\n"
            + "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"baz\"\r\n\r\nnot complete")
        def late = content("more")
        late.retain()
        org.reactivestreams.Subscriber<? super HttpContent> upstream = null
        org.reactivestreams.Publisher<HttpContent> source = { s -> upstream = s; s.onSubscribe([request: { long n -> }, cancel: { }] as org.reactivestreams.Subscription) }
        def subscriber = new BaseSubscriber<InterfaceHttpData>() {
            @Override
            protected void hookOnSubscribe(org.reactivestreams.Subscription s) {
                s.request(1)
            }

            @Override
            protected void hookOnNext(InterfaceHttpData value) {
                value.release()
            }
        }

        when: 'the route takes one part and cancels, and the upstream still delivers'
        HttpContentProcessorAsReactiveProcessor.<InterfaceHttpData> asPublisher(processor(), source).subscribe(subscriber)
        upstream.onNext(first)
        subscriber.cancel()
        upstream.onNext(late)
        upstream.onNext(late)

        then:
        late.refCnt() == 0
    }
}
