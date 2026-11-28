package io.micronaut.json.body;

import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The batch reader may read the bytes on either side of a batch of array elements to find the
 * brackets of the array. A batch is only handed over in the bytes of a piece when those bytes are
 * in the piece, else they would be bytes of other buffers.
 */
class JsonChunkedProcessorBatchBoundsTest {

    @Test
    void aBatchInsideThePieceIsReadInPlace() throws IOException {
        // the piece is a slice of a larger array: the bytes around it belong to someone else
        byte[] array = "xx[{\"a\":1},{\"a\":2}]yy".getBytes(StandardCharsets.UTF_8);
        int pieceStart = 2;
        int pieceLength = array.length - 4;
        List<Batch> batches = feedArray(piece(array, pieceStart, pieceLength));
        assertEquals(1, batches.size());
        Batch batch = batches.get(0);
        assertSame(array, batch.bytes);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
        assertNotNull(batch.owner, "the batch holds its region of the piece");
        batch.owner.close();
    }

    @Test
    void aBatchAtTheStartOfThePieceIsACopy() throws IOException {
        byte[] array = "x{\"a\":1},{\"a\":2}]y".getBytes(StandardCharsets.UTF_8);
        JsonChunkedProcessor processor = arrayProcessor();
        List<Batch> batches = new ArrayList<>();
        // the array starts in an earlier piece
        processor.feed(piece("[{\"a\":0},".getBytes(StandardCharsets.UTF_8), 0, 9), ReadBuffer::close, collect(batches));
        processor.feed(piece(array, 1, array.length - 2), ReadBuffer::close, collect(batches));
        assertEquals(1, batches.size());
        Batch batch = batches.get(0);
        assertNotSame(array, batch.bytes);
        assertEquals(0, batch.offset);
        assertEquals(batch.bytes.length, batch.length);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
        assertNull(batch.owner);
    }

    @Test
    void aBatchAtTheEndOfThePieceIsACopy() throws IOException {
        // the array ends in a later piece
        byte[] array = "x[{\"a\":1},{\"a\":2}y".getBytes(StandardCharsets.UTF_8);
        List<Batch> batches = feedArray(piece(array, 1, array.length - 2));
        assertEquals(1, batches.size());
        Batch batch = batches.get(0);
        assertNotSame(array, batch.bytes);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
        assertNull(batch.owner);
    }

    private static JsonChunkedProcessor arrayProcessor() {
        JsonChunkedProcessor processor = new JsonChunkedProcessor();
        processor.counter.unwrapTopLevelArray();
        return processor;
    }

    private static List<Batch> feedArray(ReadBuffer piece) throws IOException {
        List<Batch> batches = new ArrayList<>();
        arrayProcessor().feed(piece, ReadBuffer::close, collect(batches));
        return batches;
    }

    private static JsonChunkedProcessor.BatchConsumer collect(List<Batch> batches) {
        return (bytes, offset, length, count, arrayElements, owner) -> {
            assertEquals(2, count);
            assertEquals(true, arrayElements);
            batches.add(new Batch(bytes, offset, length, owner));
        };
    }

    private static ReadBuffer piece(byte[] array, int offset, int length) {
        return ReadBufferFactory.getJdkFactory().adapt(ByteBuffer.wrap(array, offset, length).slice());
    }

    private record Batch(byte[] bytes, int offset, int length, ReadBuffer owner) {
        String text() {
            return new String(bytes, offset, length, StandardCharsets.UTF_8);
        }
    }
}
