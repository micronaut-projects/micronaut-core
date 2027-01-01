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

import io.micronaut.aop.Intercepted;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ExecutableMethod;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * What the Java type generated for a TypeScript class calls: one Java object for the bean, and behind it one
 * JavaScript object for each event loop.
 *
 * <ul>
 * <li>The JavaScript object of a loop is created the first time the bean is called there, from the Java objects the
 * bean was injected with, or ahead of that by {@link #warmUp()}.</li>
 * <li>A call made on an event loop runs at once, on the object of that loop. A call made on any other thread is
 * carried to a loop, the loops taking turns, and a call that returns a value makes that thread wait for it. An event
 * loop does not wait for another to call a bean, which has an object on every loop.</li>
 * <li>An object that TypeScript created and handed to Java is one object, on the loop that created it. A call that
 * another event loop makes is carried there, and that loop waits for what it returns, as it waits for a function
 * that another loop created: Java calls such an object on whichever loop it happens to be on.</li>
 * <li>A JavaScript object does not leave its loop. An argument that belongs to another loop is refused, whether or
 * not that loop happens to be idle, and a result is converted to Java on the loop before it is handed on.</li>
 * <li>A method marked to run on an executor, with {@link #executedOn(String, String...)}, is not carried to a loop
 * when another thread calls it. That thread enters a worker context of the executor and runs the method there
 * itself, on the object the worker has of the bean, so that the method may block.</li>
 * </ul>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public final class JsBean {

    /**
     * What the name of a method of the generated type starts with that calls the method of the same name of the Java
     * class the type extends: what a method the TypeScript class inherits is, and what {@code super.method()}
     * reaches from one it overrides.
     */
    public static final String SUPER_PREFIX = "micronautSuper$";

    /**
     * What the name of a second such method starts with, for a method of the Java class that takes varargs and has
     * overloads that do not: it takes the array, and no other overload has its name.
     */
    static final String SUPER_VARARGS_PREFIX = "micronautSuperVarargs$";

    private static final Logger LOG = LoggerFactory.getLogger(JsBean.class);
    // how the build names the call of an accessor, as JavaScript names the function of one
    private static final String GETTER = "get ";
    private static final String SETTER = "set ";

    // whether the calls go to the class itself, which are those of its static methods, and no object is created
    boolean classOnly;
    // Five fields are read by every thread that calls the bean and may be written after the bean was handed on, by
    // the first call of an object nobody bound and where a factory made the object: objectOnly, single, boundGroup,
    // home and instances. They are volatile or atomic references, and written in an order that shows a reader nothing
    // half done.
    // whether this stands for one object, which JavaScript created on one loop
    volatile boolean objectOnly;
    // whether the bean has one object, on the first loop, because its class extends a Java class: there is one Java
    // object, and what the class does to it is done once
    volatile boolean single;
    // whether that one object is on the loop that creates the bean, and made when it is first called
    volatile boolean whereCreated;
    // whether that object was made
    volatile boolean made;
    // the Java object of the generated type, which the JavaScript object of each loop is told of
    @Nullable Object holder;
    // set once, after what the bean is bound with: a thread that finds the bean bound finds its slots and its loop
    final AtomicReference<@Nullable JsEventLoopGroup> boundGroup = new AtomicReference<>();
    final String module;
    final String exportName;
    final Object[] dependencies;
    // the Java object that implements the methods the framework provides, and their names
    @Nullable Object implementation;
    String[] providedMethods = StringUtils.EMPTY_STRING_ARRAY;
    // those of them the generated type calls itself, with the arguments copied as their types say, by their number
    String[] convertedMethods = StringUtils.EMPTY_STRING_ARRAY;
    @Nullable JsBlockingMethods blockingProvided;
    // how the results of methods that Java runs are copied, by the name of the method, where the class declares a
    // collection of JavaScript
    Map<String, String> resultPlans = Map.of();
    // the views of what methods that Java runs return, by the name of the method, where it hands out data in turn
    final Map<String, ResultView> resultViews = new HashMap<>();
    // the Java object of a class that extends a Java class, and the names of the methods of that class
    @Nullable Object javaObject;
    String[] javaMethods = StringUtils.EMPTY_STRING_ARRAY;
    // the Java object that holds what Micronaut injected into the fields of the class
    @Nullable JsInjectedFields injectedFields;
    // The calls Micronaut made as it created the bean, before the bean had its loops: a method it injects, a method
    // that runs after injection. Written by the thread that creates the bean, and read by the loops once it is bound,
    // or as a scope hands over what it calls while a loop creates the object, as a bean of a request is handed the
    // request: a list that can be read as it is written.
    final List<JsBeanLifecycle.CreationCall> creationCalls = new CopyOnWriteArrayList<>();
    // the Java object of a data class, for what calls one method of it on a JavaScript object created from it
    @Nullable JsDataObject data;
    // the one loop that runs what other threads call, for an object that is not one per loop
    final AtomicReference<@Nullable JsEventLoop> home = new AtomicReference<>();
    // the Java object that runs advice around methods of the class, and the names of those methods
    @Nullable Object advisedBy;
    // the parameters of each overload, by the name of the method
    Map<String, List<Argument<?>[]>> advisedMethods = Map.of();
    // for the object a method of a factory made: the factory, the method and what it was given
    final AtomicReference<JsBeanLifecycle.@Nullable Producer> producer = new AtomicReference<>();

    // whether an application context is creating the bean, which has no loops until it is created
    private boolean initializing;
    // one slot for each loop, written and read by that loop's thread alone
    private volatile @Nullable Value[] instances = new Value[0]; // NOSONAR each slot is its loop's thread's alone; the array is replaced whole, which the volatile write publishes
    // the methods marked to run on an executor, each followed by the name of its executor
    private String[] executedOn = StringUtils.EMPTY_STRING_ARRAY;
    // The object each worker context has of the bean, read and written by the thread that is in the worker. The
    // event loops are known when the bean is bound and have a slot each. A worker is created when it is first
    // needed, and the bean keeps its object here, so that the object goes when the bean does.
    private final AtomicReference<@Nullable Map<JsEventLoop, Value>> workerObjects = new AtomicReference<>();

    /**
     * Creates the bean of a generated type. It cannot be called until it is bound to the event loops, which the
     * application context does as it creates the bean.
     *
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @param dependencies The Java objects the constructor of the class is given, on every loop. A
     *     {@link JsBlockingMethods} is given as a view of its object whose blocking methods return promises.
     */
    public JsBean(String module, String exportName, Object... dependencies) {
        this.module = module;
        this.exportName = exportName;
        this.dependencies = dependencies.clone();
    }

    /**
     * @param group The event loops
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @param dependencies The Java objects the constructor of the class is given, on every loop. A
     *     {@link JsBlockingMethods} is given as a view of its object whose blocking methods return promises.
     */
    public JsBean(JsEventLoopGroup group, String module, String exportName, Object... dependencies) {
        this(module, exportName, dependencies);
        bind(group);
    }

    /**
     * Stands for one JavaScript object that JavaScript created, of a class that is no bean: an object a method
     * returns to Java, or one that TypeScript hands to a Java method. Java is handed an object of the generated type
     * in its place, which calls the JavaScript object on its event loop: at once on that loop, and from a thread that
     * is no event loop by carrying the call there. Another event loop cannot call it, since a JavaScript object does
     * not leave its loop. To be called on the loop's thread.
     *
     * @param object The JavaScript object
     * @param module The absolute path of the module that exports its class
     * @param exportName The name the class is exported with
     * @param javaObject The object of the generated type, which the JavaScript object is told of: it is the Java
     *     object each time the JavaScript object reaches Java again
     * @return What the object of the generated type calls the JavaScript object through
     */
    public static JsBean ofObject(Value object, String module, String exportName, Object javaObject) {
        JsEventLoop loop = JsEventLoop.current();
        JsEventLoopGroup group = loop == null ? null : loop.group();
        if (loop == null || group == null) {
            throw new IllegalStateException("An object of the TypeScript class [" + exportName + "] of [" + module
                + "] is handed to Java on the event loop of an application that created it, and the calling thread is none");
        }
        JsBean bound = new JsBean(module, exportName);
        bound.objectOnly = true;
        bound.bind(group);
        bound.home.set(loop);
        // what another loop is handed in place of the object, whose methods carry each call to its loop
        bound.holder = javaObject;
        bound.hold(loop, object);
        loop.remember(object, javaObject);
        return bound;
    }

    /**
     * Says that an object is what a method of a factory made, or a static method that creates a bean, for the Java
     * type generated for the class. Micronaut
     * calls such a method once and keeps what it returns as a bean, which every event loop then calls. A JavaScript
     * object belongs to the loop that created it, so the one the method made cannot serve them all. The bean is
     * therefore given an object on each loop as a bean written as a class is: a loop that has none calls the method
     * of the factory itself, on the object it has of the factory and with what the method was given.
     *
     * <p>Anything that is not an object TypeScript created, such as data, which is copied, is returned as it is.
     * So is an object of a class that extends a Java class, which is tied to the one Java object it was created
     * with.</p>
     *
     * @param made What the method returned, as Java was handed it
     * @param factory The factory
     * @param method The name of the method
     * @param arguments What the method was given
     * @param <T> The type the method declares
     * @return What the method returned
     */
    public static <T> @Nullable T produced(@Nullable T made, JsBean factory, String method, Object[] arguments) {
        if (made instanceof JsBeanHolder holder && !factory.objectOnly) {
            JsBean bean = holder.micronautJsBean();
            if (bean.objectOnly && bean.javaObject == null && bean.producer.get() == null) {
                bean.holder = made;
                bean.producer.set(new JsBeanLifecycle.Producer(factory, method, arguments.clone()));
                // Every loop has an object of it from now on, as of any bean. In this order a thread that calls the
                // bean meanwhile finds either the one object on its loop, or a bean whose loops each make their own:
                // never one object that has no loop, nor a bean that no factory made.
                bean.objectOnly = false;
                bean.home.set(null);
            }
        }
        return made;
    }

    /**
     * Names the Java object of the generated type. The JavaScript object of each loop is told of it, so that the
     * object reaches Java as the bean it is the object of.
     *
     * @param javaObject The object of the generated type itself
     * @return This bean
     */
    public JsBean holder(Object javaObject) {
        this.holder = javaObject;
        return this;
    }

    // What calls the static methods of a class: the class of each loop stands where the object of a bean does
    static JsBean ofClass(JsEventLoopGroup group, String module, String exportName) {
        JsBean statics = new JsBean(module, exportName);
        statics.classOnly = true;
        statics.bind(group);
        return statics;
    }

    // What calls a method of a data class for Java: the JavaScript object is created from the Java object on the
    // loop that runs the call, and what the method assigned is read back into the Java object
    static JsBean ofData(JsEventLoopGroup group, JsDataObject data, String module, String exportName) {
        JsBean called = new JsBean(module, exportName);
        called.data = data;
        called.bind(group);
        return called;
    }

    /**
     * Names the methods of the class that Java implements: those the framework provides for an abstract class, such
     * as the methods of a declarative client. The JavaScript object of each loop is given them, so that TypeScript
     * calls its own class and reaches the Java implementation.
     *
     * @param implementation The Java object that implements the methods: the object of the generated type itself
     * @param methods The names of the methods
     * @return This bean
     */
    public JsBean provided(Object implementation, String... methods) {
        this.implementation = implementation;
        this.providedMethods = methods.clone();
        return this;
    }

    /**
     * Names the methods the framework implements that are given data, or a list or a map. The generated type calls
     * them itself, as a {@link JsProvidedCalls}, with each argument copied to Java as its type says.
     *
     * @param methods The names of the methods, each at the place of its number
     * @return This bean
     */
    public JsBean converted(String... methods) {
        this.convertedMethods = methods.clone();
        return this;
    }

    /**
     * Names the methods the class declares to return an array, or another collection of JavaScript. Where Java runs one,
     * for the framework implements it or advice runs around it, TypeScript is given a copy of that kind.
     *
     * @param namesAndPlans The name of each method, followed by how its result is copied, see
     *     {@link JsConversions#resultToJs}
     * @return This bean
     */
    public JsBean returning(String... namesAndPlans) {
        Map<String, String> plans = new HashMap<>();
        for (int i = 0; i + 1 < namesAndPlans.length; i += 2) {
            plans.put(namesAndPlans[i], namesAndPlans[i + 1]);
        }
        this.resultPlans = plans;
        return this;
    }

    /**
     * Says that a method the class declares returns a Java object which hands out data in turn, or a promise of one, as a
     * method of a repository returns a page. Where Java runs the method, for the framework implements it or advice runs
     * around it, TypeScript is given a view of that object.
     *
     * @param method The name of the method
     * @param view The number {@link JsBlockingCalls#blockingView} of the generated type knows the returned type by
     * @param items Whether the view is of what is held by the list, the set, the map or the optional that is returned
     * @return This bean
     */
    public JsBean viewing(String method, int view, boolean items) {
        resultViews.put(method, new ResultView(view, items));
        return this;
    }

    /**
     * Names the methods the framework implements that block, as those a repository has of the Java interface it
     * extends. Their declarations say that they return promises: the JavaScript object calls them as it calls the
     * blocking methods of a Java object it is given, off the event loop.
     *
     * @param methods The object of the generated type with those methods
     * @return This bean
     */
    public JsBean providedBlocking(JsBlockingMethods methods) {
        this.blockingProvided = methods;
        return this;
    }

    /**
     * Says that the class extends a Java class. JavaScript cannot extend a Java class: the Java object, of the
     * generated type, is of that class, and the JavaScript object of each loop is tied to it. A method the class
     * inherits, and {@code super.method()} of one it overrides, then run the method of the Java class on the Java
     * object. The generated type has a method for each that calls it, named with {@link #SUPER_PREFIX}.
     *
     * @param javaObject The object of the generated type itself
     * @param methods The names of the methods of the Java class that a class may call or override. Where a name has
     *     an overload that takes varargs, the name followed by {@code /} and the number of parameters of each such
     *     overload, and by {@code #} and that of each other overload, follow: the bridge takes an array there
     * @return This bean
     */
    public JsBean extending(Object javaObject, String... methods) {
        this.javaObject = javaObject;
        this.javaMethods = methods.clone();
        if (!objectOnly) {
            // a bean: Micronaut created the one Java object, and the bean has one JavaScript object tied to it
            single = true;
            JsEventLoopGroup group = boundGroup.get();
            if (group != null && home.get() == null) {
                home.set(group.first());
            }
        }
        JsEventLoop owner = home.get();
        if (objectOnly && owner != null) {
            // an object TypeScript created is there already: it is tied to the Java object that was created for it
            Value object = held(owner);
            if (object != null) {
                owner.extend(object, javaObject, javaMethods);
            }
        }
        return this;
    }

    /**
     * Names the methods of the class that advice runs around. Micronaut puts advice into a Java type that extends
     * the generated one, so a call made by Java is advised. A call made by TypeScript is a call of the JavaScript
     * object, which no Java type stands in front of. The JavaScript object of each loop is therefore given these
     * methods anew: each calls the method of the Java object, where the advice runs and then proceeds to what the
     * class wrote. A call the class makes to itself is advised the same way, as it is in Java.
     *
     * @param javaObject The object of the type that carries the advice: the bean itself
     * @param methods The advised methods
     * @return This bean
     */
    public JsBean advised(Object javaObject, Collection<? extends ExecutableMethod<?, ?>> methods) {
        this.advisedBy = javaObject;
        Map<String, List<Argument<?>[]>> named = new LinkedHashMap<>();
        methods.forEach(method -> named.computeIfAbsent(method.getMethodName(), ignored -> new ArrayList<>()).add(method.getArguments()));
        this.advisedMethods = named;
        return this;
    }

    /**
     * Names the Java object that holds the fields of the class Micronaut injects. The JavaScript object of each loop
     * is assigned what they hold when the loop creates it: after the constructor of the class has run, and before
     * any method is called.
     *
     * @param fields The Java object that holds the fields: the object of the generated type itself
     * @return This bean
     */
    public JsBean injected(JsInjectedFields fields) {
        this.injectedFields = fields;
        return this;
    }

    /**
     * Names methods that are marked to run on an executor, as {@code @ExecuteOn} marks them. Whoever calls such a
     * method is expected to do so on a thread of that executor, as the HTTP server does for a route. The thread then
     * enters a worker context of the executor and runs the method there, where it may block without holding up an
     * event loop. A worker has its own object of the bean, as each event loop has.
     *
     * <p>A call made on an event loop still runs on that loop, as a method of Java runs on the thread that calls
     * it. So does every call where the application has no executor of the name.</p>
     *
     * @param executor The name of the executor
     * @param methods The names of the methods
     * @return This bean
     */
    public JsBean executedOn(String executor, String... methods) {
        String[] marked = Arrays.copyOf(executedOn, executedOn.length + methods.length * 2);
        for (int i = 0; i < methods.length; i++) {
            marked[executedOn.length + i * 2] = methods[i];
            marked[executedOn.length + i * 2 + 1] = executor;
        }
        this.executedOn = marked;
        return this;
    }

    // The worker contexts a call made by a thread that is no event loop runs in, where the method is marked to run
    // on an executor. An object of one loop is called on that loop, and so is a call that is given one.
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    private JsWorkers.@Nullable Pool workers(String method, Object... arguments) {
        String[] marked = executedOn;
        if (marked.length == 0 || home.get() != null) {
            return null;
        }
        for (int i = 0; i < marked.length; i += 2) {
            if (marked[i].equals(method)) {
                for (Object argument : arguments) {
                    if (JsBeanArguments.ownerOf(argument, 0) != null) {
                        return null;
                    }
                }
                return group().workers(marked[i + 1]);
            }
        }
        return null;
    }

    // The object a loop or a worker has of the bean
    @Nullable Value held(JsEventLoop loop) {
        if (loop.isIsolated()) {
            return loop.isolatedBean(this);
        }
        int index = loop.index();
        @Nullable Value[] slots = instances;
        if (index < slots.length) {
            return slots[index];
        }
        Map<JsEventLoop, Value> ofWorkers = workerObjects.get();
        return ofWorkers == null ? null : ofWorkers.get(loop);
    }

    void hold(JsEventLoop loop, @Nullable Value object) {
        if (whereCreated && loop == home.get()) {
            made = object != null;
        }
        if (loop.isIsolated()) {
            loop.holdIsolatedBean(this, object);
            return;
        }
        int index = loop.index();
        @Nullable Value[] slots = instances;
        if (index < slots.length) {
            slots[index] = object;
            return;
        }
        Map<JsEventLoop, Value> ofWorkers = workerObjects.get();
        if (ofWorkers == null) {
            if (object == null) {
                return;
            }
            synchronized (this) {
                ofWorkers = workerObjects.get();
                if (ofWorkers == null) {
                    ofWorkers = new ConcurrentHashMap<>();
                    workerObjects.set(ofWorkers);
                }
            }
        }
        if (object == null) {
            ofWorkers.remove(loop);
        } else {
            ofWorkers.put(loop, object);
        }
    }

    /**
     * Keeps what other threads call on one event loop, so that every call reaches the same JavaScript object. A bean
     * has an object on each loop and its calls are spread over them. The object of a test is one object: what one
     * of its methods leaves in a field, the next one finds.
     *
     * @return This bean
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public JsBean onOneLoop() {
        this.home.set(group().first());
        return this;
    }

    /**
     * Keeps what other threads call in one worker context of an executor, as {@link #onOneLoop()} keeps it on one
     * event loop: for a test that is marked to run on an executor. The test may block there, waiting for Java that
     * calls TypeScript, which an event loop then serves.
     *
     * @param executor The name of the executor. Where the application has none of that name, the bean is kept on the
     *     first event loop.
     * @return This bean
     */
    @SuppressWarnings("resource") // the contexts are the run time's, which closes them
    public JsBean onOneWorker(String executor) {
        JsWorkers.Pool workers = group().workers(executor);
        this.home.set(workers == null ? group().first() : workers.ofTests());
        return this;
    }

    // The loop that runs a call made by a thread that is no event loop. A call that is given an object of one loop,
    // which JavaScript created there, runs on that loop: the object cannot go to another.
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    JsEventLoop assigned(Object... arguments) {
        JsEventLoop owner = owner(arguments);
        return owner != null ? owner : group().next();
    }

    // The loop or the worker that has the one object of the bean, or an object it is given
    private @Nullable JsEventLoop owner(Object... arguments) {
        JsEventLoop loop = home.get();
        if (loop != null) {
            return loop;
        }
        for (Object argument : arguments) {
            JsEventLoop owner = JsBeanArguments.ownerOf(argument, 0);
            if (owner != null) {
                return owner;
            }
        }
        return null;
    }

    /**
     * @param loop An event loop
     * @return Whether the one object the bean has lives on another loop than this one
     */
    boolean elsewhere(JsEventLoop loop) {
        JsEventLoop owner = home.get();
        return (objectOnly || single) && owner != null && loop != owner;
    }

    /**
     * Reads a field of the one object of the bean, on its loop, for another loop that holds the bean's Java object.
     * The loop that asks waits, as for a call it carries there.
     *
     * @param member The name of the field
     * @return What the field holds, as it can leave its loop: a value, a Java object or a copy of data
     */
    @Nullable Object readElsewhere(String member) {
        JsEventLoop owner = Objects.requireNonNull(home.get());
        try {
            return JsEventLoop.waitFor(group(), () -> owner.<@Nullable Object>submit(() -> {
                Value value = instance(owner).getMember(member);
                return value == null || value.canExecute() ? null : JsFunctions.leaving(value);
            }));
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    // Whether a call made on a loop runs there: not the call of an object that lives on another loop
    boolean runsOn(JsEventLoop loop) {
        return !(objectOnly || single) || loop == home.get();
    }

    /**
     * @param loop An event loop, on its thread
     * @return The class of the bean as that loop has it, which is what a test names to be given the bean
     */
    public Value type(JsEventLoop loop) {
        return loop.exported(module, exportName);
    }

    /**
     * Gives the bean its event loops. Called once, before the bean is handed to anyone.
     *
     * @param group The event loops
     */
    public void bind(JsEventLoopGroup group) {
        JsEventLoopGroup bound = boundGroup.get();
        if (bound != null) {
            if (bound != group) {
                throw new IllegalStateException("The TypeScript class [" + exportName + "] is already bound to other event loops");
            }
            return;
        }
        instances = new Value[group.size()];
        if (single && home.get() == null) {
            JsEventLoop current = whereCreated ? group.current() : null;
            // a worker is no loop that others carry their calls to
            home.set(current != null && group.loops().contains(current) ? current : whereCreated ? group.next() : group.first());
        }
        boundGroup.set(group);
    }

    /**
     * Says that the bean has one object, on the first event loop, as the class asks with {@link OneObject}: a call
     * from another loop is carried there. To be called before the bean has its loops, as the generated type does.
     *
     * @return This bean
     */
    public JsBean oneObject() {
        if (!objectOnly) {
            single = true;
            JsEventLoopGroup group = boundGroup.get();
            if (group != null && home.get() == null) {
                home.set(group.first());
            }
        }
        return this;
    }

    /**
     * Says that the bean has one object, on the event loop that creates the bean, which makes the object when it is
     * first called: what a bean of a request is. A request is served by one loop, and whatever else has a part in
     * it, a filter, a route that runs on a worker, a bean of another loop, is to find what the others left. So the
     * object is where the request is, and a call from elsewhere is carried there.
     *
     * <p>The object is not made as Micronaut creates the bean, as that of {@link #oneObject()} is. Micronaut creates
     * and destroys a bean of a scope while it holds a lock of the scope, which every other request waits for: a
     * constructor that called a bean on another loop there would wait for a loop that waits for the lock. What
     * Micronaut calls as it creates the bean is kept for the object, and what it calls as it destroys the bean runs
     * as a task of the loop.</p>
     *
     * @return This bean
     */
    public JsBean oneObjectWhereCreated() {
        if (!objectOnly) {
            single = true;
            whereCreated = true;
        }
        return this;
    }

    /**
     * Gives JavaScript the bean on a loop: the object the loop has of it. A bean that has one object, on another
     * loop, is given as its Java object instead, whose methods carry each call to that loop and wait for it.
     *
     * @param loop An event loop, on its thread
     * @return The object of the loop, or the Java object of the bean
     */
    public Object on(JsEventLoop loop) {
        Object standsFor = holder;
        JsEventLoopGroup ofLoop = loop.group();
        if (ofLoop != null && standsFor instanceof BeanCreatedEventListener<?> && boundGroup.get() == null) {
            bindListener(ofLoop);
        }
        bindRegistered();
        JsEventLoopGroup bound = boundGroup.get();
        if (standsFor != null && (elsewhere(loop) || bound != null && loop.group() != bound)) {
            // also a bean of another application context, as a test that starts one is given: its loops are others
            return standsFor;
        }
        return instance(loop);
    }

    /**
     * Calls a method and waits for what it returns.
     *
     * @param method The name of the method
     * @param converter Converts what the method returned to Java, on the loop's thread
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return The converted result
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public <T> @Nullable T call(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        JsEventLoop loop = group(arguments).current();
        if (loop != null && runsOn(loop)) {
            return converter.convert(invoke(loop, method, arguments));
        }
        JsWorkers.Pool workers = loop == null ? workers(method, arguments) : null;
        if (workers != null) {
            // the calling thread is the one that may block: it runs the method itself
            JsEventLoop worker = workers.enter();
            try {
                return JsBeanArguments.leaving(converter.convert(invoke(worker, method, arguments)), exportName, method);
            } finally {
                workers.leave(worker);
            }
        }
        JsEventLoop assigned = assigned(arguments);
        try {
            // what the converter did not copy is a view of a JavaScript object, which the caller cannot be handed
            return JsEventLoop.waitFor(group(), () -> assigned.<@Nullable T>submit(() -> JsBeanArguments.leaving(converter.convert(invoke(assigned, method, arguments)), exportName, method)));
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    /**
     * Calls a method and waits for what it returns, converted to the type the Java method declares. A Java object
     * that passed through JavaScript is returned as it is, and a JavaScript value is converted as GraalJS converts it
     * for a Java method that takes the type. An object of JavaScript converts to a view that reads it, which is only
     * good on the loop: it is refused when the caller is another thread.
     *
     * @param method The name of the method
     * @param type The Java type of the result
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return The converted result
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public <T> @Nullable T call(String method, Class<T> type, Object[] arguments) {
        JsEventLoop loop = group(arguments).current();
        if (loop != null && runsOn(loop)) {
            return JsBeanArguments.convert(invoke(loop, method, arguments), type);
        }
        return call(method, JsBeanArguments.converter(type), arguments);
    }

    /**
     * Gives the arguments of a call of a method with a rest parameter, {@code greet(...names)}: Java has a list or an
     * array of what the parameter takes.
     *
     * @param arguments The arguments, the last of them the list or the array
     * @return The arguments with those of the list one by one
     */
    public static @Nullable Object[] spread(@Nullable Object[] arguments) {
        return JsBeanArguments.spread(arguments);
    }

    /**
     * Marks an argument that holds data, such as a list of objects of a data class, to be copied for JavaScript with
     * what it holds: a collection as an array, a map as a plain object.
     *
     * @param value The argument
     * @return The marked argument, to be given to a call
     */
    public static @Nullable Object copied(@Nullable Object value) {
        return JsBeanArguments.copied(value);
    }

    /**
     * Marks an argument to be copied for JavaScript as the source declares it, where it declares a {@code Map} of
     * JavaScript: Java has one map for it and for an object that is used as one.
     *
     * @param value The argument
     * @param plan What the build knows of the declared type, as {@link JsConversions#copyToJs(JsEventLoop, Object, String)} takes it
     * @return The marked argument, to be given to a call
     */
    public static @Nullable Object copied(@Nullable Object value, String plan) {
        return JsBeanArguments.copied(value, plan);
    }

    /**
     * Gives an argument of a parameter that has a default value in TypeScript. Where Java has none, JavaScript is
     * given {@code undefined}, for which it uses the default.
     *
     * @param value The argument, which may be marked to be copied
     * @return The argument, to be given to a call
     */
    public static Object orDefault(@Nullable Object value) {
        return JsBeanArguments.orDefault(value);
    }

    /**
     * Marks an argument to be handed to JavaScript as the Java object it is. A method of TypeScript that declares a
     * Java exception, as an error handler declares a {@code Throwable}, is given the exception and not the error of
     * JavaScript it may stand for.
     *
     * @param value The argument
     * @return The marked argument, to be given to a call
     */
    public static @Nullable Object asJava(@Nullable Object value) {
        return JsBeanArguments.asJava(value);
    }

    /**
     * Calls a method that returns nothing, and waits for it to return.
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    public void callVoid(String method, Object[] arguments) {
        if (boundGroup.get() == null && initializing) {
            // called by a listener that is told of the bean before Micronaut has created it
            creationCalls.add(new JsBeanLifecycle.CreationCall(method, arguments.clone()));
            return;
        }
        call(method, JsBeanLifecycle.NOTHING, arguments);
    }

    // Reports what fails later and nobody waits for, as the loop that it fails on reports it if there is one
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    private static void reported(CompletableFuture<?> result, JsEventLoop otherwise) {
        result.whenComplete((ignored, failure) -> {
            if (failure != null) {
                JsEventLoop loop = JsEventLoop.current();
                (loop == null ? otherwise : loop).uncaught(failure);
            }
        });
    }

    /**
     * Calls a method that returns a promise where the Java method it implements returns nothing, as an {@code async}
     * {@code run} of a {@code Runnable} does, and waits for the promise to settle: to Java the work is done once the
     * method returns, and a method that fails throws. An event loop or a worker of the application cannot wait for a
     * promise that only it can settle, nor can another application that is called by such a loop, which waits for it:
     * the call goes on, and what fails later is reported as an uncaught error.
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public void callVoidWaited(String method, Object[] arguments) {
        if (boundGroup.get() == null && initializing) {
            callVoid(method, arguments);
            return;
        }
        JsEventLoopGroup loops = group(arguments);
        if (loops.isHeldByCallingThread()) {
            // the engine would report the rejection of a promise that nothing handles, but not the failure of a stage
            // of Java that the method hands back
            call(method, value -> {
                JsEventLoop loop = Objects.requireNonNull(JsEventLoop.current());
                reported(loop.toCompletableFuture(value, JsBeanLifecycle.NOTHING), loop);
                return null;
            }, arguments);
        } else if (loops.isNeededByItself()) {
            // not even for the method to begin: the worker it runs in can be the one that waits
            reported(callAsync(method, JsBeanLifecycle.NOTHING, arguments), loops.loops().getFirst());
        } else {
            callWaited(method, JsBeanLifecycle.NOTHING, arguments);
        }
    }

    /**
     * Says that an application context is creating the bean and has injected it. The bean is given its event loops
     * when it is created. Until then a call that returns nothing is kept as what Micronaut calls is kept, and made
     * on the object of every loop: a listener for beans that are initialized may configure the bean that way.
     */
    public void initializing() {
        this.initializing = true;
    }

    /**
     * Calls a method that Micronaut calls while it creates the bean: one it injects, or one marked to run after
     * injection. A bean has an object on every loop, and none while Micronaut creates it: the loops are given to it
     * afterwards. Until then the call is kept, and every loop makes it on its object as it creates the object, after
     * the fields. {@link #created(boolean)} then creates the objects, so that a method that fails there fails the bean.
     *
     * <p>A bean that has its loops already, as the object of a test has, is called at once. A thread that is no
     * event loop waits for the method, and for the promise it returns if it returns one.</p>
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    public void callDuringCreation(String method, Object[] arguments) {
        JsBeanLifecycle.callDuringCreation(this, method, arguments);
    }

    /**
     * Finishes the creation of a bean that Micronaut called methods of while it created it: every event loop creates
     * its object now, and with it makes those calls. A bean of one object creates it now in any case. A method that throws, or returns a promise that is rejected,
     * fails the bean as it fails a Java bean. To be called once the bean has its loops, by whoever gave it them.
     *
     * <p>A thread that is no event loop waits for every loop. An event loop waits for no other, nor for a promise only it
     * can settle: what fails later, or on another loop, is logged. It creates its own object now where no lock is held,
     * and otherwise once it has done what it is doing, or as the bean is called.</p>
     *
     * @param locked Whether Micronaut holds a lock as it creates the bean, at which another loop may wait
     */
    public void created(boolean locked) {
        JsBeanLifecycle.created(this, locked);
    }

    /**
     * Tells the bean that Micronaut has injected its fields. While the bean is created that changes nothing: every
     * loop reads the fields as it creates its object. Later it does: Micronaut injects a bean again when it
     * refreshes it, or when something the bean depends on was built again, and the JavaScript objects the loops have
     * by then are assigned what the fields hold now. A thread that is no event loop waits until every loop has done
     * so. An event loop assigns to its own object and does not wait for the others.
     */
    public void fieldsInjected() {
        JsBeanLifecycle.fieldsInjected(this);
    }

    /**
     * Calls a method that returns a promise of nothing, and waits for the promise to settle. It is how a thread that
     * takes no result back, such as the one JUnit calls a test on, sees an {@code async} method end or fail.
     *
     * @param method The name of the method
     * @param arguments The arguments
     * @throws IllegalStateException On an event loop, which would wait for work only it can do
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public void callAwaited(String method, Object[] arguments) {
        if (group(arguments).current() != null) {
            throw new IllegalStateException("The method [" + method + "] of the TypeScript class [" + exportName + "] of [" + module
                + "] is waited for, which an event loop cannot do: it is called by a thread of its own, such as the one a test runs on");
        }
        try {
            callAsync(method, JsBeanLifecycle.NOTHING, arguments).join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            if (cause != null) {
                throw JsExceptions.sneak(cause);
            }
            throw e;
        }
    }

    /**
     * Calls a method that returns a promise where the Java method it implements returns the value, and waits for
     * the promise to settle. A Java method that may block, as one that fetches something, is declared to TypeScript
     * as one that returns a promise; Java calls it for the value, on a thread that may wait.
     *
     * @param method The name of the method
     * @param type The Java type of the result
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return What the promise settled with, converted
     * @throws IllegalStateException On an event loop, which would wait for work only it can do, or for a call that an
     *     event loop of the application waits for
     */
    public <T> @Nullable T callWaited(String method, Class<T> type, Object[] arguments) {
        return callWaited(method, JsBeanArguments.converter(type), arguments);
    }

    /**
     * Calls a method that returns a promise where the Java method it implements returns the value, and waits for
     * the promise to settle.
     *
     * @param method The name of the method
     * @param converter Converts what the promise settled with to Java, on the loop's thread
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return The converted result
     * @throws IllegalStateException On an event loop, which would wait for work only it can do, or for a call that an
     *     event loop of the application waits for
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public <T> @Nullable T callWaited(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        if (group(arguments).isNeededByItself()) {
            throw new IllegalStateException("The method [" + method + "] of the TypeScript class [" + exportName + "] of [" + module
                + "] returns a promise, and the Java method it implements returns the value: the caller waits for it, which an event loop cannot do, nor what is called while an event loop waits for it. "
                + "Java calls such a method on a thread that may block");
        }
        // The event loop of another application, or a worker of one, runs what it is handed as it waits: it is no thread
        // of the executor, which has its own to go on with the method
        boolean outside = JsEventLoop.current() == null;
        JsWorkers.Pool workers = outside ? workers(method, arguments) : null;
        JsEventLoop owner = outside ? owner(arguments) : null;
        JsWorkerExecutor entered = owner == null ? null : owner.worker();
        Function<JsEventLoop, CompletableFuture<@Nullable T>> call = worker -> worker.toCompletableFuture(invoke(worker, method, arguments), converter);
        try {
            if (workers != null) {
                return workers.waitFor(call);
            }
            if (owner != null && entered != null) {
                return JsWorkers.waitFor(owner, entered, call);
            }
            return JsEventLoop.waitFor(group(), () -> group().awaited(callAsync(method, converter, arguments)));
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    /**
     * Calls a method whose result arrives later, converted as {@link #call(String, Class, Object[])} converts.
     *
     * @param method The name of the method
     * @param type The Java type of the result
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return The converted result, completed on the loop's thread
     */
    public <T> CompletableFuture<@Nullable T> callAsync(String method, Class<T> type, Object[] arguments) {
        return callAsync(method, JsBeanArguments.converter(type), arguments);
    }

    /**
     * Calls a method each time the publisher is subscribed to, with items converted as
     * {@link #call(String, Class, Object[])} converts.
     *
     * @param method The name of the method
     * @param type The Java type of an item
     * @param arguments The arguments
     * @param <T> The Java type of an item
     * @return The publisher. It signals on the loop's thread.
     */
    public <T> Publisher<T> callPublisher(String method, Class<T> type, Object[] arguments) {
        return callPublisher(method, JsBeanArguments.converter(type), arguments);
    }

    /**
     * Calls a method whose result arrives later: one that returns a promise, or is declared {@code async}.
     *
     * @param method The name of the method
     * @param converter Converts what the promise settled with to Java, on the loop's thread
     * @param arguments The arguments
     * @param <T> The Java type of the result
     * @return The converted result, completed on the loop's thread. The caller never waits, whichever thread it is.
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public <T> CompletableFuture<@Nullable T> callAsync(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        // a listener for beans that are created, which may be async, is bound by the event it is told of
        JsEventLoop loop = group(arguments).current();
        // The object of another loop is not called here. What arrives later can still be asked for: the call is
        // carried to the loop of the object, and nobody waits.
        if (loop != null && runsOn(loop)) {
            try {
                return loop.toCompletableFuture(invoke(loop, method, arguments), converter);
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            }
        }
        JsWorkers.Pool workers = loop == null ? workers(method, arguments) : null;
        if (workers != null) {
            // The calling thread starts the method itself in a worker nobody is in. Where every worker is taken the
            // call is left with one of them, since the caller does not wait.
            JsEventLoop worker = workers.tryEnter();
            if (worker == null) {
                JsEventLoop taken = workers.next();
                return taken.submit(() -> taken.toCompletableFuture(invoke(taken, method, arguments), converter)).thenCompose(Function.identity());
            }
            try {
                return worker.toCompletableFuture(invoke(worker, method, arguments), converter);
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            } finally {
                workers.leave(worker);
            }
        }
        JsEventLoop assigned = assigned(arguments);
        return assigned.submit(() -> assigned.toCompletableFuture(invoke(assigned, method, arguments), converter)).thenCompose(Function.identity());
    }

    /**
     * Calls a method each time the publisher is subscribed to, on the loop of the subscribing thread or, from a
     * thread that is no event loop, on the next loop in turn. Nothing runs until then.
     *
     * @param method The name of the method. An async generator is published item by item as items are requested; a
     *     promise or a plain value is the only item.
     * @param converter Converts an item to Java, on the loop's thread
     * @param arguments The arguments
     * @param <T> The Java type of an item
     * @return The publisher. It signals on the loop's thread.
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public <T> Publisher<T> callPublisher(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        return subscriber -> {
            JsEventLoop current = group(arguments).current();
            JsWorkers.Pool workers = current == null ? workers(method, arguments) : null;
            JsEventLoop loop = current != null && runsOn(current) ? current : workers != null ? workers.next() : assigned(arguments);
            loop.resume(JsReactorContext.of(subscriber), () -> {
                Publisher<T> publisher;
                try {
                    publisher = loop.toPublisher(invoke(loop, method, arguments), converter);
                } catch (Exception e) {
                    publisher = failed -> {
                        failed.onSubscribe(JsBeanLifecycle.NoSubscription.INSTANCE);
                        failed.onError(e);
                    };
                }
                JsDataObject copied = data;
                if (copied == null) {
                    publisher.subscribe(subscriber);
                } else {
                    // an async generator runs as its items are asked for: what it has assigned is read with each
                    Value instance = instance(loop);
                    publisher.subscribe(new JsBeanLifecycle.ReadingBack<>(subscriber, () -> JsBeanLifecycle.readBack(this, loop, copied, instance)));
                }
            });
        };
    }

    /**
     * Calls a method that returns nothing on every event loop, on the object each loop has. A caller that is no event
     * loop waits until every loop has run it. An event loop runs its own call at once and does not wait for the
     * others, since a loop never waits for another: a failure on another loop is logged.
     *
     * @param method The name of the method
     * @param arguments The arguments. A JavaScript object is refused by every loop but its own.
     */
    public void callOnEveryLoop(String method, Object[] arguments) {
        // one object is on one loop
        onEveryLoop(method, arguments, objectOnly || single);
    }

    /**
     * Calls a method that returns nothing on the object of every event loop that has created one, as
     * {@link #callOnEveryLoop(String, Object[])} calls it on every loop. It is how a method that runs before the bean
     * is destroyed reaches each object, without a loop creating one to be told that it ends.
     *
     * @param method The name of the method
     * @param arguments The arguments. A JavaScript object is refused by every loop but its own.
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public void callOnEveryObject(String method, Object[] arguments) {
        if (boundGroup.get() == null) {
            // no loop was ever given the bean, so there is no object
            return;
        }
        JsEventLoop owner = home.get();
        if (whereCreated && owner != null) {
            // the scope that destroys the bean holds its lock: the object is told once the lock is free, if it was made
            if (made) {
                JsBeanLifecycle.reportLater(this, method, owner.submit(() -> owner.toCompletableFuture(invoke(owner, method, arguments), JsBeanLifecycle.NOTHING)).thenCompose(Function.identity()));
            }
            return;
        }
        JsEventLoopGroup group = group();
        boolean one = single && owner != null;
        if (group.current() != null) {
            if (one) {
                // the one object is told as it is called: an interceptor that proceeds to the method on another loop waits for it
                call(method, JsBeanLifecycle.NOTHING, arguments);
            } else {
                onEveryLoop(method, arguments, true);
            }
            return;
        }
        awaitDestruction(method, one ? List.of(owner) : group.contexts(), loop -> {
            invoke(loop, method, arguments, !one);
            return JsBeanLifecycle.DONE;
        });
    }

    /**
     * Calls a method whose result arrives later on the object of every event loop that has created one: one that runs
     * before the bean is destroyed. Whoever destroys a bean takes nothing back, so the caller waits, where it is no
     * event loop: what the method awaits would be lost with the loops of an application that stops.
     *
     * @param method The name of the method. What its promises settle with is dropped.
     * @param arguments The arguments. A JavaScript object is refused by every loop but its own.
     * @return A stage that completes when the method has finished on every object, with the first failure if one
     *     failed. For a caller that is no event loop it has finished.
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public CompletableFuture<@Nullable Void> callOnEveryObjectAsync(String method, Object[] arguments) {
        if (boundGroup.get() == null) {
            return CompletableFuture.completedFuture(null);
        }
        JsEventLoop owner = home.get();
        if (whereCreated && owner != null) {
            if (!made) {
                return CompletableFuture.completedFuture(null);
            }
            CompletableFuture<@Nullable Void> told = owner.submit(() -> owner.toCompletableFuture(invoke(owner, method, arguments), JsBeanLifecycle.NOTHING))
                .thenCompose(Function.identity()).<@Nullable Void>thenApply(ignored -> null);
            JsBeanLifecycle.reportLater(this, method, told);
            return told;
        }
        JsEventLoopGroup group = group();
        if (group.current() != null) {
            return onEveryLoopAsync(method, arguments, true);
        }
        awaitDestruction(method, group.contexts(), loop -> settled(loop, invoke(loop, method, arguments, true)));
        return CompletableFuture.completedFuture(null);
    }

    // Whoever destroys the bean may hold a lock that a loop waits for, as the scope of a refreshable bean does
    private void awaitDestruction(String method, List<JsEventLoop> loops, Function<JsEventLoop, CompletableFuture<?>> call) {
        JsLoopsAwaited awaited = new JsLoopsAwaited(group());
        loops.forEach(loop -> awaited.hand(loop, () -> call.apply(loop)));
        try {
            awaited.await(this, method);
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    /**
     * Calls a method whose result arrives later on every event loop, on the object each loop has.
     *
     * @param method The name of the method. What its promises settle with is dropped.
     * @param arguments The arguments. A JavaScript object is refused by every loop but its own.
     * @return A stage that completes when the method has finished on every loop, with the first failure if one
     *     failed. The caller never waits, whichever thread it is.
     */
    public CompletableFuture<@Nullable Void> callOnEveryLoopAsync(String method, Object[] arguments) {
        return onEveryLoopAsync(method, arguments, objectOnly || single);
    }

    /**
     * Creates the JavaScript object of every loop now, so that no request pays for it.
     *
     * @return A stage that completes when every loop has its object
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public CompletableFuture<Void> warmUp() {
        return group().onEveryLoop(this::instance);
    }

    /**
     * @param loop A loop of the group. To be called on its thread.
     * @return The JavaScript object of the bean on that loop
     */
    public Value instance(JsEventLoop loop) {
        return JsBeanLifecycle.create(this, loop, null);
    }

    // On a loop's thread: the call, or nothing where only the loops that have an object are meant and this has none
    private @Nullable Value invoke(JsEventLoop loop, String method, Object[] arguments, boolean existing) {
        // a worker or an isolated test loop is not given an object to be told something every object is told
        return (existing || loop.worker() != null || loop.isIsolated()) && held(loop) == null ? null : invoke(loop, everyLoopMember(loop, method), arguments);
    }

    // The member a method marked @EveryLoop is kept as, where the class has it: the method itself sends a call from
    // JavaScript to every loop through the Java object, and the loops call what it is kept as
    private String everyLoopMember(JsEventLoop loop, String method) {
        // a static method is kept on the class, a method of the object on the prototype
        Value type = loop.exported(module, exportName);
        Value holder = classOnly ? type : type.getMember("prototype");
        String kept = JsEventLoop.EVERY_LOOP_PREFIX + method;
        return holder != null && holder.hasMember(kept) ? kept : method;
    }

    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    private void onEveryLoop(String method, Object[] arguments, boolean existing) {
        JsEventLoopGroup group = group();
        JsEventLoop current = group.current();
        List<CompletableFuture<@Nullable Object>> others = new ArrayList<>();
        for (JsEventLoop loop : group.contexts()) {
            if (loop != current) {
                others.add(loop.<@Nullable Object>submit(() -> {
                    invoke(loop, method, arguments, existing);
                    return null;
                }));
            }
        }
        if (current != null) {
            for (CompletableFuture<@Nullable Object> other : others) {
                other.whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        LOG.warn("The call of [{}.{}] failed on another event loop", exportName, method, JsEventLoop.unwrap(failure));
                    }
                });
            }
            invoke(current, method, arguments, existing);
            return;
        }
        try {
            CompletableFuture.allOf(others.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException e) {
            throw JsBeanArguments.rethrow(e);
        }
    }

    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    private CompletableFuture<@Nullable Void> onEveryLoopAsync(String method, Object[] arguments, boolean existing) {
        JsEventLoopGroup group = group();
        JsEventLoop current = group.current();
        List<CompletableFuture<Object>> finished = new ArrayList<>();
        for (JsEventLoop loop : group.contexts()) {
            if (loop == current) {
                try {
                    finished.add(settled(loop, invoke(loop, method, arguments, existing)));
                } catch (Exception e) {
                    finished.add(CompletableFuture.failedFuture(e));
                }
            } else {
                finished.add(loop.submit(() -> settled(loop, invoke(loop, method, arguments, existing))).thenCompose(Function.identity()));
            }
        }
        return CompletableFuture.allOf(finished.toArray(CompletableFuture[]::new));
    }

    private static CompletableFuture<Object> settled(JsEventLoop loop, @Nullable Value result) {
        return result == null ? CompletableFuture.completedFuture(null) : loop.toCompletableFuture(result, JsBeanLifecycle.NOTHING);
    }

    private JsEventLoopGroup group(Object[] arguments) {
        if (boundGroup.get() == null && arguments.length == 1 && JsBeanArguments.unwrapCopied(arguments[0]) instanceof BeanCreatedEvent<?> event) {
            listening(event);
        }
        return group();
    }

    /**
     * Gives a listener for beans that are created its event loops, before the Java class it extends handles the event:
     * what that class calls may be a method of the JavaScript object.
     *
     * @param event The event the listener is told of
     */
    @UsedByGeneratedCode
    public void listening(BeanCreatedEvent<?> event) {
        if (boundGroup.get() == null) {
            bindListener(event.getSource().getBean(JsRuntime.class).group());
        }
    }

    // A listener for beans that are created is told of no other such listener, so nobody gave it its loops as it was
    // created: it has them from the first event it is told of, or from the loop it is given to before
    private void bindListener(JsEventLoopGroup group) {
        boolean bound = false;
        synchronized (this) {
            if (boundGroup.get() == null) {
                bind(group);
                bound = true;
            }
        }
        if (bound) {
            // waits for the loops, any of which may be binding the bean too: not while it holds the lock
            created(true);
        }
    }

    // Gives a bean its loops as it is first called, where its context tells no listener of the beans it creates
    private boolean bindRegistered() {
        Object standsFor = holder;
        if (standsFor == null || initializing || classOnly || objectOnly || boundGroup.get() != null) {
            return false;
        }
        JsRuntime.Registered registered = JsRuntime.registered(standsFor);
        if (registered == null) {
            return false;
        }
        boolean bound = false;
        synchronized (this) {
            if (boundGroup.get() == null) {
                if (standsFor instanceof Intercepted) {
                    advised(standsFor, registered.definition().getExecutableMethods());
                }
                bind(registered.group());
                bound = true;
            }
        }
        if (bound) {
            // waits for the loops, any of which may be binding the bean too: not while it holds the lock
            created(true);
        }
        return true;
    }

    JsEventLoopGroup group() {
        JsEventLoopGroup group = boundGroup.get();
        if (group == null && bindRegistered()) {
            group = boundGroup.get();
        }
        if (group == null) {
            // An object Java created outside an application context, as an introspection creates the builder of a
            // class. A bean has its loops before anyone calls it. Created on an event loop, the object is one of
            // that loop, as an object JavaScript creates is: other loops carry their calls to it.
            JsEventLoop loop = initializing ? null : JsEventLoop.current();
            JsEventLoopGroup current = loop == null ? null : loop.group();
            if (loop != null && current != null && !classOnly) {
                synchronized (this) {
                    // two loops may be handed the object before either has called it: it is the object of the first
                    JsEventLoopGroup bound = boundGroup.get();
                    if (bound != null) {
                        return bound;
                    }
                    single = true;
                    home.set(loop);
                    bind(current);
                }
                return current;
            }
            if (initializing) {
                // a listener for beans that are initialized, told of the bean before Micronaut has created it
                throw new IllegalStateException("The TypeScript class [" + exportName + "] of [" + module + "] is still being created and has no objects yet: "
                    + "a listener for beans that are initialized may call a method that returns nothing, which every event loop makes on its object "
                    + "once the bean is created, but not one that returns a value");
            }
            throw new IllegalStateException("The TypeScript class [" + exportName + "] of [" + module + "] has no event loops: an application context gives a bean its loops, "
                + "and this object was created without one");
        }
        return group;
    }

    Value invoke(JsEventLoop loop, String method, Object[] arguments) {
        @Nullable Object[] given = JsBeanArguments.prepared(loop, exportName, method, arguments);
        Value instance = instance(loop);
        Value result;
        if (method.startsWith(GETTER)) {
            // a property that TypeScript writes as an accessor: Java calls a method, and the property is read. One
            // the object does not have is undefined, as JavaScript reads it.
            Value property = instance.getMember(method.substring(GETTER.length()));
            result = property != null ? property : loop.undefined();
        } else if (method.startsWith(SETTER)) {
            instance.putMember(method.substring(SETTER.length()), given.length > 0 ? given[0] : null);
            result = Value.asValue(null);
        } else if (advisedMethods.containsKey(method)) {
            // the advice has run and proceeds: to what the class wrote, and not to the call of Java it was given
            result = loop.inherited(instance, method, given);
        } else {
            result = instance.invokeMember(method, given);
        }
        JsDataObject copied = data;
        if (copied != null) {
            // What the method assigned, as far as it has run. A method that returns a promise goes on after it
            // returned: what it has assigned by the time the promise settles is read before anyone is told.
            JsBeanLifecycle.readBack(this, loop, copied, instance);
            if (!result.isHostObject() && result.canInvokeMember("then")) {
                ProxyExecutable settled = ignored -> {
                    JsBeanLifecycle.readBack(this, loop, copied, instance);
                    return null;
                };
                result.invokeMember("then", settled, settled);
            }
        }
        return result;
    }

    static RuntimeException rethrow(CompletionException e) {
        return JsBeanArguments.rethrow(e);
    }

    /**
     * The view of what a method returns.
     *
     * @param view The number of the view
     * @param items Whether it is of what the returned object holds
     */
    record ResultView(int view, boolean items) {

        // What is handed to JavaScript for what Java returned: a description of the view, which the loop makes it of
        @Nullable Object of(JsBlockingCalls calls, @Nullable Object returned) {
            return returned == null ? null : JsBlockingMethods.viewedResult(calls, view, items, returned);
        }
    }
}
