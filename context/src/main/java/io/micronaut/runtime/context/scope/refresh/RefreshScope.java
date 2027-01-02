/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.runtime.context.scope.refresh;

import io.micronaut.aop.InterceptedProxy;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanCreationWaitGraph;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.LifeCycle;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.exceptions.BeanContextException;
import io.micronaut.context.scope.BeanCreationContext;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.context.scope.CustomScope;
import io.micronaut.context.watch.ConfigurationChange;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.runtime.context.scope.Refreshable;
import jakarta.inject.Singleton;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Implementation of {@link Refreshable}.
 *
 * @author Graeme Rocher
 * @see Refreshable
 * @see RefreshEvent
 * @since 1.0
 */
@Singleton
@Requires(condition = RefreshScopeCondition.class)
public class RefreshScope implements CustomScope<Refreshable>, LifeCycle<RefreshScope>, ApplicationEventListener<RefreshEvent>, Ordered {

    public static final int POSITION = RefreshEventListener.DEFAULT_POSITION - 100;

    private final Map<BeanIdentifier, CreatedBean<?>> refreshableBeans = new ConcurrentHashMap<>(10);
    // Guarded by creationMutex: who is creating each identifier. Entries exist
    // only while a creation is in flight, so the map does not outlive the beans
    // it tracks. Creators and waits are also recorded in BeanCreationWaitGraph,
    // so a wait here can be checked against waits in other scopes.
    private final Object creationMutex = new Object();
    private final Map<BeanIdentifier, Thread> creatingThreads = new HashMap<>();
    private final ConcurrentMap<Object, ReadWriteLock> locks = new ConcurrentHashMap<>();
    private final BeanContext beanContext;
    private volatile boolean stopped;

    /**
     * @param beanContext     The bean context to allow DI of beans annotated with @Inject
     */
    public RefreshScope(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public boolean isRunning() {
        return true;
    }

    @Override
    public Class<Refreshable> annotationType() {
        return Refreshable.class;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T getOrCreate(BeanCreationContext<T> creationContext) {
        final BeanIdentifier id = creationContext.id();
        CreatedBean<?> created = refreshableBeans.get(id);
        if (created != null) {
            return (T) created.bean();
        }
        // Avoid ConcurrentHashMap.computeIfAbsent() on refreshableBeans because
        // bean creation may trigger nested getOrCreate() calls for other
        // @Refreshable beans, which would cause an IllegalStateException
        // ("Recursive update") when two BeanIdentifier keys hash to the same
        // bucket. Instead, one thread at a time is registered as the creator
        // of an identifier and concurrent first callers wait for it, so the
        // constructor and @PostConstruct run once; a nested getOrCreate() for
        // another identifier registers separately. If the waits would form a
        // cycle (two threads each creating a bean whose initialization
        // resolves the other's, in this scope or across scopes such as a
        // singleton whose @PostConstruct resolves this bean while this bean's
        // creation waits for that singleton), the caller that would close the
        // cycle fails with a bean creation error instead of deadlocking; the
        // shared BeanCreationWaitGraph is what makes the cross-scope wait
        // visible here.
        Thread current = Thread.currentThread();
        Object creationKey = new RefreshCreationKey(this, id);
        synchronized (creationMutex) {
            while (true) {
                created = refreshableBeans.get(id);
                if (created != null) {
                    return (T) created.bean();
                }
                Thread creator = creatingThreads.get(id);
                if (creator == null) {
                    creatingThreads.put(id, current);
                    BeanCreationWaitGraph.registerCreator(creationKey, current);
                    break;
                }
                if (creator == current) {
                    throw new BeanContextException("Circular @Refreshable bean creation: " + id + " is already being created by this thread");
                }
                if (!BeanCreationWaitGraph.registerWait(current, creationKey)) {
                    throw new BeanContextException("Circular @Refreshable bean creation: creating " + id + " would deadlock with a concurrent creation that is waiting on this thread");
                }
                try {
                    creationMutex.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new BeanContextException("Interrupted while waiting for @Refreshable bean creation: " + id, e);
                } finally {
                    BeanCreationWaitGraph.unregisterWait(current);
                }
            }
        }
        try {
            CreatedBean<T> createdBean = creationContext.create();
            T bean = createdBean.bean();
            // Install the lock before publishing the bean so that concurrent readers
            // via RefreshInterceptor always find a lock entry in getLock().
            locks.putIfAbsent(bean, new ReentrantReadWriteLock());
            refreshableBeans.put(id, createdBean);
            return bean;
        } finally {
            synchronized (creationMutex) {
                creatingThreads.remove(id, current);
                BeanCreationWaitGraph.finishCreation(creationKey, current);
                creationMutex.notifyAll();
            }
        }
    }

    @Override
    public RefreshScope start() {
        stopped = false;
        return this;
    }

    @Override
    public RefreshScope stop() {
        stopped = true;
        disposeOfAllBeans();
        locks.clear();
        return this;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Optional<T> remove(BeanIdentifier identifier) {
        // a removed bean is gone from the scope, or the next refresh would close it a second time
        CreatedBean<?> createdBean = refreshableBeans.remove(identifier);
        if (createdBean != null) {
            Object bean = createdBean.bean();
            createdBean.close();
            if (bean != null) {
                locks.remove(bean);
            }
            //noinspection ConstantConditions
            return Optional.ofNullable((T) bean);
        }
        return Optional.empty();
    }

    @Override
    public void onApplicationEvent(RefreshEvent event) {
        onRefreshEvent(event);
    }

    /**
     * Handle a {@link RefreshEvent} synchronously. This method blocks unlike {@link #onApplicationEvent(RefreshEvent)}.
     *
     * @param event The event
     */
    public final void onRefreshEvent(RefreshEvent event) {
        if (stopped) {
            // the scope of a stopped context holds no beans, and its context resolves none
            return;
        }
        // the refresher runs the phases, rebinding the configuration beans before disposing of the refreshable
        // ones and telling the configuration watches; an event the refresher itself published is done with
        DefaultConfigurationRefresher refresher = beanContext.findBean(DefaultConfigurationRefresher.class).orElse(null);
        if (refresher == null) {
            disposeAffected(toChange(event));
            return;
        }
        if (!refresher.isApplying()) {
            refresher.applyEvent(event);
        }
    }

    private static ConfigurationChange toChange(RefreshEvent event) {
        Map<String, Object> source = event.getSource();
        return source == RefreshEvent.ALL_KEYS ? ConfigurationChange.ofAll() : ConfigurationChange.ofKeys(source.keySet());
    }

    /**
     * Disposes of the refreshable beans a change affects: those declaring a prefix the change touches,
     * and those declaring none. They are created again on their next use.
     *
     * @param change The change
     * @return How many beans were disposed of
     * @since 5.3.0
     */
    public int disposeAffected(ConfigurationChange change) {
        if (!change.all() && change.changed().isEmpty()) {
            // nothing changed: nothing is disposed of, whatever a bean declares
            return 0;
        }
        int disposed = 0;
        for (Map.Entry<BeanIdentifier, CreatedBean<?>> entry : refreshableBeans.entrySet()) {
            BeanDefinition<?> definition = entry.getValue().definition();
            String[] prefixes = definition.stringValues(Refreshable.class);
            boolean affected = change.all() || ArrayUtils.isEmpty(prefixes);
            if (!affected) {
                for (String prefix : prefixes) {
                    if (change.touches(prefix)) {
                        affected = true;
                        break;
                    }
                }
            }
            if (affected && disposeOfBean(entry.getKey())) {
                disposed++;
            }
        }
        return disposed;
    }

    @Override
    public int getOrder() {
        // configuration properties refresh should run first
        // so use a higher priority
        return POSITION;
    }

    @Override
    public <T> Optional<BeanRegistration<T>> findBeanRegistration(T bean) {
        if (bean instanceof InterceptedProxy) {
            bean = ((InterceptedProxy<T>) bean).interceptedTarget();
        }
        for (CreatedBean<?> created : refreshableBeans.values()) {
            if (created.bean() == bean) {
                if (created instanceof BeanRegistration<?> registration) {
                    // the registration the context created for the bean, which carries what was created for it
                    //noinspection unchecked
                    return Optional.of((BeanRegistration<T>) registration);
                }
                //noinspection unchecked
                return Optional.of(BeanRegistration.of(
                        beanContext,
                        created.id(),
                        (BeanDefinition<T>) created.definition(),
                        (T) created.bean()
                ));
            }
        }
        return Optional.empty();
    }

    /**
     * @param object The bean
     * @return The lock on the object
     */
    protected ReadWriteLock getLock(Object object) {
        ReadWriteLock readWriteLock = locks.get(object);
        if (readWriteLock == null) {
            throw new IllegalStateException("No lock present for object: " + object);
        }
        return readWriteLock;
    }

    /**
     * The lock of a bean, if the scope still holds the bean: a bean disposed of between a lookup and
     * a call has none, and the call proceeds on the instance the caller holds.
     *
     * @param object The bean
     * @return The lock, or empty
     * @since 5.3.0
     */
    public Optional<ReadWriteLock> findLock(Object object) {
        return Optional.ofNullable(locks.get(object));
    }

    /**
     * The key identifying one refreshable creation in the {@link BeanCreationWaitGraph}: the scope instance
     * keeps creations in different contexts apart.
     *
     * @param scope The scope creating the bean
     * @param id    The identifier of the bean being created
     */
    private record RefreshCreationKey(RefreshScope scope, BeanIdentifier id) {
    }

    private void disposeOfAllBeans() {
        for (BeanIdentifier key : refreshableBeans.keySet()) {
            disposeOfBean(key);
        }
    }

    private boolean disposeOfBean(BeanIdentifier key) {
        CreatedBean<?> createdBean = refreshableBeans.remove(key);
        if (createdBean == null) {
            return false;
        }
        Object bean = createdBean.bean();
        Lock lock = getLock(bean).writeLock();
        lock.lock();
        try {
            createdBean.close();
            locks.remove(bean);
        } finally {
            lock.unlock();
        }
        return true;
    }
}
