package io.micronaut.json.body;

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.buffer.netty.NettyReadBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.PieceReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.simple.SimpleHttpHeaders;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonSyntaxException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.micronaut.http.body.stream.PieceReaders;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The {@link PieceReader} of the JSON handlers: the elements of a JSON array or a JSON
 * stream, split from the pieces as they are read and decoded when they are polled, without
 * Reactive Streams.
 */
class JsonPieceReaderTest {

    private static final JsonMapper MAPPER = JsonMapper.createDefault();
    private static final Argument<Book> BOOK = Argument.of(Book.class);
    private static final NettyReadBufferFactory READ_BUFFERS = NettyReadBufferFactory.of(ByteBufAllocator.DEFAULT);

    @Test
    void theElementsOfAnArraySplitBetweenPieces() throws IOException {
        PieceReader<Book> reader = arrayReader(BOOK, 1024);

        reader.read(piece("[{\"title\":\"The St"));
        assertNull(reader.poll());
        reader.read(piece("and\"},{\"title\":\"It\"}"));
        assertEquals(new Book("The Stand"), reader.poll());
        assertEquals(new Book("It"), reader.poll());
        assertNull(reader.poll());
        reader.read(piece("]"));
        reader.complete();
        assertNull(reader.poll());
        reader.close();
    }

    @Test
    void theValuesOfAStream() throws IOException {
        PieceReader<Book> reader = new JsonStreamMessageHandler<Book>(MAPPER)
            .openPieceReader(BOOK, MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(), 1024);

        reader.read(piece("{\"title\":\"The Stand\"}\n{\"title\":"));
        assertEquals(new Book("The Stand"), reader.poll());
        assertNull(reader.poll());
        reader.read(piece("\"It\"}\n"));
        reader.complete();
        assertEquals(new Book("It"), reader.poll());
        assertNull(reader.poll());
    }

    @Test
    void aNumberAtTheEndOfAStreamIsCompletedByTheEnd() throws IOException {
        PieceReader<Integer> reader = new JsonStreamMessageHandler<Integer>(MAPPER)
            .openPieceReader(Argument.INT, MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(), 1024);

        reader.read(piece("1 2 3"));
        List<Integer> numbers = drain(reader);
        reader.complete();
        numbers.addAll(drain(reader));

        assertEquals(List.of(1, 2, 3), numbers);
    }

    @Test
    void anElementIsDecodedWhenItIsPolled() throws IOException {
        PieceReader<Book> reader = arrayReader(BOOK, 1024);

        // both elements are complete, the second does not decode as a book
        reader.read(piece("[{\"title\":\"It\"},{\"title\":[1,2]}]"));
        assertEquals(new Book("It"), reader.poll());
        // the decoding failure of the reader, as for the publisher of the elements
        assertThrows(RuntimeException.class, reader::poll);
        reader.close();
    }

    @Test
    void eachElementIsLimited() throws IOException {
        PieceReader<Map<String, Object>> reader = arrayReader(Argument.mapOf(String.class, Object.class), 10);

        reader.read(piece("[{\"a\":1},"));
        assertThrows(ContentLengthExceededException.class, () -> reader.read(piece("{\"b\":\"too large\"}]")));
        assertEquals(Map.of("a", 1), reader.poll());
        reader.close();
    }

    @Test
    void malformedInputFailsWithAJsonSyntaxException() {
        PieceReader<Book> reader = new JsonStreamMessageHandler<Book>(MAPPER)
            .openPieceReader(BOOK, MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(), 1024);

        assertThrows(JsonSyntaxException.class, () -> reader.read(piece("﻿{}")));
        reader.close();
    }

    @Test
    void closingReleasesWhatIsHeld() throws IOException {
        PieceReader<Book> reader = arrayReader(BOOK, 1024);
        ByteBuf complete = buffer("[{\"title\":\"It\"},");
        ByteBuf partial = buffer("{\"title\":\"The St");

        reader.read(READ_BUFFERS.adapt(complete));
        reader.read(READ_BUFFERS.adapt(partial));
        // an element that was not polled, and a partial one
        reader.close();
        reader.close();

        assertEquals(0, complete.refCnt());
        assertEquals(0, partial.refCnt());
        assertNull(reader.poll());
    }

    @Test
    void aStreamBoundAsAListIsReadWithoutAPublisher() {
        JsonStreamMessageHandler<List<Book>> handler = new JsonStreamMessageHandler<>(MAPPER);
        ByteBuf input = buffer("{\"title\":\"The Stand\"}\n{\"title\":\"It\"}\n");

        List<Book> books = handler.read(Argument.listOf(Book.class), MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(),
            NettyByteBufferFactory.DEFAULT.wrap(input));

        assertEquals(List.of(new Book("The Stand"), new Book("It")), books);
        assertEquals(0, input.refCnt());
    }

    @Test
    void aMalformedStreamBoundAsAListFails() {
        JsonStreamMessageHandler<List<Book>> handler = new JsonStreamMessageHandler<>(MAPPER);
        ByteBuf input = buffer("{\"title\":\"It\"}\n{\"title\"");

        assertThrows(CodecException.class, () -> handler.read(Argument.listOf(Book.class), MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(),
            NettyByteBufferFactory.DEFAULT.wrap(input)));
        // like the other readers, the input is released on success only: the caller still owns it
        assertEquals(1, input.refCnt());
        input.release();
    }

    @Test
    void anUnrequestedValueOfTheLastPieceIsNotDecodedByThePublisher() {
        AtomicReference<Subscription> subscription = new AtomicReference<>();
        List<Integer> elements = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean complete = new AtomicBoolean();
        PieceReaders.publisher(Flux.just(piece("[1,null]")), arrayReader(Argument.INT, 1024)).subscribe(new Subscriber<Integer>() {
            @Override
            public void onSubscribe(Subscription s) {
                subscription.set(s);
            }

            @Override
            public void onNext(Integer element) {
                elements.add(element);
            }

            @Override
            public void onError(Throwable t) {
                failure.set(t);
            }

            @Override
            public void onComplete() {
                complete.set(true);
            }
        });

        subscription.get().request(1);
        assertEquals(List.of(1), elements);
        // the null is not decoded before it is requested: the stream stays pending
        assertNull(failure.get());
        assertFalse(complete.get());

        subscription.get().request(1);
        // the null of an int does not decode
        assertNotNull(failure.get());
        assertFalse(complete.get());
    }

    @Test
    void aBatchIsReadWhenTheArrayLentToTheScanIsGone() throws IOException {
        PieceReader<Book> reader = arrayReader(BOOK, 1024);
        reader.read(new LentArrayReadBuffer(piece("[{\"title\":\"a\"},{\"title\":\"b\"},{\"title\":\"c\"}]")));
        reader.complete();
        assertEquals(List.of(new Book("a"), new Book("b"), new Book("c")), drain(reader));
        reader.close();
    }

    @Test
    void aBatchOfAStreamIsReadWhenTheArrayLentToTheScanIsGone() throws IOException {
        PieceReader<Book> reader = new JsonStreamMessageHandler<Book>(MAPPER)
            .openPieceReader(BOOK, MediaType.APPLICATION_JSON_STREAM_TYPE, new SimpleHttpHeaders(), 1024);
        reader.read(new LentArrayReadBuffer(piece("{\"title\":\"a\"} {\"title\":\"b\"}\n{\"title\":\"c\"}")));
        reader.complete();
        assertEquals(List.of(new Book("a"), new Book("b"), new Book("c")), drain(reader));
        reader.close();
    }

    @Test
    void aMalformedNumberThatEndsAnArrayFailsInABatchAsOnItsOwn() {
        // the number is the last element of the batch in the first two, and alone in the last
        for (List<String> pieces : List.of(List.of("[1,2x]"), List.of("[1,2,3x]"), List.of("[1,", "2x]"))) {
            PieceReader<Integer> reader = arrayReader(Argument.of(Integer.class), 1024);
            assertThrows(Exception.class, () -> {
                for (String text : pieces) {
                    reader.read(piece(text));
                }
                reader.complete();
                drain(reader);
            }, () -> "accepted " + pieces);
            reader.close();
        }
    }

    @Test
    void aMalformedNumberInTheMiddleOfAnArrayIsNotReturned() throws IOException {
        // in one batch, and with each element framed on its own
        for (List<String> pieces : List.of(List.of("[1,2x,3]"), List.of("[1,", "2x,", "3]"))) {
            PieceReader<Integer> reader = arrayReader(Argument.of(Integer.class), 1024);
            for (String text : pieces) {
                reader.read(piece(text));
            }
            reader.complete();
            assertEquals(1, reader.poll(), () -> "the first element of " + pieces);
            assertThrows(Exception.class, reader::poll, () -> "returned the malformed number of " + pieces);
            reader.close();
        }
    }

    @Test
    void aMalformedElementDoesNotHideTheElementBeforeIt() throws IOException {
        // in one batch, and with each element framed on its own: the parser reads on into the
        // malformed element before the one before it is returned
        for (List<String> pieces : List.of(List.of("[1,?]"), List.of("[1,", "?]"), List.of("[1,/]"), List.of("[1,", "/]"), List.of("[1,2x,", "3]"), List.of("[1, {\"a\":?}]"), List.of("[1,", "{\"a\":?}]"))) {
            PieceReader<Integer> reader = arrayReader(Argument.of(Integer.class), 1024);
            for (String text : pieces) {
                reader.read(piece(text));
            }
            reader.complete();
            assertEquals(1, reader.poll(), () -> "the first element of " + pieces);
            assertThrows(Exception.class, reader::poll, () -> "returned the malformed element of " + pieces);
            reader.close();
        }
    }

    private static <T> PieceReader<T> arrayReader(Argument<T> type, long maxElementSize) {
        return new JsonMessageHandler<T>(MAPPER).openPieceReader(type, MediaType.APPLICATION_JSON_TYPE, new SimpleHttpHeaders(), maxElementSize);
    }

    private static <T> List<T> drain(PieceReader<T> reader) throws IOException {
        List<T> elements = new ArrayList<>();
        T element;
        while ((element = reader.poll()) != null) {
            elements.add(element);
        }
        return elements;
    }

    private static ReadBuffer piece(String text) {
        return READ_BUFFERS.adapt(buffer(text));
    }

    private static ByteBuf buffer(String text) {
        return Unpooled.copiedBuffer(text, StandardCharsets.UTF_8);
    }

    record Book(String title) {
    }

    /**
     * A buffer that lends useFastHeapBuffer a copy of its bytes, which it overwrites once the
     * callback returns: useFastHeapBuffer only allows the array to be read in the callback.
     */
    private static final class LentArrayReadBuffer extends ReadBuffer {
        private final ReadBuffer delegate;

        LentArrayReadBuffer(ReadBuffer delegate) {
            this.delegate = delegate;
        }

        @Override
        public int readable() {
            return delegate.readable();
        }

        @Override
        public ReadBuffer duplicate() {
            return new LentArrayReadBuffer(delegate.duplicate());
        }

        @Override
        public ReadBuffer split(int splitPosition) {
            return delegate.split(splitPosition);
        }

        @Override
        public ReadBuffer move() {
            return new LentArrayReadBuffer(delegate.move());
        }

        @Override
        public void toArray(byte[] destination, int offset) {
            delegate.toArray(destination, offset);
        }

        @Override
        public <R> R useFastHeapBuffer(Function<java.nio.ByteBuffer, R> function) {
            byte[] lent = delegate.toArray();
            try {
                return function.apply(java.nio.ByteBuffer.wrap(lent));
            } finally {
                // whitespace, which a batch read from the array afterwards would take as no values
                Arrays.fill(lent, (byte) ' ');
            }
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        protected boolean isConsumed() {
            return false;
        }

        @Override
        protected byte[] peekArray(int n) {
            return delegate.duplicate().toArray();
        }
    }
}
