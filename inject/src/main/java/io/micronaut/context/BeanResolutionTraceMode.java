/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.context;

import io.micronaut.context.env.CachedEnvironment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.Set;

/**
 * Allows enabling more verbose debugging on bean resolution.
 */
public enum BeanResolutionTraceMode {
    /**
     * No debug enabled (the default).
     */
    NONE,

    /**
     * When log mode is enabled output will be
     * written to a logger named {@code io.micronaut.context.resolution} at DEBUG level.
     */
    LOG,

    /**
     * With standard out debug output will be written to {@link System#out} avoiding any log formatting.
     */
    STANDARD_OUT;

    static final Logger LOGGER = LoggerFactory.getLogger("io.micronaut.inject");
    private static final String MODE_SYS_PROP = "micronaut.inject.trace.mode";
    private static final String MODE_ENV_VAR = "MICRONAUT_INJECT_TRACE_MODE";
    private static final String CLASSES_SYS_PROP = "micronaut.inject.trace";
    private static final String CLASSES_ENV_VAR = "MICRONAUT_INJECT_TRACE";
    private static final String TRACERS_SYS_PROP = "micronaut.inject.trace.tracers";
    private static final String TRACERS_ENV_VAR = "MICRONAUT_INJECT_TRACE_TRACERS";

    @SuppressWarnings("java:S3077") // the tracer is created once: volatile only publishes it
    private volatile @Nullable BeanResolutionTracer resolutionTracer;

    /**
     * Obtain the tracer for the mode.
     * @return The tracer.
     */
    Optional<BeanResolutionTracer> getTracer() {
        if (this == NONE) {
            return Optional.empty();
        }
        BeanResolutionTracer tracer = resolutionTracer;
        if (tracer == null) {
            tracer = this == LOG
                ? new ConsoleBeanResolutionTracer.LoggingBeanResolutionTracer()
                : new ConsoleBeanResolutionTracer.SystemOutBeanResolutionTracer();
            resolutionTracer = tracer;
        }
        return Optional.of(tracer);
    }

    /**
     * Obtains the default mode.
     *
     * @return The default mode
     */
    @Internal
    static BeanResolutionTraceMode getDefaultMode(Set<String> traceClasses) {
        String mode = Optional
            .ofNullable(CachedEnvironment.getProperty(MODE_SYS_PROP))
            .orElseGet(() -> CachedEnvironment.getenv(MODE_ENV_VAR));
        if (mode != null) {
            String name = NameUtils.environmentName(mode);
            for (BeanResolutionTraceMode traceMode : values()) {
                if (traceMode.name().equals(name)) {
                    return traceMode;
                }
            }
            throw new IllegalArgumentException("No enum constant " + BeanResolutionTraceMode.class.getName() + "." + name);
        }
        if (traceClasses.isEmpty()) {
            return LOGGER.isTraceEnabled() ? BeanResolutionTraceMode.LOG : BeanResolutionTraceMode.NONE;
        } else {
            return LOGGER.isTraceEnabled() ? BeanResolutionTraceMode.LOG : BeanResolutionTraceMode.STANDARD_OUT;
        }
    }

    /**
     * The default set of classes to trace.
     * @return The class names
     */
    @Internal
    static Set<String> getDefaultTraceClasses() {
        String classes = Optional
            .ofNullable(System.getProperty(CLASSES_SYS_PROP))
            .orElseGet(() -> System.getenv(CLASSES_ENV_VAR));
        if (classes != null) {
            return Set.of(classes.split(","));
        }
        return Set.of();
    }

    /**
     * Whether the tracers discovered with {@link java.util.ServiceLoader} are enabled by default, which the system
     * property {@code micronaut.inject.trace.tracers} or the environment variable
     * {@code MICRONAUT_INJECT_TRACE_TRACERS} set to {@code true} does.
     *
     * @return Whether discovery is enabled
     */
    static boolean isTracerDiscoveryEnabledByDefault() {
        String enabled = Optional
            .ofNullable(CachedEnvironment.getProperty(TRACERS_SYS_PROP))
            .orElseGet(() -> CachedEnvironment.getenv(TRACERS_ENV_VAR));
        return Boolean.parseBoolean(enabled);
    }
}
