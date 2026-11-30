package io.micronaut.json.body;

import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A batch of array elements is enclosed in brackets that the batch reader may read. The array of
 * a piece may only be read while it is scanned, so the batch is a copy with brackets of its own,
 * wherever it is in the piece; a piece that is copied to be scanned has its own brackets.
 */
class JsonChunkedProcessorBatchBoundsTest {

    @Test
    void aBatchBetweenTheBracketsOfThePieceIsACopy() throws IOException {
        // the piece is a slice of a larger array: the bytes around it belong to someone else
        byte[] array = "xx[{\"a\":1},{\"a\":2}]yy".getBytes(StandardCharsets.UTF_8);
        Batch batch = single(feedArray(piece(array, 2, array.length - 4)));
        assertTrue(batch.enclosed);
        assertNotSame(array, batch.bytes);
        Arrays.fill(array, (byte) ' ');
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
    }

    @Test
    void aBatchAtTheStartOfThePieceHasBracketsOfItsOwn() throws IOException {
        // the byte before the piece is a bracket, but not one of the piece
        byte[] array = "[{\"a\":1},{\"a\":2}]y".getBytes(StandardCharsets.UTF_8);
        JsonChunkedProcessor processor = arrayProcessor();
        List<Batch> batches = new ArrayList<>();
        // the array starts in an earlier piece
        processor.feed(piece("[{\"a\":0},".getBytes(StandardCharsets.UTF_8), 0, 9), ReadBuffer::close, collect(batches));
        processor.feed(piece(array, 1, array.length - 2), ReadBuffer::close, collect(batches));
        Batch batch = single(batches);
        assertTrue(batch.enclosed);
        assertNotSame(array, batch.bytes);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
    }

    @Test
    void aBatchAtTheEndOfThePieceHasBracketsOfItsOwn() throws IOException {
        // the byte after the piece is a bracket, but not one of the piece: the array ends in a
        // later piece
        byte[] array = "x[{\"a\":1},{\"a\":2}]".getBytes(StandardCharsets.UTF_8);
        Batch batch = single(feedArray(piece(array, 1, array.length - 2)));
        assertTrue(batch.enclosed);
        assertNotSame(array, batch.bytes);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
    }

    @Test
    void aCopiedPieceIsEnclosedByItsOwnBrackets() throws IOException {
        // a direct buffer is copied to be scanned: the brackets are bytes of the copy
        byte[] json = "[{\"a\":1},{\"a\":2}]".getBytes(StandardCharsets.UTF_8);
        ByteBuffer direct = ByteBuffer.allocateDirect(json.length).put(json).flip();
        Batch batch = single(feedArray(ReadBufferFactory.getJdkFactory().adapt(direct)));
        assertTrue(batch.enclosed);
        assertEquals("{\"a\":1},{\"a\":2}", batch.text());
    }

    private static Batch single(List<Batch> batches) {
        assertEquals(1, batches.size());
        return batches.get(0);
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
        return (bytes, offset, length, count, arrayElements, enclosed) -> {
            assertEquals(2, count);
            assertTrue(arrayElements);
            if (enclosed) {
                assertEquals('[', bytes[offset - 1]);
                assertEquals(']', bytes[offset + length]);
            }
            batches.add(new Batch(bytes, offset, length, enclosed));
        };
    }

    private static ReadBuffer piece(byte[] array, int offset, int length) {
        return ReadBufferFactory.getJdkFactory().adapt(ByteBuffer.wrap(array, offset, length).slice());
    }

    private record Batch(byte[] bytes, int offset, int length, boolean enclosed) {
        String text() {
            assertNotNull(bytes);
            return new String(bytes, offset, length, StandardCharsets.UTF_8);
        }
    }
}
