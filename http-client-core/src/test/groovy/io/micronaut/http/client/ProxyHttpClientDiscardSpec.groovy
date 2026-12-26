package io.micronaut.http.client

import io.micronaut.core.io.buffer.ReferenceCounted
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.ByteBodyHttpResponseWrapper
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpResponseWrapper
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableByteBodyHttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.internal.ProxyResponses
import org.reactivestreams.Publisher
import org.slf4j.Logger

import reactor.core.publisher.Mono
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * The runtime-neutral discard of a proxied response that is not relayed: the default
 * implementation closes the response that carries the bytes, or a closeable body, and never
 * throws.
 */
class ProxyHttpClientDiscardSpec extends Specification {

    static class ReactiveClient implements ProxyHttpClient {
        @Override
        Publisher<MutableHttpResponse<?>> proxy(HttpRequest<?> request) {
            return Mono.just(HttpResponse.ok('done'))
        }
    }

    static class AsyncClient implements AsyncProxyHttpClient {
        @Override
        CompletionStage<MutableHttpResponse<?>> proxy(HttpRequest<?> request, ProxyRequestOptions options) {
            return CompletableFuture.completedFuture(HttpResponse.ok('done'))
        }

        @Override
        void close() {
        }
    }

    static class DiscardingClient extends ReactiveClient {
        List<HttpResponse<?>> discarded = []

        @Override
        void discard(HttpResponse<?> response) {
            discarded << response
        }
    }

    void "a response carrying bytes is closed"() {
        given:
        CloseableByteBody body = Mock()
        ByteBodyHttpResponse<?> response = ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(), body)

        when:
        new ReactiveClient().discard(response)

        then:
        1 * body.close()
    }

    void "the mutable response of a proxied exchange is closed"() {
        given:
        CloseableByteBody body = Mock()
        MutableHttpResponse<?> response = MutableByteBodyHttpResponse.of(HttpResponse.ok(), body)

        when:
        new ReactiveClient().discard(response)

        then:
        1 * body.close()
    }

    void "a wrapped response is unwrapped and closed"() {
        given:
        CloseableByteBody body = Mock()
        HttpResponse<?> response = new HttpResponseWrapper<>(new HttpResponseWrapper<>(MutableByteBodyHttpResponse.of(HttpResponse.ok(), body)))

        when:
        new ReactiveClient().discard(response)

        then:
        1 * body.close()
    }

    void "a closeable body is closed (#description)"() {
        given:
        AutoCloseable body = description == 'closeable' ? Mock(Closeable) : Mock(AutoCloseable)

        when:
        new ReactiveClient().discard(HttpResponse.ok(body))

        then:
        1 * body.close()

        where:
        description << ['closeable', 'auto closeable']
    }

    void "a response without resources is left alone"() {
        when:
        new ReactiveClient().discard(HttpResponse.ok('text'))
        new ReactiveClient().discard(HttpResponse.noContent())

        then:
        noExceptionThrown()
    }

    void "a failure to close the response bytes is swallowed"() {
        given:
        CloseableByteBody body = Mock()
        body.close() >> { throw new IllegalStateException('already closed') }

        when:
        new ReactiveClient().discard(ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(), body))

        then:
        noExceptionThrown()
    }

    void "a failure to close the body is swallowed"() {
        given:
        AutoCloseable closeable = Mock()
        closeable.close() >> { throw new IOException('closed') }

        when:
        new ReactiveClient().discard(HttpResponse.ok(closeable))

        then:
        noExceptionThrown()
    }

    void "a closeable body is closed before the response bytes, and a failure does not skip the bytes"() {
        given:
        AutoCloseable closeable = Mock()
        CloseableByteBody body = Mock()
        ByteBodyHttpResponse<?> response = ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(closeable), body)

        when:
        new ReactiveClient().discard(response)

        then:
        1 * closeable.close() >> { throw new IOException('closed') }

        then:
        1 * body.close()
        noExceptionThrown()
    }

    void "a failure is logged at debug level with the given logger, naming the status"() {
        given:
        Logger log = Mock()
        log.isDebugEnabled() >> true
        IOException failure = new IOException('closed')
        AutoCloseable closeable = Mock()
        closeable.close() >> { throw failure }
        HttpResponse<?> response = HttpResponse.status(HttpStatus.BAD_GATEWAY).body(closeable)

        when:
        ProxyResponses.discard(response, log)

        then:
        1 * log.debug('Failed to discard the proxied response (status {}): {}', 502, response, failure)
    }

    void "a status that cannot be read is logged as unknown"() {
        given:
        Logger log = Mock()
        log.isDebugEnabled() >> true
        AutoCloseable closeable = Mock()
        closeable.close() >> { throw new IOException('closed') }
        HttpResponse<?> response = Stub() {
            code() >> { throw new IllegalStateException('no status') }
            getBody() >> Optional.of(closeable)
        }

        when:
        ProxyResponses.discard(response, log)

        then:
        1 * log.debug(_ as String, 'unknown', response, _ as IOException)
    }

    void "nothing is logged when debug logging is off"() {
        given:
        Logger log = Mock()
        log.isDebugEnabled() >> false
        AutoCloseable closeable = Mock()
        closeable.close() >> { throw new IOException('closed') }

        when:
        ProxyResponses.discard(HttpResponse.ok(closeable), log)

        then:
        0 * log.debug(*_)
    }

    void "a null response is left alone"() {
        when:
        new ReactiveClient().discard(null)

        then:
        noExceptionThrown()
    }

    void "a body that cannot be read does not keep the response bytes from being closed"() {
        given:
        CloseableByteBody body = Mock()
        HttpResponse<?> unreadable = Stub() {
            getBody() >> { throw new IllegalStateException('cannot read the body') }
        }

        when:
        new ReactiveClient().discard(ByteBodyHttpResponseWrapper.wrap(unreadable, body))

        then:
        1 * body.close()
        noExceptionThrown()
    }

    void "a closeable body of a wrapped response is closed"() {
        given:
        AutoCloseable closeable = Mock()

        when:
        new ReactiveClient().discard(new HttpResponseWrapper<>(HttpResponse.ok(closeable)))

        then:
        1 * closeable.close()
    }

    void "a wrapper that exposes a body of its own has that body closed as well as the bytes it wraps"() {
        given: 'a filter wraps a response that carries bytes and has no object body'
        AutoCloseable wrapperBody = Mock()
        CloseableByteBody bytes = Mock()
        HttpResponse<?> response = new HttpResponseWrapper<Object>(MutableByteBodyHttpResponse.of(HttpResponse.ok(), bytes)) {
            @Override
            Optional<Object> getBody() {
                return Optional.of(wrapperBody)
            }
        }

        when:
        new ReactiveClient().discard(response)

        then:
        1 * wrapperBody.close()

        then:
        1 * bytes.close()
    }

    void "a body that a wrapper shares with its delegate is closed once"() {
        given:
        AutoCloseable closeable = Mock()
        CloseableByteBody bytes = Mock()
        HttpResponse<?> response = new HttpResponseWrapper<>(ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(closeable), bytes))

        when:
        new ReactiveClient().discard(response)

        then:
        1 * closeable.close()
        1 * bytes.close()
    }

    void "a closeable body is closed before the response bytes"() {
        given:
        AutoCloseable closeable = Mock()
        CloseableByteBody body = Mock()

        when:
        new ReactiveClient().discard(ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(closeable), body))

        then:
        1 * closeable.close()

        then:
        1 * body.close()
    }

    void "the bytes of a proxied response are closed once when it is discarded twice"() {
        given: 'the response type the proxy clients return'
        CloseableByteBody body = Mock()
        MutableHttpResponse<?> response = MutableByteBodyHttpResponse.of(HttpResponse.ok(), body)
        ProxyHttpClient client = new ReactiveClient()

        when: 'discard is called twice, e.g. from a catch block and a doOnDiscard hook'
        client.discard(response)
        client.discard(response)

        then: 'nothing is released twice, and nothing is thrown'
        1 * body.close()
        noExceptionThrown()
    }

    void "an object body and the bytes of a proxied response are closed once when it is discarded twice"() {
        given: 'a mutable response that exposes the closeable body of the response it was made from'
        AutoCloseable closeable = Mock()
        CloseableByteBody bytes = Mock()
        MutableHttpResponse<?> response = MutableByteBodyHttpResponse.of(HttpResponse.ok(closeable), bytes)
        ProxyHttpClient client = new ReactiveClient()

        when: 'body(null) cannot detach that body while the response still carries its bytes'
        client.discard(response)
        client.discard(response)

        then:
        1 * closeable.close()
        1 * bytes.close()
        noExceptionThrown()
    }

    void "responses that share their attributes have their own bytes closed, and a shared body closed once"() {
        given: 'two responses with bytes of their own, made from the same status, headers and body'
        AutoCloseable shared = Mock()
        CloseableByteBody firstBytes = Mock()
        CloseableByteBody secondBytes = Mock()
        HttpResponse<?> metadata = HttpResponse.ok(shared)
        HttpResponse<?> first = ByteBodyHttpResponseWrapper.wrap(metadata, firstBytes)
        HttpResponse<?> second = ByteBodyHttpResponseWrapper.wrap(metadata, secondBytes)
        ProxyHttpClient client = new ReactiveClient()

        when: 'each is discarded twice'
        [first, second, first, second].each { client.discard(it) }

        then:
        1 * firstBytes.close()
        1 * secondBytes.close()
        1 * shared.close()
    }

    void "a reference-counted body is released and not also closed"() {
        given:
        ReferenceCounted body = Mock(ReferenceCounted, additionalInterfaces: [AutoCloseable])

        when:
        new ReactiveClient().discard(HttpResponse.ok(body))

        then:
        1 * body.release()
        0 * ((AutoCloseable) body).close()
    }

    void "a body is released once when a response is discarded twice (#description)"() {
        given:
        Object body = Mock(bodyType)
        MutableHttpResponse<?> response = HttpResponse.ok(body)
        ProxyHttpClient client = new ReactiveClient()

        when:
        client.discard(response)
        client.discard(response)

        then: 'the response is marked as discarded and keeps its body, which is released once'
        1 * body."$method"()
        response.getBody().get().is(body)

        where:
        description         | bodyType         | method
        'reference-counted' | ReferenceCounted | 'release'
        'closeable'         | AutoCloseable    | 'close'
    }

    void "the async view of a reactive client discards through the client"() {
        given:
        DiscardingClient client = new DiscardingClient()
        HttpResponse<?> response = HttpResponse.ok('text')

        when:
        client.toAsyncProxy().discard(response)

        then:
        client.discarded == [response]
    }

    void "the default async discard closes the response"() {
        given: 'an async client that inherits the default discard, unlike the adapter of toAsyncProxy()'
        CloseableByteBody body = Mock()
        AsyncProxyHttpClient client = new AsyncClient()

        when:
        client.discard(MutableByteBodyHttpResponse.of(HttpResponse.ok(), body))

        then:
        1 * body.close()
    }
}
