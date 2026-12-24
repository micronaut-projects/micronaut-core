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
package io.micronaut.context.typescript;

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.proxy.InterceptedBeanProxy;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * Instance creation, field injection wiring, advice installation, provided-method binding, and creation lifecycle
 * coordination for {@link JsBean}.
 */
@Internal
final class JsBeanLifecycle {

    static final PolyglotValueConverter<Object> NOTHING = value -> null;
    static final CompletableFuture<?> DONE = CompletableFuture.completedFuture(null);

    @SuppressWarnings("LoggerInitializedWithForeignClass") // logs as JsBean, whose work this class does
    private static final Logger LOG = LoggerFactory.getLogger(JsBean.class);
    private static final String FIELDS = "the fields injected again";
    private static final String CREATION = "the methods called as the bean is created";
    // what the module micronaut defines once a class has a parameter that a schema checks: it replaces the methods
    private static final String CHECKS_FUNCTION = "__micronautChecks";

    private JsBeanLifecycle() {
    }

    // Creates the object of a loop if it has none. What the methods called at creation return is added to the list,
    // for whoever waits for it; without a list nobody does, and a promise that is rejected is logged.
    static Value create(JsBean bean, JsEventLoop loop, @Nullable List<CompletableFuture<?>> returned) {
        Value instance = bean.held(loop);
        if (instance != null) {
            return instance;
        }
        loop.createThoseBefore(bean);
        if (bean.classOnly) {
            instance = loop.exported(bean.module, bean.exportName);
            bean.hold(loop, instance);
            return instance;
        }
        JsDataObject copied = bean.data;
        if (copied != null) {
            instance = loop.dataObject(copied);
            bean.hold(loop, instance);
            return instance;
        }
        if (bean.holder instanceof InterceptedBeanProxy<?> proxy) {
            return createFollowingProxy(bean, loop, proxy);
        }
        Producer made = bean.producer.get();
        if (made != null) {
            // what a method of a factory made: this loop has the method make its own
            Value product = made.factory().invoke(loop, made.method(), made.arguments());
            if (product.isNull() || !JsEventLoop.isObject(product)) {
                throw new IllegalStateException("The method [" + made.method() + "] of the factory [" + made.factory().exportName + "] of [" + made.factory().module
                    + "] returned an object of the TypeScript class [" + bean.exportName + "] on the event loop the bean was created on, and none on another");
            }
            bean.hold(loop, product);
            Object standsFor = bean.holder;
            if (standsFor != null) {
                loop.remember(product, standsFor);
            }
            return product;
        }
        if (bean.objectOnly) {
            throw new IllegalStateException("An object of the TypeScript class [" + bean.exportName + "] of [" + bean.module
                + "] belongs to the event loop that created it, and is called on another: a JavaScript object does not leave its loop");
        }
        if (bean.single && loop != bean.home.get()) {
            throw new IllegalStateException("The TypeScript class [" + bean.exportName + "] of [" + bean.module
                + "] extends a Java class: the bean has one object, on another event loop, which its Java object reaches");
        }
        return instantiate(bean, loop, returned);
    }

    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    static void callDuringCreation(JsBean bean, String method, Object[] arguments) {
        if (bean.boundGroup.get() == null || bean.whereCreated && !bean.made) {
            // also what a scope calls once it has created the bean, as a bean of a request is handed the request
            bean.creationCalls.add(new CreationCall(method, arguments.clone()));
            return;
        }
        JsEventLoop loop = bean.group().current();
        if (loop == null) {
            bean.callAwaited(method, arguments);
            return;
        }
        if (!bean.runsOn(loop)) {
            // the one object of the bean is on another loop, which makes the call; this loop does not wait for it
            JsEventLoop owner = bean.assigned(arguments);
            reportLater(bean, method, owner.submit(() -> owner.toCompletableFuture(bean.invoke(owner, method, arguments), NOTHING)).thenCompose(Function.identity()));
            return;
        }
        // an event loop cannot wait for a promise that only it can settle
        reportLater(bean, method, loop.toCompletableFuture(bean.invoke(loop, method, arguments), NOTHING));
    }

    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    static void created(JsBean bean, boolean locked) {
        // a bean of one object creates it now, as a Java bean is constructed: what its constructor does happens as
        // Micronaut creates the bean, in the order it creates them. A bean of an object per loop leaves each loop to
        // create its object as it is first called
        if (bean.classOnly || bean.whereCreated || bean.creationCalls.isEmpty() && !bean.single) {
            return;
        }
        JsEventLoopGroup group = bean.group();
        JsEventLoop current = group.current();
        // Micronaut holds the lock of the singleton it creates, at which any loop may stop that needs the bean too.
        // What the class does as its object is created may need that loop: so no loop creates its object now. For a bean
        // that is created anew each time there is no such lock, and nothing but a test is on the loop of a test: what
        // fails, fails where the bean is asked for, and Micronaut destroys what it created for it
        boolean now = false;
        if (current != null && bean.runsOn(current) && (!locked || current.isIsolated())) {
            now = true;
            current.createThoseWaiting();
            bean.instance(current);
        }
        List<JsEventLoop> creating = new ArrayList<>();
        // a worker makes the calls when it creates its object, which is when it is first called
        for (JsEventLoop loop : group.loops()) {
            if (!bean.single || loop == bean.home.get()) {
                creating.add(loop);
            }
        }
        if (current == null) {
            JsLoopsAwaited awaited = new JsLoopsAwaited(group);
            creating.forEach(loop -> awaited.hand(loop, () -> createObject(bean, loop)));
            try {
                awaited.await(bean, CREATION);
            } catch (CompletionException e) {
                throw JsBeanArguments.rethrow(e);
            }
            return;
        }
        for (JsEventLoop loop : creating) {
            if (loop == current) {
                if (!now) {
                    loop.createLater(bean);
                }
            } else {
                reportLater(bean, CREATION, loop.submit(() -> createObject(bean, loop)).thenCompose(Function.identity()));
            }
        }
        if (!now && current.worker() != null && bean.runsOn(current)) {
            current.createLater(bean);
        }
    }

    // On a loop's thread: ends when what the methods called at creation return has settled
    private static CompletableFuture<Void> createObject(JsBean bean, JsEventLoop loop) {
        List<CompletableFuture<?>> returned = new ArrayList<>();
        create(bean, loop, returned);
        return CompletableFuture.allOf(returned.toArray(CompletableFuture[]::new));
    }

    // On a loop's thread: nobody waits for the object, or for what fails as it is created. The next call that needs
    // the object tries again
    static void createNow(JsBean bean, JsEventLoop loop) {
        try {
            create(bean, loop, null);
        } catch (RuntimeException e) {
            reportLater(bean, CREATION, CompletableFuture.failedFuture(e));
        }
    }

    static void fieldsInjected(JsBean bean) {
        JsEventLoopGroup group = bean.boundGroup.get();
        JsInjectedFields injected = bean.injectedFields;
        if (group == null || injected == null) {
            return;
        }
        @Nullable Object[] fields = injected.micronautJsFields();
        JsEventLoop current = group.current();
        JsLoopsAwaited awaited = new JsLoopsAwaited(group);
        for (JsEventLoop loop : group.contexts()) {
            if (loop != current) {
                awaited.hand(loop, () -> {
                    assign(bean, loop, fields);
                    return DONE;
                });
            }
        }
        if (current != null) {
            awaited.report(bean, FIELDS);
            assign(bean, current, fields);
            return;
        }
        try {
            awaited.await(bean, FIELDS);
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    // On a loop's thread: gives the object of the loop, if it has one, what the injected fields hold
    static void assign(JsBean bean, JsEventLoop loop, @Nullable Object[] fields) {
        Value instance = bean.held(loop);
        if (instance != null) {
            for (int i = 0; i + 1 < fields.length; i += 2) {
                instance.putMember(String.valueOf(fields[i]), JsBeanArguments.given(loop, fields[i + 1]));
            }
        }
    }

    static void reportLater(JsBean bean, String what, CompletableFuture<?> settled) {
        settled.whenComplete((ignored, failure) -> {
            if (failure != null) {
                LOG.warn("[{}] of the TypeScript class [{}] of [{}] failed after the bean was created", what, bean.exportName, bean.module, JsEventLoop.unwrap(failure));
            }
        });
    }

    // Reads what a method of a data class assigned into the Java object. A class the configuration is bound to has
    // one object, of which every loop has a copy: the other loops are told, as when Micronaut binds the object again.
    // Only what was assigned is read from such a copy: Micronaut may be binding the object again just now, and what
    // the copy holds besides is then older than what the Java object does.
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    static void readBack(JsBean bean, JsEventLoop loop, JsDataObject copied, Value instance) {
        if (!(copied instanceof JsSharedData shared)) {
            copied.readPolyglotValue(instance, property -> true);
            return;
        }
        Set<String> assigned = loop.assigned(shared);
        if (!assigned.isEmpty()) {
            copied.readPolyglotValue(instance, assigned::contains);
            bean.group().dataInjected(shared);
        }
    }

    private static Value createFollowingProxy(JsBean bean, JsEventLoop loop, InterceptedBeanProxy<?> proxy) {
        // A proxy that stands in front of the bean, as Micronaut gives a refreshable one: the bean behind it is
        // another Java object, with JavaScript objects of its own, and is replaced when it is refreshed. What
        // a class is handed follows it.
        // kept as an Object: the proxy is compared by identity below, which Error Prone warns of for its type
        //noinspection UnnecessaryLocalVariable
        Object standsFor = proxy;
        // a method the proxy advises is called through the proxy, which finds the bean behind it itself
        Value host = bean.advisedMethods.isEmpty() ? null : loop.context().asValue(standsFor);
        Map<String, ProxyExecutable> advised = new HashMap<>();
        Value instance = loop.following(() -> {
            if (proxy.interceptedTarget() instanceof JsBeanHolder behind && behind != standsFor) {
                return behind.micronautJsBean().instance(loop);
            }
            throw new IllegalStateException("The proxy of the TypeScript class [" + bean.exportName + "] of [" + bean.module + "] has no bean of the class behind it");
        }, name -> {
            List<Argument<?>[]> overloads = bean.advisedMethods.get(name);
            if (host == null || overloads == null) {
                return null;
            }
            return advised.computeIfAbsent(name, ignored -> {
                Value method = host.getMember(name);
                return method != null && method.canExecute() ? advice(bean, loop, name, method, overloads, standsFor) : given -> null;
            });
        });
        bean.hold(loop, instance);
        loop.remember(instance, standsFor);
        return instance;
    }

    private static Value instantiate(JsBean bean, JsEventLoop loop, @Nullable List<CompletableFuture<?>> returned) {
        @Nullable Object[] arguments = new Object[bean.dependencies.length];
        for (int i = 0; i < arguments.length; i++) {
            Object dependency = bean.dependencies[i];
            arguments[i] = JsBeanArguments.given(loop, dependency);
        }
        Value type = loop.importModule(bean.module).getMember(bean.exportName);
        if (type == null || !type.canInstantiate()) {
            throw new IllegalStateException("The module [" + bean.module + "] exports no class named [" + bean.exportName + "]");
        }
        if (bean.javaObject != null) {
            // the constructor of the class calls super(), which asks whether the object has a Java object
            loop.creating(type);
        }
        Value instance;
        try {
            instance = type.newInstance(arguments);
        } finally {
            loop.creating(null);
        }
        // Kept before the fields are assigned: where Micronaut permits two classes to hold each other, the
        // second finds the object of the first here, and not another one in the making
        bean.hold(loop, instance);
        Object standsFor = bean.holder;
        if (standsFor != null) {
            loop.remember(instance, standsFor);
        }
        Object extended = bean.javaObject;
        if (extended != null) {
            loop.extend(instance, extended, bean.javaMethods);
        }
        JsInjectedFields injected = bean.injectedFields;
        if (injected != null) {
            try {
                assign(bean, loop, injected.micronautJsFields());
            } catch (Exception e) {
                // an object that has some of its fields is not handed to anyone
                bean.hold(loop, null);
                throw e;
            }
        }
        if (!bean.creationCalls.isEmpty()) {
            try {
                for (CreationCall call : bean.creationCalls) {
                    CompletableFuture<Object> settled = loop.toCompletableFuture(
                        instance.invokeMember(call.method(), JsBeanArguments.prepared(loop, bean.exportName, call.method(), call.arguments())), NOTHING);
                    if (returned != null) {
                        returned.add(settled);
                    } else {
                        reportLater(bean, call.method(), settled);
                    }
                }
            } catch (Exception e) {
                // nor is one whose method that runs after injection failed: the next call tries again
                bean.hold(loop, null);
                throw e;
            }
        }
        // the methods of a class with a parameter that a schema checks are replaced before the object is handed
        // on: a caller inside JavaScript may call one before the microtask that would replace them has run
        Value checks = loop.context().getBindings("js").getMember(CHECKS_FUNCTION);
        if (checks != null && checks.canExecute()) {
            checks.execute();
        }
        advise(bean, loop, instance);
        wireProvided(bean, loop, instance);
        return instance;
    }

    // On a loop's thread: what a call of an advised method does where TypeScript makes it. The method of the Java
    // object is called as the engine calls any, and what comes back is what TypeScript has for it.
    private static void advise(JsBean bean, JsEventLoop loop, Value instance) {
        Object advice = bean.advisedBy;
        if (advice == null || bean.advisedMethods.isEmpty()) {
            return;
        }
        Value host = loop.context().asValue(advice);
        bean.advisedMethods.forEach((name, overloads) -> {
            Value method = host.getMember(name);
            if (method != null && method.canExecute() && loop.inherits(instance, name)) {
                instance.putMember(name, advice(bean, loop, name, method, overloads, advice));
            }
        });
    }

    private static ProxyExecutable advice(JsBean bean, JsEventLoop loop, String name, Value method, List<Argument<?>[]> overloads, Object advised) {
        String plan = bean.resultPlans.get(name);
        return given -> {
            Value result;
            try {
                result = method.execute(JsBeanArguments.passed(loop, given, JsBeanArguments.parametersFor(overloads, given.length)));
            } catch (PolyglotException e) {
                if (e.isHostException()) {
                    throw JsExceptions.sneak(e.asHostException());
                }
                throw e;
            }
            return result.isHostObject() ? JsConversions.resultToJs(loop, viewed(bean, name, advised, result.asHostObject()), plan) : result;
        };
    }

    // What a method that Java runs returned, or the description of the view that TypeScript is given of it. The generated
    // type, which the Java object is of, makes that of the methods of the declared type.
    private static @Nullable Object viewed(JsBean bean, String name, Object owner, @Nullable Object returned) {
        JsBean.ResultView view = bean.resultViews.get(name);
        return view != null && owner instanceof JsBlockingCalls calls ? view.of(calls, returned) : returned;
    }

    private static void wireProvided(JsBean bean, JsEventLoop loop, Value instance) {
        Object implemented = bean.implementation;
        if (implemented == null || bean.providedMethods.length == 0) {
            return;
        }
        // what Java implements is called there, and the data it returns comes back as TypeScript declares it
        Value host = loop.context().asValue(implemented);
        JsBlockingMethods blocking = bean.blockingProvided;
        JsBlockingView view = blocking == null ? null : new JsBlockingView(loop, blocking);
        for (String name : bean.providedMethods) {
            if (view != null && view.describes(name)) {
                // a method that blocks runs on a thread that may, and answers with the promise it is declared to return; one
                // that does not is called here, and what it returns is viewed as that of the overload it goes to
                instance.putMember(name, view.getMember(name));
                continue;
            }
            String plan = bean.resultPlans.get(name);
            int number = Arrays.asList(bean.convertedMethods).indexOf(name);
            if (number >= 0 && implemented instanceof JsProvidedCalls calls) {
                // what is given is copied on the loop, so that the implementation may read it on any thread
                instance.putMember(name, (ProxyExecutable) given -> JsConversions.resultToJs(loop, viewed(bean, name, implemented, providedCall(calls, number, given)), plan));
                continue;
            }
            Value method = host.getMember(name);
            if (method != null && method.canExecute()) {
                instance.putMember(name, (ProxyExecutable) given -> {
                    Value result = method.execute((Object[]) given);
                    return result.isHostObject() ? JsConversions.resultToJs(loop, viewed(bean, name, implemented, result.asHostObject()), plan) : result;
                });
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> @Nullable Object providedCall(JsProvidedCalls calls, int number, Value[] arguments) throws E {
        try {
            return calls.providedCall(number, arguments);
        } catch (Exception e) {
            // as the method threw it, a checked exception included: TypeScript catches what Java threw
            throw (E) e;
        }
    }

    /**
     * What made the object of a bean that a factory makes.
     *
     * @param factory The factory
     * @param method The name of its method
     * @param arguments What the method was given
     */
    record Producer(JsBean factory, String method, Object[] arguments) {

        @Override
        public boolean equals(@Nullable Object o) {
            return o instanceof Producer other && factory.equals(other.factory) && method.equals(other.method)
                && Arrays.equals(arguments, other.arguments);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(factory, method) + Arrays.hashCode(arguments);
        }

        @Override
        public String toString() {
            return "Producer[factory=" + factory + ", method=" + method + ", arguments=" + Arrays.toString(arguments) + "]";
        }
    }

    /**
     * A call Micronaut made while it created the bean.
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    record CreationCall(String method, Object[] arguments) {

        @Override
        public boolean equals(@Nullable Object o) {
            return o instanceof CreationCall other && method.equals(other.method) && Arrays.equals(arguments, other.arguments);
        }

        @Override
        public int hashCode() {
            return 31 * method.hashCode() + Arrays.hashCode(arguments);
        }

        @Override
        public String toString() {
            return "CreationCall[method=" + method + ", arguments=" + Arrays.toString(arguments) + "]";
        }
    }

    // Passes on what a method of a data class publishes, after what the method assigned has been read. The signals
    // arrive on the thread of the loop that runs the method.
    record ReadingBack<T>(Subscriber<? super T> subscriber, Runnable read) implements Subscriber<T> {

        @Override
        public void onSubscribe(Subscription subscription) {
            subscriber.onSubscribe(subscription);
        }

        @Override
        public void onNext(T item) {
            read.run();
            subscriber.onNext(item);
        }

        @Override
        public void onError(Throwable failure) {
            read.run();
            subscriber.onError(failure);
        }

        @Override
        public void onComplete() {
            read.run();
            subscriber.onComplete();
        }
    }

    enum NoSubscription implements Subscription {
        INSTANCE;

        @Override
        public void request(long n) {
            // nothing is published but the failure, which needs no request
        }

        @Override
        public void cancel() {
            // nothing is published but the failure, so there is nothing to cancel
        }
    }
}
