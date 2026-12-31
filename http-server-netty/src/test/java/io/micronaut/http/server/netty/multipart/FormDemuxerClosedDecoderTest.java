package io.micronaut.http.server.netty.multipart;

import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.multipart.RawFormField;
import io.micronaut.http.netty.body.NettyByteBodyFactory;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.contrib.multipart.PostBodyDecoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Input that reaches a {@link FormDemuxer} after the form has ended must be released, not given to
 * the closed decoder.
 */
class FormDemuxerClosedDecoderTest {
    private EmbeddedChannel channel;
    private TrackingAllocator alloc;
    private NettyByteBodyFactory byteBodyFactory;

    @BeforeEach
    void setup() {
        alloc = new TrackingAllocator();
        channel = new EmbeddedChannel();
        channel.config().setAllocator(alloc);
        byteBodyFactory = new NettyByteBodyFactory(channel);
    }

    private ByteBuf tracked(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
        return alloc.buffer(bytes.length).writeBytes(bytes);
    }

    /**
     * Collected input is decoded together with the piece that exceeds the undecoded limit. When
     * the collected input ends the form (the reader refuses the field it starts and cancels), the
     * piece must not be given to the closed decoder.
     */
    @Test
    void inputAfterCollectedInputEndedTheFormIsReleased() {
        int limit = 16 * 1024;
        String boundary = "b0undary";
        ByteBodyFactory.StreamingBody streamingBody = byteBodyFactory.createStreamingBody(BodySizeLimits.UNLIMITED, new MockUpstream());
        FormDemuxer demuxer = new FormDemuxer(
            PostBodyDecoder.builder().undecodedLimit(limit).forMultipartBoundary(boundary), boundary, StandardCharsets.UTF_8, channel,
            new BodySizeLimits(Long.MAX_VALUE, limit), new BodySizeLimits(Long.MAX_VALUE, limit), streamingBody.rootBody());
        List<RawFormField> refused = new ArrayList<>();
        demuxer.fields().subscribe(new Subscriber<>() {
            private Subscription subscription;

            @Override
            public void onSubscribe(Subscription s) {
                subscription = s;
                s.request(1);
            }

            @Override
            public void onNext(RawFormField f) {
                refused.add(f);
                subscription.cancel();
                f.close();
            }

            @Override
            public void onError(Throwable t) {
                // not expected
            }

            @Override
            public void onComplete() {
                // not expected
            }
        });
        channel.runPendingTasks();

        String[] pieces = {
            // no boundary yet: the decoder holds the preamble
            " ".repeat(12 * 1024),
            // collected, as it is shorter than what the decoder holds
            "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\n" + "x".repeat(2 * 1024),
            // together with the preamble and the collected input, this exceeds the undecoded limit
            "x".repeat(3 * 1024),
            "\r\n--" + boundary + "--\r\n"
        };
        for (String piece : pieces) {
            streamingBody.sharedBuffer().add(byteBodyFactory.readBufferFactory().adapt(tracked(piece)));
            channel.runPendingTasks();
        }
        streamingBody.sharedBuffer().complete();
        channel.runPendingTasks();

        assertEquals(1, refused.size(), "the field is refused as soon as it starts");
        assertEquals(0, alloc.retainedBytes(), "input that follows the end of the form is released");
    }

    private static final class MockUpstream implements BufferConsumer.Upstream {
        @Override
        public void onBytesConsumed(long bytesConsumed) {
            // demand is not needed
        }
    }
}
