package io.micronaut.http.server.netty

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.runtime.server.EmbeddedServer
import io.netty.buffer.Unpooled
import org.slf4j.LoggerFactory
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class HttpPipelineDepthLogSpec extends Specification {

    void "a client that pipelines too many requests is logged at debug level"() {
        given:
        def logger = (Logger) LoggerFactory.getLogger(RoutingInBoundHandler)
        def oldLevel = logger.level
        def appender = new ListAppender()
        appender.start()
        logger.level = Level.DEBUG
        logger.addAppender(appender)
        def ctx = ApplicationContext.run(['spec.name': 'HttpPipelineDepthLogSpec'])
        def channel = ((NettyHttpServer) ctx.getBean(EmbeddedServer)).buildEmbeddedChannel(false)

        when: "a single read contains more requests than the codec accepts without a response"
        channel.writeInbound(Unpooled.copiedBuffer("GET /pipeline-depth HTTP/1.1\r\n\r\n" * 200, StandardCharsets.US_ASCII))
        channel.runPendingTasks()
        def events = appender.events.findAll { it.formattedMessage.contains("maxPipelineDepth exceeded") }

        then:
        !events.isEmpty()
        events.every { it.level == Level.DEBUG }

        cleanup:
        channel?.finishAndReleaseAll()
        ctx?.close()
        logger.detachAppender(appender)
        logger.level = oldLevel
    }

    static class ListAppender extends AppenderBase<ILoggingEvent> {
        final List<ILoggingEvent> events = new CopyOnWriteArrayList<>()

        @Override
        protected void append(ILoggingEvent event) {
            events.add(event)
        }
    }

    @Controller("/pipeline-depth")
    @Requires(property = "spec.name", value = "HttpPipelineDepthLogSpec")
    static class UnansweredController {
        @Get
        Mono<String> unanswered() {
            return Mono.never()
        }
    }
}
