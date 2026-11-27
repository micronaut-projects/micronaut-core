/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.logging.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.context.env.Environment;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.logging.LogLevel;
import io.micronaut.logging.LoggingSystem;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.slf4j.LoggerFactory;

/**
 * An implementation of {@link LoggingSystem} that works with logback.
 *
 * @author Matthew Moss
 * @since 1.3.0
 */
@Singleton
@Requires(classes = LoggerContext.class)
@Internal
public final class LogbackLoggingSystem implements LoggingSystem {

    private final @Nullable String logbackExternalConfigLocation;
    private final @Nullable String logbackXmlLocation;
    private final @Nullable ClassLoader developmentResources;

    /**
     * @param logbackExternalConfigLocation The location of the logback configuration file set via logback properties
     * @param logbackXmlLocation The location of the logback configuration file set via micronaut properties
     * @since 3.8.8
     */
    public LogbackLoggingSystem(
        @Nullable @Property(name = "logback.configurationFile") String logbackExternalConfigLocation,
        @Nullable @Property(name = "logger.config") String logbackXmlLocation
    ) {
        this(logbackExternalConfigLocation, logbackXmlLocation, (ClassLoader) null);
    }

    /**
     * In development mode, and in its test mode, the application's resources are on the environment's class loader
     * only, which Logback's own lookup does not search: the refresh looks the configuration up among them.
     *
     * @param logbackExternalConfigLocation The location of the logback configuration file set via logback properties
     * @param logbackXmlLocation The location of the logback configuration file set via micronaut properties
     * @param environment The environment, whose class loader holds the application's resources in development mode
     * @since 5.3.0
     */
    @Inject
    public LogbackLoggingSystem(
        @Nullable @Property(name = "logback.configurationFile") String logbackExternalConfigLocation,
        @Nullable @Property(name = "logger.config") String logbackXmlLocation,
        Environment environment
    ) {
        this(logbackExternalConfigLocation, logbackXmlLocation, applicationResources(environment));
    }

    /**
     * @param environment The environment
     * @return The class loader that holds the application's resources where Logback's own lookup does not find them:
     *     that of the environment under a development launcher, whether it runs the application or its tests
     */
    static @Nullable ClassLoader applicationResources(Environment environment) {
        return environment.isDevelopmentMode() || DevelopmentMode.isTestMode(environment) ? environment.getClassLoader() : null;
    }

    private LogbackLoggingSystem(@Nullable String logbackExternalConfigLocation,
                                 @Nullable String logbackXmlLocation,
                                 @Nullable ClassLoader developmentResources) {
        this.logbackExternalConfigLocation = logbackExternalConfigLocation;
        this.logbackXmlLocation = logbackXmlLocation;
        this.developmentResources = developmentResources;
    }

    @Override
    public void setLogLevel(String name, LogLevel level) {
        getLoggerContext().getLogger(name).setLevel(toLevel(level));
    }

    @Override
    public void refresh() {
        LoggerContext context = getLoggerContext();
        context.reset();
        LogbackUtils.configure(getClass().getClassLoader(), developmentResources, context, logbackExternalConfigLocation, logbackXmlLocation);
    }

    /**
     * @return The logback {@link LoggerContext}
     */
    private static LoggerContext getLoggerContext() {
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    /**
     * @param logLevel The micronaut {@link LogLevel} to convert
     * @return The converted logback {@link Level}
     */
    @Nullable
    private static Level toLevel(LogLevel logLevel) {
        if (logLevel == LogLevel.NOT_SPECIFIED) {
            return null;
        } else {
            return Level.valueOf(logLevel.name());
        }
    }
}
