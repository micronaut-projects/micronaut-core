package io.micronaut.http.body

import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.core.io.buffer.ByteBuffer
import io.micronaut.core.io.buffer.ReadBuffer
import io.micronaut.core.io.buffer.ReadBufferFactory
import io.micronaut.core.type.Argument
import io.micronaut.http.MediaType
import io.micronaut.http.simple.SimpleHttpHeaders
import io.micronaut.runtime.ApplicationConfiguration
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class StringBodyReaderChunkedCompletionSpec extends Specification {

    void "a subscriber requesting exactly as many strings as there are chunks is completed"() {
        given:
        def reader = new StringBodyReader(new ApplicationConfiguration())
        Flux<ByteBuffer<?>> input = Flux.just(
                ByteArrayBufferFactory.INSTANCE.wrap('one'.getBytes(StandardCharsets.UTF_8)),
                ByteArrayBufferFactory.INSTANCE.wrap('two'.getBytes(StandardCharsets.UTF_8)))
        List<String> received = []
        boolean completed = false
        Throwable failure = null

        when:
        reader.readChunked(Argument.STRING, MediaType.TEXT_PLAIN_TYPE, new SimpleHttpHeaders(), input).subscribe(new Subscriber<String>() {
            @Override
            void onSubscribe(Subscription s) {
                s.request(2)
            }

            @Override
            void onNext(String s) {
                received << s
            }

            @Override
            void onError(Throwable t) {
                failure = t
            }

            @Override
            void onComplete() {
                completed = true
            }
        })

        then:
        failure == null
        received == ['one', 'two']
        completed
    }

    void "a UTF-8 character split across pieces is decoded once its last byte arrives"() {
        given:
        def euro = '€'.getBytes(StandardCharsets.UTF_8)
        def pieceReader = openPieceReader(MediaType.TEXT_PLAIN_TYPE)

        when:
        pieceReader.read(heap(bytes('a'), slice(euro, 0, 2)))
        pieceReader.read(heap(slice(euro, 2, 3), bytes('b')))
        // no larger than the first piece, so it is decoded into the same output buffer
        pieceReader.read(heap(bytes('é')))
        pieceReader.complete()

        then:
        drain(pieceReader) == ['a', '€b', 'é']
    }

    void "incomplete UTF-8 bytes at the end of the input are decoded as a replacement character"() {
        given:
        def euro = '€'.getBytes(StandardCharsets.UTF_8)
        def pieceReader = openPieceReader(MediaType.TEXT_PLAIN_TYPE)

        when:
        pieceReader.read(heap(slice(euro, 0, 2)))

        then:
        pieceReader.isEmpty()

        when:
        pieceReader.complete()

        then:
        drain(pieceReader) == ['\uFFFD']
    }

    void "a #charset piece is decoded at the offset of its buffer"() {
        given:
        def pieceReader = openPieceReader(MediaType.of('text/plain; charset=' + charset))
        def encoded = bytes('x' + text, Charset.forName(charset))

        when:
        pieceReader.read(ReadBufferFactory.jdkFactory.adapt(java.nio.ByteBuffer.wrap(encoded, 1, encoded.length - 1)))
        pieceReader.complete()

        then:
        drain(pieceReader) == [text]

        where:
        charset      | text
        'ISO-8859-1' | 'café'
        'US-ASCII'   | 'cafe'
    }

    void "a UTF-16 character split across pieces is decoded once its last byte arrives"() {
        given:
        def utf16 = bytes('hé', StandardCharsets.UTF_16BE)
        def pieceReader = openPieceReader(MediaType.of('text/plain; charset=UTF-16BE'))

        when:
        pieceReader.read(heap(slice(utf16, 0, 3)))
        pieceReader.read(heap(slice(utf16, 3, 4)))
        pieceReader.complete()

        then:
        drain(pieceReader) == ['h', 'é']
    }

    void "a piece that is not backed by an array is decoded and closed"() {
        given:
        def utf8 = bytes('a€')
        def piece = ReadBufferFactory.jdkFactory.adapt(java.nio.ByteBuffer.allocateDirect(utf8.length).put(utf8).flip())
        def pieceReader = openPieceReader(MediaType.TEXT_PLAIN_TYPE)

        when:
        pieceReader.read(piece)
        pieceReader.complete()

        then:
        drain(pieceReader) == ['a€']

        when:
        piece.toArray()

        then:
        thrown(IllegalStateException)
    }

    void "a piece read after the reader is closed is closed and not decoded"() {
        given:
        def piece = heap(bytes('a'))
        def pieceReader = openPieceReader(MediaType.TEXT_PLAIN_TYPE)
        pieceReader.close()

        when:
        pieceReader.read(piece)
        pieceReader.complete()

        then:
        pieceReader.poll() == null

        when:
        piece.toArray()

        then:
        thrown(IllegalStateException)
    }

    void "an empty piece decodes to no string"() {
        given:
        def pieceReader = openPieceReader(MediaType.TEXT_PLAIN_TYPE)

        when:
        pieceReader.read(heap(new byte[0]))
        pieceReader.complete()

        then:
        pieceReader.isEmpty()
        pieceReader.poll() == null
    }

    private static PieceReader<String> openPieceReader(MediaType mediaType) {
        return new StringBodyReader(new ApplicationConfiguration()).openPieceReader(Argument.STRING, mediaType, new SimpleHttpHeaders(), Long.MAX_VALUE)
    }

    private static byte[] bytes(String s, Charset charset = StandardCharsets.UTF_8) {
        return s.getBytes(charset)
    }

    private static byte[] slice(byte[] bytes, int from, int to) {
        return Arrays.copyOfRange(bytes, from, to)
    }

    private static ReadBuffer heap(byte[]... parts) {
        def out = new ByteArrayOutputStream()
        parts.each { out.write(it) }
        return ReadBufferFactory.jdkFactory.adapt(java.nio.ByteBuffer.wrap(out.toByteArray()))
    }

    private static List<String> drain(PieceReader<String> pieceReader) {
        List<String> strings = []
        String s
        while ((s = pieceReader.poll()) != null) {
            strings << s
        }
        return strings
    }
}
