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
package io.micronaut.retry.intercept;

import io.micronaut.context.BeanContext;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.processor.ExecutableMethodProcessor;
import io.micronaut.context.watch.BeanExecutableMethod;
import io.micronaut.context.watch.BeanWatch;
import io.micronaut.context.watch.ExecutableMethodChange;
import io.micronaut.context.watch.ExecutableMethodWatcher;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.retry.BulkheadRegistry;
import io.micronaut.retry.BulkheadSnapshot;
import io.micronaut.retry.annotation.Bulkhead;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The bulkheads that have a name, shared by the methods annotated {@code @Bulkhead(name = "...")}.
 * Every method of a name declares the same number of concurrent calls: one that disagrees with the
 * method that created the bulkhead fails, with both named.
 *
 * <p>The bulkheads are there from the start of the application, each created by the first method that
 * declares it, so that the registry names them before a call reaches them and a disagreement is reported
 * once, when the application starts, as an error in the log. As a processor of the annotation the bean is
 * created when an application that has such a method starts, and only then; the methods it takes from its
 * watch, which follows a reload in development too.</p>
 *
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Internal
@Singleton
public final class NamedBulkheads implements BulkheadRegistry, ExecutableMethodProcessor<Bulkhead>, ExecutableMethodWatcher<Bulkhead> {
    private static final Logger LOG = LoggerFactory.getLogger(NamedBulkheads.class);

    private final Map<String, BulkheadPermits> bulkheads = new ConcurrentHashMap<>();
    /**
     * The methods of the application that declare a named bulkhead, with what they declare: a bulkhead goes with the
     * last method that declares its number, which is how one whose declaration was edited is made anew in development.
     */
    private final Map<BeanExecutableMethod<Bulkhead>, BulkheadPlan> declared = new ConcurrentHashMap<>();
    private final ConversionService conversionService;
    private final @Nullable BeanWatch watch;

    /**
     * @param conversionService The conversion service
     * @param beanContext The bean context
     */
    public NamedBulkheads(ConversionService conversionService, @Nullable BeanContext beanContext) {
        this.conversionService = conversionService;
        this.watch = beanContext instanceof WatchableBeanContext watchable ? watchable.methods(Bulkhead.class).watch(this) : null;
    }

    /**
     * Stops watching the methods of the application, when the registry goes with its context.
     */
    @PreDestroy
    void close() {
        if (watch != null) {
            watch.close();
        }
    }

    @Override
    public <B> void process(BeanDefinition<B> beanDefinition, ExecutableMethod<B, ?> method) {
        if (watch == null) {
            declare(new BeanExecutableMethod<>(beanDefinition, method));
        }
    }

    /**
     * Follows the methods of the application: the first batch has them all, and a later one those that a
     * reload in development removed and added.
     *
     * @param change The methods that are new and those that are gone
     */
    @Override
    public void onChange(ExecutableMethodChange<Bulkhead> change) {
        Set<String> left = new TreeSet<>();
        for (BeanExecutableMethod<Bulkhead> gone : change.removed()) {
            BulkheadPlan plan = declared.remove(gone);
            if (plan != null) {
                left.add(plan.name());
            }
        }
        for (String name : left) {
            BulkheadPermits permits = bulkheads.get(name);
            if (permits != null && declared.values().stream().noneMatch(plan -> plan.name().equals(name) && plan.maxConcurrent() == permits.maxConcurrent())) {
                // no method declares the number of the bulkhead any more: those that are left declare it anew
                bulkheads.remove(name, permits);
                declared.forEach((method, plan) -> {
                    if (plan.name().equals(name)) {
                        declare(method, plan);
                    }
                });
            }
        }
        change.added().forEach(this::declare);
    }

    private void declare(BeanExecutableMethod<Bulkhead> method) {
        try {
            BulkheadPlan plan = BulkheadPlan.of(method.method(), conversionService);
            if (plan.maxConcurrent() != BulkheadPlan.NONE && !plan.name().isEmpty()) {
                declared.put(method, plan);
                declare(method, plan);
            }
        } catch (IllegalStateException e) {
            // a value that cannot be read: every call of the method fails with the same message, which is said once
            // here and names the method
            LOG.error("{}", e.getMessage());
        } catch (RuntimeException e) {
            // e.g. a placeholder without a value
            LOG.error("{}: {}", BulkheadPlan.user(method.method()), e.getMessage());
        }
    }

    private void declare(BeanExecutableMethod<Bulkhead> method, BulkheadPlan plan) {
        try {
            join(plan.name(), plan.maxConcurrent(), BulkheadPlan.user(method.method()));
        } catch (IllegalStateException e) {
            // a number that another method of the name does not declare: every call of the method fails with the same
            // message, which is said once here and names both methods
            LOG.error("{}", e.getMessage());
        }
    }

    BulkheadPermits join(String name, int maxConcurrent, String user) {
        BulkheadPermits permits = bulkheads.computeIfAbsent(name, n -> new BulkheadPermits(n, maxConcurrent, user));
        if (permits.maxConcurrent() != maxConcurrent) {
            throw new IllegalStateException("The bulkhead [" + name + "] runs " + permits.maxConcurrent()
                + " calls at the same time, as " + permits.user() + " declared it, and " + user + " declares "
                + maxConcurrent + ": the methods of one bulkhead declare the same number");
        }
        return permits;
    }

    @Override
    public Set<String> getNames() {
        return Collections.unmodifiableSet(new TreeSet<>(bulkheads.keySet()));
    }

    @Override
    public Optional<BulkheadSnapshot> findSnapshot(String name) {
        BulkheadPermits permits = bulkheads.get(name);
        return permits == null ? Optional.empty() : Optional.of(permits.snapshot());
    }
}
