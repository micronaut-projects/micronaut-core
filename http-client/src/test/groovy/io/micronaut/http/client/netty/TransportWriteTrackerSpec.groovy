package io.micronaut.http.client.netty

import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundBuffer
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.socket.ChannelOutputShutdownEvent
import io.netty.channel.socket.ChannelOutputShutdownException
import spock.lang.Specification

import java.nio.channels.ClosedChannelException
import java.nio.charset.StandardCharsets

class TransportWriteTrackerSpec extends Specification {
    def "a write is handed to the transport by the flush that follows it"() {
        given:
        def channel = new EmbeddedChannel()
        def tracker = new TransportWriteTracker()
        channel.pipeline().addFirst(TransportWriteTracker.NAME, tracker)

        when:
        long mark = tracker.mark()
        def promise = channel.newPromise()
        channel.write(Unpooled.copiedBuffer("POST / HTTP/1.1\r\n", StandardCharsets.US_ASCII), promise)

        then:
        !tracker.flushedSince(mark)
        !promise.done

        when:
        channel.flush()

        then:
        tracker.flushedSince(mark)
        promise.success
        !tracker.flushedSince(tracker.mark())

        cleanup:
        channel.finishAndReleaseAll()
    }

    def "a write rejected by a closed connection is not handed to the transport"() {
        given:
        def channel = new EmbeddedChannel()
        def tracker = new TransportWriteTracker()
        channel.pipeline().addFirst(TransportWriteTracker.NAME, tracker)
        channel.close().sync()

        when:
        long mark = tracker.mark()
        def promise = channel.newPromise()
        channel.writeAndFlush(Unpooled.copiedBuffer("POST / HTTP/1.1\r\n", StandardCharsets.US_ASCII), promise)

        then:
        promise.done
        promise.cause() instanceof ClosedChannelException
        !tracker.flushedSince(mark)
    }

    def "the failure of the last write is known when the output is shut down"() {
        given:
        def cause = new IOException("Broken pipe")
        def channel = new EmbeddedChannel() {
            @Override
            protected void doWrite(ChannelOutboundBuffer buffer) throws Exception {
                throw cause
            }
        }
        channel.config().autoClose = false
        def tracker = new TransportWriteTracker()
        def failures = []
        channel.pipeline().addFirst(TransportWriteTracker.NAME, tracker).addLast(new ChannelInboundHandlerAdapter() {
            @Override
            void userEventTriggered(ChannelHandlerContext ctx, Object event) {
                if (event instanceof ChannelOutputShutdownEvent) {
                    failures.add(tracker.lastWriteFailure())
                }
            }
        })

        expect:
        tracker.lastWriteFailure() == null

        when:
        channel.write(Unpooled.copiedBuffer("one", StandardCharsets.US_ASCII))
        channel.write(Unpooled.copiedBuffer("two", StandardCharsets.US_ASCII))
        then:
        tracker.lastWriteFailure() == null

        when:
        channel.flush()
        then:
        failures.size() == 1
        failures[0] instanceof ChannelOutputShutdownException
        failures[0].cause.is(cause)

        cleanup:
        channel.finishAndReleaseAll()
    }

    def "the tracker is found on the connection of a channel"() {
        given:
        def channel = new EmbeddedChannel()

        expect:
        TransportWriteTracker.find(channel) == null

        when:
        def tracker = new TransportWriteTracker()
        channel.pipeline().addFirst(TransportWriteTracker.NAME, tracker)

        then:
        TransportWriteTracker.find(channel).is(tracker)

        cleanup:
        channel.finishAndReleaseAll()
    }
}
