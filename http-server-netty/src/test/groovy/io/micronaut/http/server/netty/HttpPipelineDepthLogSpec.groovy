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
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import reactor.core.publisher.Mono
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets
import java.time.Duration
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
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'HttpPipelineDepthLogSpec'])
        Socket socket = new Socket(server.host, server.port)

        when: "more requests than the codec accepts are sent without waiting for a response. They are short, so that a single read takes more than the limit"
        socket.outputStream.write(("GET /d HTTP/1.1\r\n\r\n" * 1000).getBytes(StandardCharsets.US_ASCII))
        socket.outputStream.flush()

        then:
        new PollingConditions(timeout: 10).eventually {
            assert appender.events.any { it.formattedMessage.contains("maxPipelineDepth exceeded") }
        }
        appender.events.findAll { it.formattedMessage.contains("maxPipelineDepth exceeded") }.every { it.level == Level.DEBUG }

        cleanup:
        socket?.close()
        server?.close()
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

    @Controller("/d")
    @Requires(property = "spec.name", value = "HttpPipelineDepthLogSpec")
    static class SlowController {
        // not the shared scheduler, whose threads outlive this test
        private final Scheduler delays = Schedulers.newSingle("pipeline-depth-delays")

        @PreDestroy
        void close() {
            delays.dispose()
        }

        @Get
        Mono<String> slow() {
            return Mono.delay(Duration.ofMillis(50), delays).map { "slow" }
        }
    }
}
