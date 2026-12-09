package io.micronaut.http.server.netty

import io.micronaut.core.convert.DefaultConversionService
import io.micronaut.http.netty.stream.DefaultStreamedHttpRequest
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.multipart.HttpData
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Sinks
import spock.lang.Specification
import spock.lang.Timeout

import java.nio.charset.StandardCharsets

/**
 * Checks form decoding and the reference counting of form data through {@link FormDataHttpContentProcessor},
 * for each kind of storage the {@link io.netty.handler.codec.http.multipart.DefaultHttpDataFactory} can use.
 * Since netty 4.2.22, {@code HttpPostStandardRequestDecoder} url-decodes attributes that are not in memory
 * from disk, and releases the attribute it is still receiving when it is destroyed.
 */
@Timeout(30)
class FormDataHttpContentProcessorSpec extends Specification {
    private static final String BOUNDARY = "boundary"

    private static NettyHttpServerConfiguration configuration(String storage) {
        def configuration = new NettyHttpServerConfiguration()
        switch (storage) {
            case 'disk':
                configuration.multipart.disk = true
                break
            case 'mixed':
                configuration.multipart.mixed = true
                configuration.multipart.threshold = 4
                break
            default:
                break
        }
        return configuration
    }

    private static String part(String name, String value) {
        return "--" + BOUNDARY + "\r\ncontent-disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value
    }

    private static HttpContent content(String s, boolean last = false) {
        def buf = Unpooled.copiedBuffer(s, StandardCharsets.UTF_8)
        return last ? new DefaultLastHttpContent(buf) : new DefaultHttpContent(buf)
    }

    private static class Run {
        final Sinks.Many<HttpContent> input = Sinks.many().unicast().onBackpressureBuffer()
        final List<HttpData> received = []
        Subscription subscription
        Throwable error
        boolean completed

        Run(boolean multipart, NettyHttpServerConfiguration configuration, ChannelHandlerContext ctx) {
            def nettyRequest = new DefaultStreamedHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/", input.asFlux())
            nettyRequest.headers().set("Content-Type", multipart ?
                    "multipart/form-data; boundary=" + BOUNDARY :
                    "application/x-www-form-urlencoded")
            def request = new NettyHttpRequest(nettyRequest, ctx, new DefaultConversionService(), configuration)
            def processor = new FormDataHttpContentProcessor(request, configuration)
            processor.subscribe(new Subscriber<HttpData>() {
                @Override
                void onSubscribe(Subscription s) {
                    subscription = s
                    s.request(Long.MAX_VALUE)
                }

                @Override
                void onNext(HttpData data) {
                    received.add(data)
                }

                @Override
                void onError(Throwable t) {
                    error = t
                }

                @Override
                void onComplete() {
                    completed = true
                }
            })
        }

        void send(String s, boolean last = false) {
            input.emitNext(content(s, last), Sinks.EmitFailureHandler.FAIL_FAST)
        }

        void finish() {
            input.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST)
        }

        List<HttpData> distinct() {
            List<HttpData> distinct = []
            received.each { d -> if (!distinct.any { it.is(d) }) distinct.add(d) }
            return distinct
        }

        /** Downstream releases each reference it received. */
        void releaseReceived() {
            received.each { it.release() }
        }
    }

    def 'url encoded values are decoded (storage=#storage, split=#split)'(String storage, boolean split) {
        given:
        def run = new Run(false, configuration(storage), Mock(ChannelHandlerContext))

        when:
        if (split) {
            run.send("name=Fred+Flint")
            run.send("stone%21&age=45", true)
        } else {
            run.send("name=Fred+Flintstone%21&age=45", true)
        }
        run.finish()

        then:
        run.error == null
        run.completed
        def data = run.distinct()
        data*.name == ['name', 'age']
        data.every { it.completed }
        data[0].getString(StandardCharsets.UTF_8) == "Fred Flintstone!"
        data[1].getString(StandardCharsets.UTF_8) == "45"

        when: 'downstream releases what it received'
        run.releaseReceived()

        then: 'nothing is leaked or released twice'
        data.every { it.refCnt() == 0 }

        where:
        [storage, split] << [['memory', 'disk', 'mixed'], [false, true]].combinations()
    }

    def 'a value that is still being received is released once when the request is cancelled (multipart=#multipart, storage=#storage, releaseFirst=#releaseFirst)'(boolean multipart, String storage, boolean releaseFirst) {
        given:
        def run = new Run(multipart, configuration(storage), Mock(ChannelHandlerContext))

        when:
        run.send(multipart ? part("name", "some content that is not ") : "name=some+content+that+is+not+")
        run.send("complete yet%21")

        then:
        run.error == null
        !run.received.isEmpty()
        def data = run.distinct()
        data.size() == 1
        !data[0].completed

        when:
        if (releaseFirst) {
            run.releaseReceived()
            run.subscription.cancel()
        } else {
            run.subscription.cancel()
            run.releaseReceived()
        }

        then:
        noExceptionThrown()
        data[0].refCnt() == 0

        where:
        [multipart, storage, releaseFirst] << [[false, true], ['memory', 'disk', 'mixed'], [false, true]].combinations()
    }
}
