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
import io.micronaut.core.annotation.AnnotationUtil;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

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
    private static final int OTHER_NAME = 0;
    private static final int SAME_NAME = 1;
    private static final int SAME_ANNOTATION = 2;
    /**
     * How often what the methods declare is read for it to be of one configuration: a method that keeps no values can
     * have another one each time, as one with a random value has.
     */
    private static final int MAX_READS = 5;
    private static final BulkheadPlan UNREAD = new BulkheadPlan("", BulkheadPlan.NONE, 0);

    private final Map<String, BulkheadPermits> bulkheads = new HashMap<>();
    /**
     * The methods of the application with a bulkhead, named or not, in the order they came: the configuration can give
     * a method a name or a number later. A named bulkhead goes with the last method that declares it, which is how one
     * whose declaration was edited is made anew in development. The watch does not tell of every bean that came after the
     * start: a method of such a bean is here from its first call on, once for all beans of its class and after those of
     * the watch, and stays where the watch never tells that it is gone.
     */
    private final List<Declaration> declared = new ArrayList<>();
    /**
     * Held while what the methods declare is read or changes, by a reload in development or with the configuration.
     */
    private final ReentrantLock lock = new ReentrantLock();
    private final Function<ExecutableMethod<?, ?>, BulkheadPlan> planOf;
    private final @Nullable BeanContext beanContext;
    private final @Nullable BeanWatch watch;

    /**
     * @param conversionService The conversion service
     * @param beanContext The bean context
     */
    public NamedBulkheads(ConversionService conversionService, @Nullable BeanContext beanContext) {
        this.planOf = method -> BulkheadPlan.of(method, conversionService);
        this.beanContext = beanContext;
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
            List<BeanExecutableMethod<Bulkhead>> added = List.of(new BeanExecutableMethod<>(beanDefinition, method));
            lock.lock();
            try {
                List<ExecutableMethod<?, ?>> others = others(added);
                added.forEach(one -> add(one, List.of(), others));
                readAgain();
            } finally {
                lock.unlock();
            }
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
            List<ExecutableMethod<?, ?>> others = others(change.added());
            for (BeanExecutableMethod<Bulkhead> gone : change.removed()) {
                forget(gone.definition(), gone.method(), declaration -> declaration.likeness(gone.method()) == SAME_ANNOTATION);
            }
            for (BeanExecutableMethod<Bulkhead> method : change.added()) {
                add(method, change.removed(), others);
            }
            read(!change.removed().isEmpty());
            readAgain();
        } finally {
            lock.unlock();
        }
    }

    /**
     * The methods of the beans that the context has beside those that are added, for {@code Declaration.isOfOther}. They
     * matter only where a call told of a method, which is looked at under the {@link #lock()} that the change is made
     * under, so that no first call of a method comes between. The lock is let go while the context is asked, as a bean
     * that it creates can make a call that waits for it: what is told meanwhile is of a bean that the context answers with.
     */
    private List<ExecutableMethod<?, ?>> others(Collection<BeanExecutableMethod<Bulkhead>> added) {
        if (beanContext == null || declared.stream().noneMatch(declaration -> declaration.definition == null)) {
            return List.of();
        }
        lock.unlock();
        try {
            Set<BeanDefinition<?>> definitions = new HashSet<>();
            for (BeanExecutableMethod<Bulkhead> method : added) {
                definitions.addAll(beanContext.getBeanDefinitions(method.method().getDeclaringType()));
            }
            added.forEach(method -> definitions.remove(method.definition()));
            List<ExecutableMethod<?, ?>> others = new ArrayList<>();
            definitions.forEach(definition -> others.addAll(definition.getExecutableMethods()));
            return others;
        } finally {
            lock.lock();
        }
    }

    /**
     * @param removed The methods that went in the same change, among them what the method was before it was edited
     * @param others The methods of the other beans of the context
     */
    private void add(BeanExecutableMethod<Bulkhead> addition, Collection<BeanExecutableMethod<Bulkhead>> removed, List<ExecutableMethod<?, ?>> others) {
        BeanDefinition<?> definition = addition.definition();
        ExecutableMethod<?, ?> method = addition.method();
        Declaration added = new Declaration(definition, method);
        added.edited = declared.stream().anyMatch(declaration -> declaration.definition == null && declaration.isEqual(method)
                && declaration.likeness(method) != SAME_ANNOTATION && !declaration.isOfOther(others))
            || removed.stream().anyMatch(gone -> !gone.definition().equals(definition) && added.isEqual(gone.method()));
        // what a call told of the bean, whatever it declared then: another name is another declaration of the same method.
        // Another bean can have an equal method that nothing but the annotation tells from it: what is told of it stays
        forget(definition, method, declaration -> declaration.likeness(method) == SAME_ANNOTATION || !declaration.isOfOther(others));
        int known = (int) declared.stream().filter(declaration -> declaration.definition != null).count();
        declared.add(known, added);
    }

    /**
     * Forgets a method, and what a call told of it, or of what it was before a reload: its class stays where a method of
     * a factory has the annotation, which has another number then.
     *
     * @param same Whether an equal method that a call told of is the same one
     */
    private void forget(BeanDefinition<?> definition, ExecutableMethod<?, ?> method, Predicate<Declaration> same) {
        declared.removeIf(declaration -> {
            declaration.gone = declaration.definition == null
                ? declaration.isReloaded(method) || declaration.isEqual(method) && same.test(declaration)
                : declaration.definition.equals(definition) && declaration.method.equals(method);
            return declaration.gone;
        });
    }

    /**
     * What a call goes by, which is asked under the {@link #lock()}: the call of a bean from before a reload goes by what
     * its method declares now.
     *
     * @param method The method of a call, which is another object than the one of the watch
     * @return What declares the bulkhead of the method, which is the method of the call where the watch did not tell of it
     */
    Declaration declaration(ExecutableMethod<?, ?> method) {
        return declared.stream().filter(declaration -> declaration.isEqual(method) && declaration.likeness(method) == SAME_ANNOTATION).findFirst()
            .or(() -> declared.stream().filter(declaration -> declaration.definition != null
                    && (declaration.isReloaded(method) || declaration.edited && declaration.isEqual(method)))
                .max(Comparator.comparingInt(declaration -> declaration.likeness(method))))
            .orElseGet(() -> {
                Declaration declaration = new Declaration(null, method);
                declared.add(declaration);
                return declaration;
            });
    }

    /**
     * @param declaration A declaration
     * @return What it declares, of one configuration with what the others do, or what was read last where a method
     * declares something else each time
     * @throws IllegalStateException where that cannot be read
     */
    BulkheadPlan plan(Declaration declaration) {
        int left = MAX_READS;
        do {
            left = readAgain(left);
        } while (left > 0 && !declaration.read().equals(declaration.plan));
        RuntimeException failure = declaration.failure;
        if (failure != null) {
            // another method that declares something else each time took all the reads
            throw failure;
        }
        return declaration.plan;
    }

    /**
     * Reads what every method declares until all of it is of one configuration, and has the named bulkheads be those
     * that are declared then. It ends where a method declares something else each time.
     */
    private void readAgain() {
        readAgain(MAX_READS);
    }

    /**
     * @param reads How often all may be read
     * @return How often it may be read after this
     */
    private int readAgain(int reads) {
        int left = reads;
        // while something changed: the configuration may have changed meanwhile
        boolean changed = true;
        while (changed && left > 0) {
            changed = read(false);
            left--;
        }
        return left;
    }

    /**
     * Reads what every method declares: a bulkhead that no method declares any more is replaced by the one that the
     * methods of its name declare, if any. The calls that hold a place of the one that goes leave that one.
     *
     * @param removed Whether methods are gone, whose bulkheads can be ones that no method declares any more
     * @return Whether a method declares something else than before
     */
    private boolean read(boolean removed) {
        Set<Declaration> changed = new HashSet<>();
        for (Declaration declaration : declared) {
            if (declaration.isChanged()) {
                changed.add(declaration);
            }
        }
        if (!removed && changed.isEmpty()) {
            return false;
        }
        Set<String> dropped = new HashSet<>();
        bulkheads.values().removeIf(permits -> {
            if (isDeclared(permits)) {
                return false;
            }
            permits.replace();
            dropped.add(permits.name());
            return true;
        });
        for (Declaration declaration : declared) {
            String name = declaration.plan.name();
            if (!name.isEmpty() && !declaration.isUnreadable() && (changed.contains(declaration) || dropped.contains(name))) {
                declare(declaration);
            }
        }
        return !changed.isEmpty();
    }

    /**
     * @param permits A bulkhead
     * @return Whether the bulkhead stays: a method that can be read declares it or, where none declares the name, one
     * that cannot be read now did
     */
    private boolean isDeclared(BulkheadPermits permits) {
        boolean stays = false;
        boolean named = false;
        for (Declaration declaration : declared) {
            BulkheadPlan plan = declaration.plan;
            if (plan.name().equals(permits.name())) {
                boolean same = plan.maxConcurrent() == permits.maxConcurrent();
                if (!declaration.isUnreadable()) {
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

    private void declare(Declaration declaration) {
        BulkheadPlan plan = declaration.plan;
        String user = BulkheadPlan.user(declaration.method);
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
     * @param declaration What a call goes by, whose {@link #plan(Declaration)} has a name
     * @return The bulkhead of that name
     * @throws IllegalStateException where another method declares another number
     */
    BulkheadPermits join(Declaration declaration) {
        BulkheadPlan plan = declaration.plan;
        String user = BulkheadPlan.user(declaration.method);
        BulkheadPermits permits = permits(plan.name(), plan.maxConcurrent(), user);
        if (permits.maxConcurrent() != plan.maxConcurrent()) {
            throw new IllegalStateException(disagreement(permits, plan.maxConcurrent(), user));
        }
        return permits;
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

    /**
     * A method that declares a bulkhead, which its calls go by. Read and changed under the lock, except for what a call
     * asks of it on its way.
     */
    final class Declaration {
        /**
         * The definition of its bean, or {@code null} where only a call told of the method.
         */
        private final @Nullable BeanDefinition<?> definition;
        private final ExecutableMethod<?, ?> method;
        /**
         * What tells its bean from the others of the class, as those of two methods of a factory.
         */
        private final Set<AnnotationValue<?>> qualifiers;
        private BulkheadPlan plan = UNREAD;
        /**
         * Whether an equal method of the bean was there before it that was declared otherwise. The method of a factory is
         * edited so: the class of what it makes, and with it the method that has the bulkhead, stays.
         */
        private boolean edited;
        /**
         * Why it cannot be read now, which is said once, or {@code null} where it can be. What it declared before stands
         * only where no method that can be read declares the name.
         */
        private @Nullable RuntimeException failure;
        private volatile boolean gone;

        private Declaration(@Nullable BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
            this.definition = definition;
            this.method = method;
            this.qualifiers = qualifiers(method);
        }

        /**
         * @return Whether the method is gone, or was edited: its calls ask for what declares it now
         */
        boolean isGone() {
            return gone;
        }

        /**
         * @return What the annotation says now
         * @throws IllegalStateException where that cannot be read
         */
        BulkheadPlan read() {
            // kept where the method has an expression elsewhere, as an annotation with one is refused before it is read; and
            // never null: the function that makes the plan answers one for every method
            return Objects.requireNonNull(method.getCachedUnevaluatedValue(BulkheadPlan.class, planOf), "plan");
        }

        private boolean isChanged() {
            BulkheadPlan before = plan;
            boolean wasUnreadable = isUnreadable();
            try {
                plan = read();
                failure = null;
            } catch (RuntimeException e) {
                // a value that cannot be read, e.g. a placeholder without one: every call of the method fails with the
                // same message, which is said once here and names the method
                failure = e;
                if (!wasUnreadable) {
                    String user = BulkheadPlan.user(method);
                    String message = String.valueOf(e.getMessage());
                    LOG.error("{}", message.startsWith(user) ? message : user + ": " + message);
                }
            }
            return wasUnreadable != isUnreadable() || !plan.equals(before);
        }

        private boolean isUnreadable() {
            return failure != null;
        }

        /**
         * How like the annotation of another method is, as it is written: an equal method can be declared otherwise, as
         * those of what the methods of a factory make are. Two annotations with an expression, which is refused, are
         * never equal.
         */
        private int likeness(ExecutableMethod<?, ?> other) {
            AnnotationValue<Bulkhead> bulkhead = method.getAnnotation(Bulkhead.class);
            AnnotationValue<Bulkhead> otherBulkhead = other.getAnnotation(Bulkhead.class);
            if (bulkhead == null || otherBulkhead == null) {
                return OTHER_NAME;
            }
            if (bulkhead.equals(otherBulkhead) || bulkhead.hasEvaluatedExpressions() && otherBulkhead.hasEvaluatedExpressions()) {
                return SAME_ANNOTATION;
            }
            return Objects.equals(bulkhead.getValues().get("name"), otherBulkhead.getValues().get("name")) ? SAME_NAME : OTHER_NAME;
        }

        /**
         * Whether another is an equal method of the same bean, or of one that nothing tells from it.
         */
        private boolean isEqual(ExecutableMethod<?, ?> other) {
            return method.equals(other) && qualifiers.equals(qualifiers(other));
        }

        /**
         * Whether one of these is an equal method that is declared as this one is.
         */
        private boolean isOfOther(List<ExecutableMethod<?, ?>> others) {
            return others.stream().anyMatch(other -> isEqual(other) && likeness(other) == SAME_ANNOTATION);
        }

        /**
         * Whether another is the method of the bean in the class as it is before or after a reload in development.
         */
        private boolean isReloaded(ExecutableMethod<?, ?> other) {
            return qualifiers.equals(qualifiers(other))
                && method.getMethodName().equals(other.getMethodName())
                && method.getDeclaringType() != other.getDeclaringType()
                && types(method).equals(types(other));
        }

        private static Set<AnnotationValue<?>> qualifiers(ExecutableMethod<?, ?> method) {
            Set<AnnotationValue<?>> qualifiers = new HashSet<>();
            for (String name : method.getAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER)) {
                AnnotationValue<?> qualifier = method.getAnnotation(name);
                if (qualifier != null) {
                    qualifiers.add(qualifier);
                }
            }
            return qualifiers;
        }

        private static List<String> types(ExecutableMethod<?, ?> method) {
            return Stream.concat(Stream.of(method.getDeclaringType()), Stream.of(method.getArgumentTypes())).map(Class::getName).toList();
        }
    }
}
