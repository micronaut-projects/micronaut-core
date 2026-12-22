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
package io.micronaut.context.python;

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.executor.ExecutorConfiguration;
import jakarta.inject.Named;

import java.util.Optional;
import java.util.concurrent.ExecutorService;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;

/**
 * Fails the startup of an application whose {@code io} executor runs its tasks on virtual threads.
 * Python routes, and the pooled calls that start on a virtual thread, run on the {@code io} executor; a
 * GraalPy context entered on virtual threads pins their carriers and requests hang instead of failing.
 * The {@code blocking} executor may use virtual threads: a Python call started there moves to {@code io}.
 * <p>
 * The check runs once the primary GraalPy context is a bean, right after it among the eager beans: an
 * {@code io} executor that replaces the default one may inject that context, and resolving the executor
 * while the context is being created would request the context again.
 *
 * @author Graeme Rocher
 * @since 5.3.0
 */
@Context
@Internal
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
final class PythonIoExecutorCheck {

    /**
     * @param beanContext The bean context, which resolves the {@code io} executor and its configuration
     * @param python      The primary GraalPy context, which must exist before the executor is resolved
     */
    PythonIoExecutorCheck(BeanContext beanContext, @Named(PYTHON) org.graalvm.polyglot.Context python) {
        Optional<ExecutorService> io = beanContext.findBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.IO));
        if (io.isPresent()) {
            Optional<ExecutorConfiguration> configuration = beanContext.findBean(ExecutorConfiguration.class, Qualifiers.byName(TaskExecutors.IO));
            GraalPyContextFactory.checkIoExecutorUsesPlatformThreads(io.get(), configuration.orElse(null));
        }
    }
}
