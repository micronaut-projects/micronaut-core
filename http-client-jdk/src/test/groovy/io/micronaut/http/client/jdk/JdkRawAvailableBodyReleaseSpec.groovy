package io.micronaut.http.client.jdk

import io.micronaut.core.convert.ConversionService
import io.micronaut.http.HttpRequest
import io.micronaut.http.body.CloseableAvailableByteBody
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.RawHttpClient
import io.micronaut.http.netty.body.NettyByteBodyFactory
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import reactor.core.publisher.BaseSubscriber
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    void "a cancel while the body is claimed does not release the buffer a second time"() {
        given:
        RawHttpClient client = RawHttpClient.create(TARGET)
        CountDownLatch claiming = new CountDownLatch(1)
        CountDownLatch finishClaim = new CountDownLatch(1)
        AtomicBoolean claimed = new AtomicBoolean()
        AtomicBoolean closedDuringClaim = new AtomicBoolean()
        CloseableAvailableByteBody available = (CloseableAvailableByteBody) body
        CloseableAvailableByteBody slow = new CloseableAvailableByteBody() {
            @Delegate(excludes = ['toByteArray', 'close'])
            CloseableAvailableByteBody delegate = available

            @Override
            byte[] toByteArray() {
                claiming.countDown()
                finishClaim.await(30, TimeUnit.SECONDS)
                byte[] bytes = delegate.toByteArray()
                claimed.set(true)
                return bytes
            }

            @Override
            void close() {
                if (!claimed.get()) {
                    closedDuringClaim.set(true)
                }
                delegate.close()
            }
        }
        BaseSubscriber<Object> subscriber = new BaseSubscriber<Object>() {
            @Override
            protected void hookOnError(Throwable throwable) {
            }
        }

        when:
        Thread exchange = Thread.start { client.exchange(HttpRequest.POST(TARGET, null), slow, null).subscribe(subscriber) }
        assert claiming.await(30, TimeUnit.SECONDS)
        Thread cancel = Thread.start { subscriber.cancel() }
        // the cancel either waits for the claim, or closes the body in the middle of it
        new PollingConditions(timeout: 30).eventually {
            assert closedDuringClaim.get() || cancel.state == Thread.State.BLOCKED
        }
        finishClaim.countDown()
        cancel.join(30_000)
        exchange.join(30_000)

        then:
        !closedDuringClaim.get()
        claimed.get()
        buf.refCnt() == 0

        cleanup:
        finishClaim.countDown()
        client?.close()
    }

    private java.net.http.HttpRequest.BodyPublisher publisher() {
        def request = new RawHttpRequestWrapper<>(ConversionService.SHARED, HttpRequest.POST(TARGET, null), body)
        return HttpRequestFactory.builder(TARGET, request, new DefaultHttpClientConfiguration(), null, null, null)
            .build().bodyPublisher().orElseThrow()
    }
}
