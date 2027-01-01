/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.annotation.processing.test

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.context.ApplicationContext
import org.slf4j.LoggerFactory
import spock.util.concurrent.PollingConditions

/**
 * A warning says what an event loop is doing that does not come back.
 */
class BlockedLoopSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Slow {
    spin(millis: number): string {
        const end = Date.now() + millis;
        while (Date.now() < end) {
            // JavaScript that does not return
        }
        return "spun";
    }

    quick(): string {
        return "quick";
    }
}
'''

    private ListAppender<ILoggingEvent> appender = new ListAppender<>()
    private Logger logger = (Logger) LoggerFactory.getLogger("io.micronaut.context.typescript.JsBlockedLoopWatch")

    void setup() {
        appender.start()
        logger.addAppender(appender)
    }

    void cleanup() {
        logger.detachAppender(appender)
    }

    private List<String> warnings() {
        return new ArrayList<>(appender.list)*.formattedMessage
    }

    void "JavaScript that holds up an event loop is warned about, with where the loop is, and so is its return"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["micronaut.typescript.blocked-loop-warning": "200ms"])
        def slow = getBean(context, "app.Slow")

        expect: "calls that return are no reason for a warning"
        slow.quick() == "quick"
        Thread.sleep(600)
        warnings() == []

        when:
        slow.spin(1500)

        then:
        new PollingConditions(timeout: 5).eventually {
            assert warnings().size() == 2
        }
        warnings()[0].contains("has not come back for")
        warnings()[0].contains("typescript-loop-")
        warnings()[0].contains("\n\tat ")
        warnings()[1].contains("is back after")

        cleanup:
        context.close()
    }

    void "a loop is watched in development by default, and nowhere else"() {
        when:
        ApplicationContext context = buildContext(SOURCE, properties)
        if (environment) {
            context.close()
            System.setProperty("micronaut.environments", environment)
            try {
                context = buildContext(SOURCE, properties)
            } finally {
                System.clearProperty("micronaut.environments")
            }
        }
        getBean(context, "app.Slow").quick()

        then:
        Thread.allStackTraces.keySet().any { it.name == "typescript-loop-watch" } == watched

        when:
        context.close()

        then: "the watch ends with the application"
        new PollingConditions(timeout: 5).eventually {
            assert !Thread.allStackTraces.keySet().any { it.name == "typescript-loop-watch" }
        }

        where:
        environment | properties                                        | watched
        null        | [:]                                               | false
        "dev"       | [:]                                               | true
        "dev"       | ["micronaut.typescript.blocked-loop-warning": "0s"] | false
    }
}
