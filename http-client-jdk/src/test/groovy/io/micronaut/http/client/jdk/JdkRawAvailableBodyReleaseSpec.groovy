package io.micronaut.http.client.jdk

import io.micronaut.core.convert.ConversionService
import io.micronaut.http.HttpRequest
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import spock.lang.Specification

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Flow

/**
 * An in-memory request body of the raw client is released before the request is sent, so its
 * release does not depend on how the JDK client reads the body.
 */
class JdkRawAvailableBodyReleaseSpec extends Specification {
    private static final URI TARGET = URI.create("http://localhost/raw-body")

    ByteBuf buf = Unpooled.buffer().writeBytes("hello".getBytes(StandardCharsets.UTF_8))
    CloseableByteBody body = new NettyByteBodyFactory(new EmbeddedChannel()).adapt(buf)

    void "the buffer is released when the JDK client cancels the body before it requests it"() {
        given:
        java.net.http.HttpRequest.BodyPublisher publisher = publisher()

        when:
        publisher.subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override
            void onSubscribe(Flow.Subscription subscription) {
                subscription.cancel()
            }

            @Override
            void onNext(ByteBuffer item) {
            }

            @Override
            void onError(Throwable throwable) {
            }

            @Override
            void onComplete() {
            }
        })
        // the end of the exchange
        body.close()

        then:
        buf.refCnt() == 0
    }

    void "the buffer is released once the request is built, and its length is kept"() {
        when:
        java.net.http.HttpRequest.BodyPublisher publisher = publisher()

        then:
        publisher.contentLength() == 5
        buf.refCnt() == 0

        when: "the end of the exchange"
        body.close()

        then:
        noExceptionThrown()
        buf.refCnt() == 0
    }

    private java.net.http.HttpRequest.BodyPublisher publisher() {
        def request = new RawHttpRequestWrapper<>(ConversionService.SHARED, HttpRequest.POST(TARGET, null), body)
        return HttpRequestFactory.builder(TARGET, request, new DefaultHttpClientConfiguration(), null, null, null)
            .build().bodyPublisher().orElseThrow()
    }
}
