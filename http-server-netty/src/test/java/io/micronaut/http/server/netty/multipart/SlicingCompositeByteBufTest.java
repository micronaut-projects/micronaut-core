package io.micronaut.http.server.netty.multipart;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A large read of the composite that the multipart decoder is given is a view of the component,
 * and has the bytes that a copy has.
 */
class SlicingCompositeByteBufTest {

    @Test
    void aSliceOfAComponentThatStartsInsideItsBufferHasTheBytesOfTheComponent() {
        byte[] data = new byte[4096];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        // the rest of a piece that a split took the start of
        ByteBuf piece = Unpooled.wrappedBuffer(data);
        piece.readRetainedSlice(100).release();
        FormDemuxer.SlicingCompositeByteBuf composite = new FormDemuxer.SlicingCompositeByteBuf(ByteBufAllocator.DEFAULT, false, 16);
        composite.addComponent(true, piece);
        composite.skipBytes(10);
        ByteBuf expected = composite.copy(composite.readerIndex(), 2000);
        ByteBuf slice = composite.readBytes(2000);
        try {
            assertTrue(ByteBufUtil.equals(expected, slice), "the slice has other bytes than the composite");
            assertEquals(10 + 2000, composite.readerIndex());
        } finally {
            expected.release();
            slice.release();
            composite.release();
        }
        assertEquals(0, piece.refCnt());
    }
}
