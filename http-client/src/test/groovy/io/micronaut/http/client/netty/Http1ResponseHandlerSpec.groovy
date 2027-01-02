package io.micronaut.http.client.netty

import io.micronaut.buffer.netty.NettyReadBufferFactory
import io.micronaut.core.io.buffer.ReadBuffer
import io.micronaut.http.body.AvailableByteBody
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.body.InternalByteBody
import io.micronaut.http.body.stream.BodySizeLimits
import io.micronaut.http.body.stream.BufferConsumer
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.http.client.exceptions.UnprocessedRequestException
import io.micronaut.http.netty.body.StreamingNettyByteBody
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.DefaultEventLoopGroup
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.local.LocalChannel
import io.netty.channel.socket.ChannelOutputShutdownException
import io.netty.handler.codec.DecoderResult
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.EmptyHttpHeaders
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class Http1ResponseHandlerSpec extends Specification {
    def simple() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        def listener = new SimpleListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(
                response,
                new DefaultHttpContent(Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8)),
                LastHttpContent.EMPTY_LAST_CONTENT
        )

        then:
        listener.response == response
        listener.body instanceof AvailableByteBody
        listener.body.toString(StandardCharsets.UTF_8) == "foo"

        cleanup:
        listener.body.close()
        channel.checkException()
    }

    def "multiple buffered"() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        def listener = new SimpleListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(
                response,
                new DefaultHttpContent(Unpooled.copiedBuffer("f", StandardCharsets.UTF_8)),
                new DefaultHttpContent(Unpooled.copiedBuffer("o", StandardCharsets.UTF_8)),
                new DefaultHttpContent(Unpooled.copiedBuffer("o", StandardCharsets.UTF_8)),
                LastHttpContent.EMPTY_LAST_CONTENT
        )

        then:
        listener.response == response
        listener.body instanceof AvailableByteBody
        listener.body.toString(StandardCharsets.UTF_8) == "foo"

        cleanup:
        listener.body.close()
        channel.checkException()
    }

    def "single message"() {
        given:
        def response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1,
                HttpResponseStatus.OK,
                Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8),
                new DefaultHttpHeaders().add(HttpHeaderNames.CONTENT_LENGTH, 3),
                EmptyHttpHeaders.INSTANCE
        )
        def listener = new SimpleListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(response)

        then:
        listener.response == response
        listener.body instanceof AvailableByteBody
        listener.body.toString(StandardCharsets.UTF_8) == "foo"

        cleanup:
        listener.body.close()
        channel.checkException()
    }

    def empty() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 0))
        def listener = new SimpleListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(
                response,
                LastHttpContent.EMPTY_LAST_CONTENT
        )

        then:
        listener.response == response
        listener.body instanceof AvailableByteBody
        listener.body.toByteArray().length == 0

        cleanup:
        listener.body.close()
    }

    def "continue"() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        boolean continueReceived = false
        def listener = new SimpleListener() {
            @Override
            void continueReceived(ChannelHandlerContext ctx) {
                continueReceived = true
            }
        }
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(
                new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE),
                LastHttpContent.EMPTY_LAST_CONTENT,
                response,
                new DefaultHttpContent(Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8)),
                LastHttpContent.EMPTY_LAST_CONTENT
        )

        then:
        continueReceived
        listener.response == response
        listener.body instanceof AvailableByteBody
        listener.body.toString(StandardCharsets.UTF_8) == "foo"

        cleanup:
        listener.body.close()
        channel.checkException()
    }

    def "simple streaming"() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        def listener = new SimpleListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(
                response,
                new DefaultHttpContent(Unpooled.copiedBuffer("f", StandardCharsets.UTF_8))
        )
        then:
        listener.response == response
        listener.body.expectedLength().getAsLong() == 3

        when:
        def buffered = InternalByteBody.bufferFlow(listener.body)
        then:
        buffered.tryComplete() == null

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("oo", StandardCharsets.UTF_8)))
        then:
        buffered.tryComplete() == null

        when:
        channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT)
        then:
        buffered.tryCompleteValue().toString(StandardCharsets.UTF_8) == "foo"

        cleanup:
        channel.checkException()
    }

    def "backpressure"() {
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        def listener = new SimpleListener()
        def counter = new ReadCounter()
        def channel = new EmbeddedChannel(counter, new Http1ResponseHandler(listener))

        expect:
        counter.reads == 1

        when:
        channel.writeInbound(response)
        then:
        listener.response == response
        counter.reads == 1

        when:
        def completed = false
        def buffer = Unpooled.compositeBuffer()
        def upstream = ((StreamingNettyByteBody) listener.body).primary(new BufferConsumer(){
            @Override
            void add(ReadBuffer buf) {
                buffer.addComponent(true, NettyReadBufferFactory.toByteBuf(buf))
            }

            @Override
            void complete() {
                completed = true
            }

            @Override
            void error(Throwable e) {
                throw e
            }
        })
        then:
        buffer.toString(StandardCharsets.UTF_8) == ""
        counter.reads == 1

        when:
        upstream.start()
        then:
        counter.reads == 2

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("fo", StandardCharsets.UTF_8)))
        then:
        buffer.toString(StandardCharsets.UTF_8) == "fo"
        counter.reads == 2

        when:
        upstream.onBytesConsumed(1)
        then:
        counter.reads == 2

        when:
        upstream.onBytesConsumed(1)
        then:
        counter.reads == 3

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("o", StandardCharsets.UTF_8)))
        then:
        buffer.toString(StandardCharsets.UTF_8) == "foo"
        counter.reads == 3

        when:
        channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT)
        then:
        completed
        // the response is done, the idle handler does not request more data
        counter.reads == 3

        cleanup:
        channel.checkException()
    }

    def "a read requested by the consumer is flushed"() {
        // On an HTTP/2 stream channel read() writes the window update for the data read so far,
        // and only flushes it when no read is pending already
        given:
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 4))
        def listener = new SimpleListener()
        def recorder = new ReadFlushRecorder()
        def channel = new EmbeddedChannel(recorder, new Http1ResponseHandler(listener))
        channel.writeInbound(response)
        def buffer = Unpooled.compositeBuffer()
        def upstream = ((StreamingNettyByteBody) listener.body).primary(new BufferConsumer() {
            @Override
            void add(ReadBuffer buf) {
                buffer.addComponent(true, NettyReadBufferFactory.toByteBuf(buf))
            }

            @Override
            void complete() {
                // the test checks the received bytes, not the completion
            }

            @Override
            void error(Throwable e) {
                throw e
            }
        })

        when:
        recorder.ops.clear()
        upstream.start()
        then:
        recorder.ops == ["read", "flush"]

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("fo", StandardCharsets.UTF_8)))
        recorder.ops.clear()
        upstream.onBytesConsumed(2)
        then:
        recorder.ops == ["read", "flush"]

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("o", StandardCharsets.UTF_8)))
        recorder.ops.clear()
        upstream.disregardBackpressure()
        then:
        recorder.ops == ["read", "flush"]

        when:
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("o", StandardCharsets.UTF_8)), LastHttpContent.EMPTY_LAST_CONTENT)
        then:
        buffer.toString(StandardCharsets.UTF_8) == "fooo"

        cleanup:
        buffer.release()
        channel.checkException()
    }

    def "decode error"() {
        given:
        def exc = new Exception("test")
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
        response.setDecoderResult(DecoderResult.failure(exc))
        Throwable seen = null
        def listener = new SimpleListener() {
            @Override
            void fail(ChannelHandlerContext ctx, Throwable t) {
                seen = t
            }
        }
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.writeInbound(response)

        then:
        seen == exc

        cleanup:
        channel.checkException()
    }

    def "sequential requests on one handler"() {
        given:
        def tail = new TailRecorder()
        def handler = new Http1ResponseHandler()
        def channel = new EmbeddedChannel(handler, tail)

        expect:
        handler.idle

        when:
        // without a request, messages pass through like there was no handler
        def stray = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
        channel.writeInbound(stray)
        then:
        tail.messages == [stray]
        handler.idle

        when:
        def listener1 = new SimpleListener()
        def response1 = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 3))
        handler.startRequest(listener1)
        then:
        !handler.idle

        when:
        channel.writeInbound(
                response1,
                new DefaultHttpContent(Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8)),
                LastHttpContent.EMPTY_LAST_CONTENT
        )
        then:
        listener1.response == response1
        listener1.body.toString(StandardCharsets.UTF_8) == "foo"
        listener1.finished
        handler.idle
        tail.messages == [stray]

        when:
        def listener2 = new SimpleListener()
        def response2 = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1,
                HttpResponseStatus.OK,
                Unpooled.copiedBuffer("bar", StandardCharsets.UTF_8),
                new DefaultHttpHeaders().add(HttpHeaderNames.CONTENT_LENGTH, 3),
                EmptyHttpHeaders.INSTANCE
        )
        handler.startRequest(listener2)
        channel.writeInbound(response2)
        then:
        listener2.response == response2
        listener2.body.toString(StandardCharsets.UTF_8) == "bar"
        listener2.finished
        handler.idle
        tail.messages == [stray]

        when:
        handler.startRequest(new SimpleListener())
        handler.startRequest(new SimpleListener())
        then:
        // a second request cannot start while the first is in progress
        thrown(IllegalStateException)

        cleanup:
        listener1.body.close()
        listener2.body.close()
    }

    def "failure before the response resets the handler"() {
        given:
        def handler = new Http1ResponseHandler()
        def channel = new EmbeddedChannel(handler)
        Throwable seen = null
        def listener = new SimpleListener() {
            @Override
            void fail(ChannelHandlerContext ctx, Throwable t) {
                seen = t
            }
        }
        handler.startRequest(listener)

        when:
        def exc = new Exception("test")
        channel.pipeline().fireExceptionCaught(exc)
        then:
        seen == exc
        listener.finished
        handler.idle
        channel.checkException()
    }

    def "writability changes are forwarded to the listener of the request in progress"() {
        given:
        def tail = new TailRecorder()
        def handler = new Http1ResponseHandler()
        def channel = new EmbeddedChannel(handler, tail)
        int writabilityChanges = 0
        def listener = new SimpleListener() {
            @Override
            void writabilityChanged(ChannelHandlerContext ctx) {
                writabilityChanges++
            }
        }

        when: "no request is in progress"
        channel.pipeline().fireChannelWritabilityChanged()
        then: "the event only passes through"
        writabilityChanges == 0
        tail.writabilityChanges == 1

        when: "a request is in progress"
        handler.startRequest(listener)
        channel.pipeline().fireChannelWritabilityChanged()
        then: "the listener is notified, and the event passes through"
        writabilityChanges == 1
        tail.writabilityChanges == 2

        when: "the request is done"
        channel.writeInbound(new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1,
                HttpResponseStatus.OK,
                Unpooled.EMPTY_BUFFER,
                new DefaultHttpHeaders().add(HttpHeaderNames.CONTENT_LENGTH, 0),
                EmptyHttpHeaders.INSTANCE
        ))
        channel.pipeline().fireChannelWritabilityChanged()
        then: "the listener of the finished request is not notified anymore"
        listener.finished
        handler.idle
        writabilityChanges == 1
        tail.writabilityChanges == 3

        when: "a listener that does not care about writability is in progress"
        def plainListener = new SimpleListener()
        handler.startRequest(plainListener)
        channel.pipeline().fireChannelWritabilityChanged()
        then:
        tail.writabilityChanges == 4
        !handler.idle

        cleanup:
        listener.body?.close()
        channel.checkException()
    }

    def "a request cannot start off the event loop or without a channel"() {
        given:
        def group = new DefaultEventLoopGroup(1)
        def channel = new LocalChannel()
        group.register(channel).sync()
        def handler = new Http1ResponseHandler()

        when: "the handler is not in a pipeline"
        handler.startRequest(new SimpleListener())
        then:
        def notAdded = thrown(IllegalStateException)
        notAdded.message == "Not added to a channel"

        when: "the request is started from another thread than the event loop of the channel"
        channel.eventLoop().submit { channel.pipeline().addLast(handler) }.sync()
        handler.startRequest(new SimpleListener())
        then:
        def offLoop = thrown(IllegalStateException)
        offLoop.message == "Not on event loop"
        handler.idle

        when: "the request is started on the event loop"
        channel.eventLoop().submit { handler.startRequest(new SimpleListener()) }.sync()
        then:
        !handler.idle

        cleanup:
        channel.close().sync()
        group.shutdownGracefully().sync()
    }

    def "after a failed write the response is still read"() {
        given:
        def listener = new WriteFailureListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when: "the write of the head and that of the body fail"
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe")))
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe")))
        then: "the exchange stops writing, and goes on"
        listener.outputShutdowns == 1
        listener.failure == null
        !listener.finished

        when:
        channel.writeInbound(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE))
        channel.advanceTimeBy(1, TimeUnit.MINUTES)
        channel.runScheduledPendingTasks()
        then:
        listener.response.status() == HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE
        listener.failure == null
        listener.finished

        cleanup:
        listener.body?.close()
        channel.checkException()
    }

    def "the response fails with the failure of the write if there is none (#end, interim response: #interim)"() {
        given:
        def writeFailure = new IOException("Broken pipe")
        def listener = new WriteFailureListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))
        if (interim) {
            channel.writeInbound(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.EARLY_HINTS))
        }

        when:
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", writeFailure))
        then:
        listener.failure == null

        when:
        if (end == 'close') {
            channel.close()
        } else if (end == 'reset') {
            channel.pipeline().fireExceptionCaught(new IOException("Connection reset by peer"))
        } else {
            channel.advanceTimeBy(1, TimeUnit.MINUTES)
            channel.runScheduledPendingTasks()
        }
        then:
        listener.failure.is(writeFailure)
        listener.finished

        cleanup:
        channel.checkException()

        where:
        [end, interim] << [['close', 'reset', 'time limit'], [false, true]].combinations()
    }

    def "a request that was not written at all fails as unprocessed after a failed write"() {
        given:
        def listener = new WriteFailureListener()
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))
        def unprocessed = new UnprocessedRequestException(UnprocessedRequestException.Reason.CLOSED_BEFORE_WRITE, "not written", null)

        when:
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe")))
        channel.pipeline().fireExceptionCaught(unprocessed)
        then:
        listener.failure.is(unprocessed)
        listener.finished

        cleanup:
        channel.checkException()
    }

    def "a failed write fails the response at once if the listener does not wait for it"() {
        given:
        def failure = new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe"))
        def listener = new WriteFailureListener(waitForResponse: false)
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))

        when:
        channel.pipeline().fireExceptionCaught(failure)
        then:
        listener.failure.is(failure)
        listener.finished

        cleanup:
        channel.checkException()
    }

    def "after a failed write the response body is read without waiting for its consumer"() {
        given:
        def listener = new WriteFailureListener()
        def reads = new ReadCounter()
        def channel = new EmbeddedChannel(reads, new Http1ResponseHandler(listener))
        def writeFailure = new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe"))
        def response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 6))

        when: "the write fails before or after the body started"
        if (before) {
            channel.pipeline().fireExceptionCaught(writeFailure)
        }
        channel.writeInbound(response, new DefaultHttpContent(Unpooled.copiedBuffer("foo", StandardCharsets.UTF_8)))
        def readsBefore = reads.reads
        if (!before) {
            channel.pipeline().fireExceptionCaught(writeFailure)
        }
        then:
        listener.body instanceof StreamingNettyByteBody
        before || reads.reads > readsBefore

        when: "nobody consumes the body"
        readsBefore = reads.reads
        channel.writeInbound(new DefaultHttpContent(Unpooled.copiedBuffer("b", StandardCharsets.UTF_8)))
        then: "the next piece is asked for"
        reads.reads > readsBefore

        when:
        channel.writeInbound(new DefaultLastHttpContent(Unpooled.copiedBuffer("ar", StandardCharsets.UTF_8)))
        then:
        listener.finished
        InternalByteBody.bufferFlow(listener.body).tryCompleteValue().toString(StandardCharsets.UTF_8) == "foobar"

        cleanup:
        channel.checkException()

        where:
        before << [true, false]
    }

    def "after a failed write the response body is only read ahead if it is known to fit the buffer (#length of #limit bytes)"() {
        given:
        def listener = new WriteFailureListener(limits: new BodySizeLimits(Long.MAX_VALUE, limit))
        def reads = new ReadCounter()
        def channel = new EmbeddedChannel(reads, new Http1ResponseHandler(listener))
        def headers = new DefaultHttpHeaders()
        if (length == null) {
            headers.add(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED)
        } else {
            headers.add(HttpHeaderNames.CONTENT_LENGTH, length)
        }
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe")))
        int readsBefore = reads.reads
        channel.writeInbound(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, headers))
        // the headers are those of the response that the consumer got
        listener.response.headers().set(HttpHeaderNames.CONTENT_LENGTH, readAhead ? limit + 1 : 1)

        when: "nobody consumes the body"
        channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(new byte[192 * 1024])))
        then:
        reads.reads - readsBefore == (readAhead ? 2 : 0)

        when: "the consumer takes everything and asks for more"
        def upstream = ((StreamingNettyByteBody) listener.body).primary(new BufferConsumer() {
            @Override
            void add(ReadBuffer buf) {
                buf.close()
            }

            @Override
            void complete() {
            }

            @Override
            void error(Throwable e) {
                throw e
            }
        })
        readsBefore = reads.reads
        upstream.start()
        upstream.onBytesConsumed(192 * 1024)
        then: "a read that is requested already is not requested again"
        reads.reads - readsBefore == (readAhead ? 0 : 1)

        cleanup:
        channel.checkException()

        where:
        length         | limit      || readAhead
        512 * 1024     | 512 * 1024 || true
        512 * 1024 + 1 | 512 * 1024 || false
        null           | 512 * 1024 || false
        'many'         | 512 * 1024 || false
    }

    def "after a failed write a consumer that takes a little at a time is not timed out"() {
        given:
        def listener = new WriteFailureListener(limits: new BodySizeLimits(Long.MAX_VALUE, 100))
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))
        channel.pipeline().fireExceptionCaught(new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe")))
        channel.writeInbound(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 1000)))
        def failure = null
        def upstream = ((StreamingNettyByteBody) listener.body).primary(new BufferConsumer() {
            @Override
            void add(ReadBuffer buf) {
                buf.close()
            }

            @Override
            void complete() {
            }

            @Override
            void error(Throwable e) {
                failure = e
            }
        })
        channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(new byte[100])))

        when: "it takes less than what would make the client read more"
        for (int i = 0; i < 30; i++) {
            channel.advanceTimeBy(1, TimeUnit.SECONDS)
            channel.runScheduledPendingTasks()
            upstream.onBytesConsumed(1)
        }
        then:
        failure == null
        !listener.finished

        when: "it stops"
        channel.advanceTimeBy(11, TimeUnit.SECONDS)
        channel.runScheduledPendingTasks()
        then:
        failure.is(ReadTimeoutException.BODY_TIMEOUT_EXCEPTION)
        listener.finished

        cleanup:
        channel.checkException()
    }

    def "after a failed write the consumer cannot pause the reads forever (write fails first: #before)"() {
        given:
        def piece = new byte[64 * 1024]
        def listener = new WriteFailureListener(limits: new BodySizeLimits(Long.MAX_VALUE, 2 * piece.length))
        def channel = new EmbeddedChannel(new Http1ResponseHandler(listener))
        def writeFailure = new ChannelOutputShutdownException("shutdown", new IOException("Broken pipe"))
        if (before) {
            channel.pipeline().fireExceptionCaught(writeFailure)
        }
        channel.writeInbound(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, new DefaultHttpHeaders()
                .add(HttpHeaderNames.CONTENT_LENGTH, 10 * piece.length)))
        def failure = null
        def upstream = ((StreamingNettyByteBody) listener.body).primary(new BufferConsumer() {
            @Override
            void add(ReadBuffer buf) {
                buf.close()
            }

            @Override
            void complete() {
            }

            @Override
            void error(Throwable e) {
                failure = e
            }
        })
        channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(piece)))
        if (!before) {
            channel.pipeline().fireExceptionCaught(writeFailure)
        }

        when: "the consumer asks for more in time, and pauses again"
        channel.advanceTimeBy(9, TimeUnit.SECONDS)
        channel.runScheduledPendingTasks()
        upstream.onBytesConsumed(piece.length + 1)
        channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(piece)))
        channel.advanceTimeBy(9, TimeUnit.SECONDS)
        channel.runScheduledPendingTasks()
        then:
        failure == null
        !listener.finished

        when:
        channel.advanceTimeBy(2, TimeUnit.SECONDS)
        channel.runScheduledPendingTasks()
        then:
        failure.is(ReadTimeoutException.BODY_TIMEOUT_EXCEPTION)
        listener.finished

        cleanup:
        channel.checkException()

        where:
        before << [true, false]
    }

    private static final class TailRecorder extends ChannelInboundHandlerAdapter {
        final List<Object> messages = []
        int writabilityChanges = 0

        @Override
        void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            messages.add(msg)
        }

        @Override
        void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
            writabilityChanges++
        }
    }

    private static final class ReadCounter extends ChannelOutboundHandlerAdapter {
        int reads = 0

        @Override
        void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            ctx.channel().config().autoRead = false
        }

        @Override
        void read(ChannelHandlerContext ctx) throws Exception {
            reads++
            super.read(ctx)
        }
    }

    private static final class ReadFlushRecorder extends ChannelOutboundHandlerAdapter {
        final List<String> ops = []

        @Override
        void handlerAdded(ChannelHandlerContext ctx) throws Exception {
            ctx.channel().config().autoRead = false
        }

        @Override
        void read(ChannelHandlerContext ctx) throws Exception {
            ops.add("read")
            super.read(ctx)
        }

        @Override
        void flush(ChannelHandlerContext ctx) throws Exception {
            ops.add("flush")
            super.flush(ctx)
        }
    }

    private static class SimpleListener implements Http1ResponseHandler.ResponseListener {
        HttpResponse response
        CloseableByteBody body
        boolean finished

        @Override
        void continueReceived(ChannelHandlerContext ctx) {
            throw new UnsupportedOperationException("Continue")
        }

        @Override
        void complete(HttpResponse response, CloseableByteBody body) {
            this.response = response
            this.body = body
        }

        @Override
        void fail(ChannelHandlerContext ctx, Throwable t) {
            ctx.fireExceptionCaught(t)
        }

        @Override
        void finish(ChannelHandlerContext ctx) {
            finished = true
        }
    }

    private static class WriteFailureListener extends SimpleListener {
        boolean waitForResponse = true
        int outputShutdowns
        Throwable failure
        BodySizeLimits limits = BodySizeLimits.UNLIMITED

        @Override
        BodySizeLimits sizeLimits() {
            return limits
        }

        @Override
        boolean outputShutdown() {
            outputShutdowns++
            return waitForResponse
        }

        @Override
        void fail(ChannelHandlerContext ctx, Throwable t) {
            failure = t
        }
    }
}
