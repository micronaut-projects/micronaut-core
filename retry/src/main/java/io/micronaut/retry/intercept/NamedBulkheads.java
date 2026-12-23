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
import io.micronaut.core.annotation.AnnotationValue;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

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
    private static final BulkheadPlan UNREAD = new BulkheadPlan("", BulkheadPlan.NONE, 0, false);

    private final Map<String, BulkheadPermits> bulkheads = new HashMap<>();
    /**
     * The methods of the application with a bulkhead, named or not, in the order they came, and what each declares, or
     * {@link #UNREAD} where that could not be read yet: the configuration can give a method a name or a number later. A
     * named bulkhead goes with the last method that declares it, which is how one whose declaration was edited is made
     * anew in development.
     */
    private final Map<BeanExecutableMethod<Bulkhead>, BulkheadPlan> declared = new LinkedHashMap<>();
    /**
     * The methods whose plan cannot be read now, which is said once. What each declared before stands only where no
     * method that can be read declares the name.
     */
    private final Set<BeanExecutableMethod<Bulkhead>> unreadable = new HashSet<>();
    /**
     * Held while what the methods declare is read or changes, by a reload in development or with the configuration.
     */
    private final ReentrantLock lock = new ReentrantLock();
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
            lock.lock();
            try {
                put(new BeanExecutableMethod<>(beanDefinition, method));
                readAgain();
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * Records a method, except for one whose plan an expression says, which only its calls can read.
     */
    private void put(BeanExecutableMethod<Bulkhead> method) {
        AnnotationValue<Bulkhead> bulkhead = method.method().getAnnotation(Bulkhead.class);
        if (bulkhead != null && !bulkhead.hasEvaluatedExpressions()) {
            declared.put(method, UNREAD);
        }
    }

    /**
     * @return The lock held while the bulkhead of a method is chosen, named or not
     */
    ReentrantLock lock() {
        return lock;
    }

    /**
     * Follows the methods of the application: the first batch has them all, and a later one those that a
     * reload in development removed and added.
     *
     * @param change The methods that are new and those that are gone
     */
    @Override
    public void onChange(ExecutableMethodChange<Bulkhead> change) {
        lock.lock();
        try {
            Set<String> left = new HashSet<>();
            for (BeanExecutableMethod<Bulkhead> gone : change.removed()) {
                BulkheadPlan plan = declared.remove(gone);
                unreadable.remove(gone);
                if (plan != null) {
                    left.add(plan.name());
                }
            }
            for (BeanExecutableMethod<Bulkhead> method : change.added()) {
                put(method);
            }
            read(left);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads what every method declares, and has the named bulkheads be those that are declared now.
     */
    void readAgain() {
        lock.lock();
        try {
            read(Set.of());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads what every method declares: a bulkhead that no method declares any more is replaced by the one that the
     * methods of its name declare, if any. The calls that hold a place of the one that goes leave that one.
     *
     * @param gone The names that methods which are gone declared
     */
    private void read(Set<String> gone) {
        Set<String> left = new HashSet<>(gone);
        Set<BeanExecutableMethod<Bulkhead>> changed = new HashSet<>();
        for (Map.Entry<BeanExecutableMethod<Bulkhead>, BulkheadPlan> entry : declared.entrySet()) {
            BeanExecutableMethod<Bulkhead> method = entry.getKey();
            BulkheadPlan before = entry.getValue();
            boolean wasUnreadable = unreadable.contains(method);
            BulkheadPlan now = read(method, before);
            if (!now.isSameBulkhead(before)) {
                entry.setValue(now);
                left.add(before.name());
                changed.add(method);
            } else if (wasUnreadable != unreadable.contains(method)) {
                changed.add(method);
            }
        }
        if (left.isEmpty() && changed.isEmpty()) {
            return;
        }
        Set<String> dropped = new HashSet<>();
        bulkheads.values().removeIf(permits -> {
            if (isDeclared(permits, left)) {
                return false;
            }
            permits.replace();
            dropped.add(permits.name());
            return true;
        });
        declared.forEach((method, plan) -> {
            if (!plan.name().isEmpty() && !unreadable.contains(method) && (changed.contains(method) || dropped.contains(plan.name()))) {
                declare(method, plan);
            }
        });
    }

    private BulkheadPlan read(BeanExecutableMethod<Bulkhead> method, BulkheadPlan before) {
        try {
            BulkheadPlan plan = Objects.requireNonNull(
                method.method().getCachedValue(BulkheadPlan.class, m -> BulkheadPlan.of(m, conversionService)), "plan");
            unreadable.remove(method);
            return plan;
        } catch (RuntimeException e) {
            // a value that cannot be read, e.g. a placeholder without one: every call of the method fails with the same
            // message, which is said once here and names the method
            if (unreadable.add(method)) {
                String user = BulkheadPlan.user(method.method());
                String message = String.valueOf(e.getMessage());
                LOG.error("{}", message.startsWith(user) ? message : user + ": " + message);
            }
            return before;
        }
    }

    /**
     * @param permits A bulkhead
     * @param left The names that a method declared before and does not now
     * @return Whether the bulkhead stays: a method that can be read declares it or, where none declares the name, one
     * that cannot be read now did, or no method left it, as it is one that only calls declare, by an expression
     */
    private boolean isDeclared(BulkheadPermits permits, Set<String> left) {
        boolean stays = !left.contains(permits.name());
        boolean named = false;
        for (Map.Entry<BeanExecutableMethod<Bulkhead>, BulkheadPlan> entry : declared.entrySet()) {
            BulkheadPlan plan = entry.getValue();
            if (plan.name().equals(permits.name())) {
                boolean same = plan.maxConcurrent() == permits.maxConcurrent();
                if (!unreadable.contains(entry.getKey())) {
                    if (same) {
                        return true;
                    }
                    named = true;
                } else if (same) {
                    stays = true;
                }
            }
        }
        return stays && !named;
    }

    private void declare(BeanExecutableMethod<Bulkhead> method, BulkheadPlan plan) {
        String user = BulkheadPlan.user(method.method());
        BulkheadPermits permits = permits(plan.name(), plan.maxConcurrent(), user);
        if (permits.maxConcurrent() != plan.maxConcurrent()) {
            // a number that another method of the name does not declare: every call of the method fails with the same
            // message, which is said once here and names both methods
            LOG.error("{}", disagreement(permits, plan.maxConcurrent(), user));
        }
    }

    private BulkheadPermits permits(String name, int maxConcurrent, String user) {
        return bulkheads.computeIfAbsent(name, n -> new BulkheadPermits(n, maxConcurrent, user));
    }

    private static String disagreement(BulkheadPermits permits, int maxConcurrent, String user) {
        return "The bulkhead [" + permits.name() + "] runs " + permits.maxConcurrent()
            + " calls at the same time, as " + permits.user() + " declared it, and " + user + " declares "
            + maxConcurrent + ": the methods of one bulkhead declare the same number";
    }

    /**
     * The bulkhead of a name, for a method whose call chooses one, after {@link #readAgain()} under the same lock: the
     * methods do not disagree then where the configuration gave all of them another number.
     *
     * @param name The name
     * @param maxConcurrent The number the method declares
     * @param user How a message names the method
     * @return The bulkhead
     * @throws IllegalStateException where another method declares another number
     */
    BulkheadPermits join(String name, int maxConcurrent, String user) {
        lock.lock();
        try {
            BulkheadPermits permits = permits(name, maxConcurrent, user);
            if (permits.maxConcurrent() != maxConcurrent) {
                throw new IllegalStateException(disagreement(permits, maxConcurrent, user));
            }
            return permits;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Set<String> getNames() {
        lock.lock();
        try {
            readAgain();
            return Collections.unmodifiableSet(new TreeSet<>(bulkheads.keySet()));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<BulkheadSnapshot> findSnapshot(String name) {
        lock.lock();
        try {
            readAgain();
            BulkheadPermits permits = bulkheads.get(name);
            return permits == null ? Optional.empty() : Optional.of(permits.snapshot());
        } finally {
            lock.unlock();
        }
    }
}
