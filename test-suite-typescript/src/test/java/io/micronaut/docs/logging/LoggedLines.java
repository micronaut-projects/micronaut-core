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
package io.micronaut.docs.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

import java.util.ArrayList;
import java.util.List;

/**
 * What the logging example logged, as the logging system of the application was handed it: the logger, the level,
 * the message, the fields and the error of each line.
 */
public final class LoggedLines {

    private static final ListAppender<ILoggingEvent> LINES = new ListAppender<>();

    private LoggedLines() {
    }

    public static void listen() {
        LINES.list.clear();
        LINES.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(LINES);
    }

    public static void stop() {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(LINES);
        LINES.stop();
    }

    /**
     * @param prefix What the name of a logger starts with
     * @return The lines of those loggers since the last call, each as its logger, its level, its message, its
     *     fields if it has any, and the message of its error if it has one
     */
    public static List<String> taken(String prefix) {
        List<String> lines = new ArrayList<>();
        for (ILoggingEvent event : List.copyOf(LINES.list)) {
            if (event.getLoggerName().startsWith(prefix)) {
                StringBuilder line = new StringBuilder(event.getLoggerName()).append(' ').append(event.getLevel()).append(' ').append(event.getFormattedMessage());
                List<KeyValuePair> fields = event.getKeyValuePairs();
                if (fields != null && !fields.isEmpty()) {
                    line.append(" {");
                    for (int i = 0; i < fields.size(); i++) {
                        line.append(i == 0 ? "" : ", ").append(fields.get(i).key).append('=').append(fields.get(i).value);
                    }
                    line.append('}');
                }
                if (event.getThrowableProxy() != null) {
                    line.append(" (").append(event.getThrowableProxy().getMessage()).append(')');
                }
                lines.add(line.toString());
            }
        }
        LINES.list.clear();
        return lines;
    }
}
