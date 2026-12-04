/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.context.event;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.context.BeanWatchNotifier;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Indexes;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.ArgumentCoercible;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.InjectionPoint;
import io.micronaut.inject.InstantiatableBeanDefinition;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Constructs instances of {@link io.micronaut.context.event.ApplicationEventPublisher}.
 *
 * @param <T> The generic type
 * @author graemerocher
 * @author Denis
 */
@Internal
public final class ApplicationEventPublisherFactory<T>
        implements InstantiatableBeanDefinition<ApplicationEventPublisher<T>>,
                   BeanDefinitionReference<ApplicationEventPublisher<T>> {

    private static final Argument<Object> TYPE_VARIABLE = Argument.ofTypeVariable(Object.class, "T");
    private static final Class<?>[] INDEXES = {ApplicationEventPublisher.class};
    private static final Set<Class<?>> EXPOSED_TYPES = Set.of(ApplicationEventPublisher.class);
    @SuppressWarnings("rawtypes")
    private static final ApplicationEventListener[] EMPTY_LISTENERS = new ApplicationEventListener[0];
    private final AnnotationMetadata annotationMetadata;
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile ApplicationEventPublisher<Object> applicationObjectEventPublisher;
    private final Map<Argument<?>, ApplicationEventPublisher<Object>> publishers = new ConcurrentHashMap<>();
    private final Map<Class<?>, ApplicationEventPublisher<Object>> objectPublishers = new ConcurrentHashMap<>();
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile Supplier<Executor> executorSupplier;

    public ApplicationEventPublisherFactory() {
        MutableAnnotationMetadata metadata = new MutableAnnotationMetadata();
        metadata.addDeclaredAnnotation(BootstrapContextCompatible.class.getName(), Collections.emptyMap());
        try {
            metadata.addDeclaredAnnotation(Indexes.class.getName(), Collections.singletonMap(AnnotationMetadata.VALUE_MEMBER, getBeanType()));
        } catch (NoClassDefFoundError e) {
            // ignore, might happen if jakarta.inject is not the classpath
        }
        annotationMetadata = metadata;
    }

    @Override
    public int getOrder() {
        return 0;
    }

    @Override
    public boolean isParallel() {
        return false;
    }

    @Override
    public boolean isPrimary() {
        return false;
    }

    @Override
    public Class<?> [] getIndexes() {
        return INDEXES;
    }

    @Override
    public Set<Class<?>> getExposedTypes() {
        return EXPOSED_TYPES;
    }

    @Override
    public boolean isAbstract() {
        return false;
    }

    @Override
    public boolean isCandidateBean(@Nullable Argument<?> beanType) {
        return beanType != null && beanType.isAssignableFrom(ApplicationEventPublisher.class);
    }

    @Override
    public boolean isConfigurationProperties() {
        return false;
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata;
    }

    @Override
    public boolean isContainerType() {
        return false;
    }

    @Override
    public boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
        return true;
    }

    @Override
    public boolean isSingleton() {
        return false;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    public Class<ApplicationEventPublisher<T>> getBeanType() {
        return (Class) ApplicationEventPublisher.class;
    }

    @Override
    public String getBeanDefinitionName() {
        return getClass().getName();
    }

    @Override
    public BeanDefinition<ApplicationEventPublisher<T>> load() {
        return this;
    }

    @Override
    public boolean isPresent() {
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public ApplicationEventPublisher<T> instantiate(BeanResolutionContext resolutionContext, BeanContext context) throws BeanInstantiationException {
        Supplier<Executor> resolvedExecutorSupplier = this.executorSupplier;
        if (resolvedExecutorSupplier == null) {
            resolvedExecutorSupplier = SupplierUtil.memoized(() ->
                 context.findBean(Executor.class, Qualifiers.byName("scheduled")).orElseGet(ForkJoinPool::commonPool)
            );
            this.executorSupplier = resolvedExecutorSupplier;
        }
        Argument<?> eventType = Argument.OBJECT_ARGUMENT;
        final BeanResolutionContext.Segment<?, ?> segment = resolutionContext.getPath().currentSegment().orElse(null);
        if (segment != null) {
            final InjectionPoint<?> injectionPoint = segment.getInjectionPoint();
            if (injectionPoint instanceof ArgumentCoercible<?> coercible) {
                Argument<?> injectionPointArgument = coercible
                        .asArgument();

                eventType =
                        injectionPointArgument
                                .getFirstTypeVariable()
                                .orElse(Argument.OBJECT_ARGUMENT);

            }
        }
        if (eventType.getType().equals(Object.class)) {
            ApplicationEventPublisher<Object> publisher = this.applicationObjectEventPublisher;
            if (publisher == null) {
                publisher = createObjectEventPublisher(context, resolvedExecutorSupplier);
                this.applicationObjectEventPublisher = publisher;
            }
            return (ApplicationEventPublisher<T>) publisher;
        }
        return (ApplicationEventPublisher<T>) getTypedEventPublisher(eventType, context, resolvedExecutorSupplier);
    }

    @Override
    public List<Argument<?>> getTypeArguments(Class<?> type) {
        if (type == getBeanType()) {
            return getTypeArguments();
        }
        return Collections.emptyList();
    }

    @Override
    public List<Argument<?>> getTypeArguments() {
        return Collections.singletonList(TYPE_VARIABLE);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o != null && getClass() == o.getClass();
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    private ApplicationEventPublisher<Object> createObjectEventPublisher(BeanContext beanContext, Supplier<Executor> executorSupplier) {
        return new ApplicationEventPublisher<>() {
            @Override
            public void publishEvent(Object event) {
                getObjectEventPublisher(event.getClass(), beanContext, executorSupplier).publishEvent(event);
            }

            @Override
            public Future<Void> publishEventAsync(Object event) {
                return getObjectEventPublisher(event.getClass(), beanContext, executorSupplier).publishEventAsync(event);
            }
        };
    }

    private ApplicationEventPublisher<Object> getObjectEventPublisher(Class<?> eventClass, BeanContext beanContext, Supplier<Executor> executorSupplier) {
        ApplicationEventPublisher<Object> publisher = objectPublishers.get(eventClass);
        if (publisher == null) {
            publisher = getTypedEventPublisher(Argument.of(eventClass), beanContext, executorSupplier);
            ApplicationEventPublisher<Object> existing = objectPublishers.putIfAbsent(eventClass, publisher);
            if (existing != null) {
                publisher = existing;
            }
        }
        return publisher;
    }

    private ApplicationEventPublisher<Object> getTypedEventPublisher(Argument<?> eventType, BeanContext beanContext, Supplier<Executor> executorSupplier) {
        ApplicationEventPublisher<Object> publisher = publishers.get(eventType);
        if (publisher == null) {
            publisher = createEventPublisher(eventType, beanContext, executorSupplier);
            ApplicationEventPublisher<Object> existing = publishers.putIfAbsent(eventType, publisher);
            if (existing != null) {
                publisher = existing;
            }
        }
        return publisher;
    }

    @SuppressWarnings("rawtypes")
    private ApplicationEventPublisher<Object> createEventPublisher(Argument<?> eventType, BeanContext beanContext, Supplier<Executor> executor) {
        return new ApplicationEventPublisher<>() {

            @SuppressWarnings("java:S3077")
            private volatile ApplicationEventListener @Nullable [] listeners;
            /**
             * The context whose class change watches a class change reaches, ahead of the listeners of the event,
             * whoever publishes it; null for a type of event that cannot be a class change, which costs a publication
             * nothing more.
             */
            private final @Nullable BeanWatchNotifier classChangeWatches = (ClassChangeEvent.class.isAssignableFrom(eventType.getType())
                || eventType.getType().isAssignableFrom(ClassChangeEvent.class))
                && beanContext instanceof BeanWatchNotifier notifier ? notifier : null;

            private ApplicationEventListener[] getListeners() {
                ApplicationEventListener[] resolved = this.listeners;
                if (resolved == null) {
                    synchronized (this) {
                        resolved = this.listeners;
                        if (resolved == null) {
                            Collection<ApplicationEventListener> beans = beanContext.getBeansOfType(ApplicationEventListener.class, Qualifiers.byTypeArguments(eventType.getType()));
                            if (beans.isEmpty()) {
                                resolved = EMPTY_LISTENERS;
                            } else {
                                resolved = beans.toArray(EMPTY_LISTENERS);
                                if (resolved.length > 1) {
                                    Arrays.sort(resolved, OrderUtil.COMPARATOR_ZERO);
                                }
                            }
                            this.listeners = resolved;
                        }
                    }
                }
                return resolved;
            }

            @Override
            public void publishEvent(Object event) {
                if (event != null) {
                    if (EventLogger.LOG.isDebugEnabled()) {
                        EventLogger.LOG.debug("Publishing event: {}", event);
                    }
                    notifyClassChangeWatches(event);
                    notifyEventListeners(event, getListeners());
                }
            }

            @Override
            public Future<Void> publishEventAsync(Object event) {
                Objects.requireNonNull(event, "Event cannot be null");
                CompletableFuture<Void> future = new CompletableFuture<>();
                ApplicationEventListener[] eventListeners = getListeners();
                executor.get().execute(() -> {
                    try {
                        // asynchronously too, the watches see a class change ahead of the listeners, on their thread
                        notifyClassChangeWatches(event);
                        notifyEventListeners(event, eventListeners);
                        future.complete(null);
                    } catch (Exception e) {
                        future.completeExceptionally(e);
                    }
                });
                return future;
            }

            @Override
            public boolean isEmpty() {
                // a class change reaches the context's class change watches too, which a caller skipping an empty publisher would miss
                return getListeners().length == 0 && !hasClassChangeWatches();
            }

            private boolean hasClassChangeWatches() {
                return classChangeWatches != null && ClassChangeEvent.class.isAssignableFrom(eventType.getType())
                    && classChangeWatches.hasClassChangeWatches();
            }

            /**
             * A class change reaches the class change watches of the context ahead of the listeners of the event,
             * whoever publishes it, on the thread that notifies the listeners.
             */
            private void notifyClassChangeWatches(Object event) {
                if (classChangeWatches != null && event instanceof ClassChangeEvent change) {
                    classChangeWatches.notifyClassChange(change);
                }
            }
        };
    }

    private void notifyEventListeners(Object event, ApplicationEventListener @Nullable [] eventListeners) {
        if (eventListeners == null || eventListeners.length == 0) {
            return;
        }
        if (EventLogger.LOG.isTraceEnabled()) {
            EventLogger.LOG.trace("Established event listeners {} for event: {}", eventListeners, event);
        }
        for (ApplicationEventListener listener : eventListeners) {
            if (listener.supports(event)) {
                try {
                    if (EventLogger.LOG.isTraceEnabled()) {
                        EventLogger.LOG.trace("Invoking event listener [{}] for event: {}", listener, event);
                    }
                    listener.onApplicationEvent(event);
                } catch (ClassCastException ex) {
                    String msg = ex.getMessage();
                    if (msg == null || msg.startsWith(event.getClass().getName())) {
                        if (EventLogger.LOG.isDebugEnabled()) {
                            EventLogger.LOG.debug("Incompatible listener for event: {}", listener, ex);
                        }
                    } else {
                        throw ex;
                    }
                }
            }
        }
    }

    private static final class EventLogger {
        private static final Logger LOG = LoggerFactory.getLogger(ApplicationEventPublisher.class);

        private EventLogger() {
        }
    }
}
