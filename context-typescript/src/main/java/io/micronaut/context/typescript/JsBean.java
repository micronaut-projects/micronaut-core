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

import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.proxy.InterceptedBeanProxy;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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

    private static final Logger LOG = LoggerFactory.getLogger(JsBean.class);

    private static final PolyglotValueConverter<Object> NOTHING = value -> null;
    // how the build names the call of an accessor, as JavaScript names the function of one
    private static final String GETTER = "get ";
    private static final String SETTER = "set ";
    // what the module micronaut defines once a class has a parameter that a schema checks: it replaces the methods
    private static final String CHECKS_FUNCTION = "__micronautChecks";

    // whether the calls go to the class itself, which are those of its static methods, and no object is created
    private boolean classOnly;
    // Five fields are read by every thread that calls the bean and may be written after the bean was handed on, by
    // the first call of an object nobody bound and where a factory made the object: objectOnly, single, boundGroup,
    // home and instances. They are volatile, and written in an order that shows a reader nothing half done.
    // whether this stands for one object, which JavaScript created on one loop
    private volatile boolean objectOnly;
    // whether the bean has one object, on the first loop, because its class extends a Java class: there is one Java
    // object, and what the class does to it is done once
    private volatile boolean single;
    // whether that one object is on the loop that creates the bean, and made when it is first called
    private volatile boolean whereCreated;
    // whether that object was made
    private volatile boolean made;
    // the Java object of the generated type, which the JavaScript object of each loop is told of
    private @Nullable Object holder;
    // set once, after what the bean is bound with: a thread that finds the bean bound finds its slots and its loop
    private volatile @Nullable JsEventLoopGroup boundGroup;
    // whether an application context is creating the bean, which has no loops until it is created
    private boolean initializing;
    private final String module;
    private final String exportName;
    private final Object[] dependencies;
    // the Java object that implements the methods the framework provides, and their names
    private @Nullable Object implementation;
    private String[] providedMethods = StringUtils.EMPTY_STRING_ARRAY;
    // those of them the generated type calls itself, with the arguments copied as their types say, by their number
    private String[] convertedMethods = StringUtils.EMPTY_STRING_ARRAY;
    private @Nullable JsBlockingMethods blockingProvided;
    // the Java object of a class that extends a Java class, and the names of the methods of that class
    private @Nullable Object javaObject;
    private String[] javaMethods = StringUtils.EMPTY_STRING_ARRAY;
    // the Java object that holds what Micronaut injected into the fields of the class
    private @Nullable JsInjectedFields injectedFields;
    // The calls Micronaut made as it created the bean, before the bean had its loops: a method it injects, a method
    // that runs after injection. Written by the thread that creates the bean, and read by the loops once it is bound,
    // or as a scope hands over what it calls while a loop creates the object, as a bean of a request is handed the
    // request: a list that can be read as it is written.
    private final List<CreationCall> creationCalls = new java.util.concurrent.CopyOnWriteArrayList<>();
    // the Java object of a data class, for what calls one method of it on a JavaScript object created from it
    private @Nullable JsDataObject data;
    // the one loop that runs what other threads call, for an object that is not one per loop
    private volatile @Nullable JsEventLoop home;
    // one slot for each loop, written and read by that loop's thread alone
    private volatile @Nullable Value[] instances = new Value[0];
    // the methods marked to run on an executor, each followed by the name of its executor
    private String[] executedOn = StringUtils.EMPTY_STRING_ARRAY;
    // the Java object that runs advice around methods of the class, and the names of those methods
    private @Nullable Object advisedBy;
    // the parameters of each overload, by the name of the method
    private Map<String, List<Argument<?>[]>> advisedMethods = Map.of();
    // for the object a method of a factory made: the factory, the method and what it was given
    private volatile @Nullable Producer producer;
    // The object each worker context has of the bean, read and written by the thread that is in the worker. The
    // event loops are known when the bean is bound and have a slot each. A worker is created when it is first
    // needed, and the bean keeps its object here, so that the object goes when the bean does.
    private volatile @Nullable Map<JsEventLoop, Value> workerObjects;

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
        bound.home = loop;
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
            if (bean.objectOnly && bean.javaObject == null && bean.producer == null) {
                bean.holder = made;
                bean.producer = new Producer(factory, method, arguments.clone());
                // Every loop has an object of it from now on, as of any bean. In this order a thread that calls the
                // bean meanwhile finds either the one object on its loop, or a bean whose loops each make their own:
                // never one object that has no loop, nor a bean that no factory made.
                bean.objectOnly = false;
                bean.home = null;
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
            JsEventLoopGroup group = boundGroup;
            if (group != null && home == null) {
                home = group.first();
            }
        }
        JsEventLoop owner = home;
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

    // On a loop's thread: what a call of an advised method does where TypeScript makes it. The method of the Java
    // object is called as the engine calls any, and what comes back is what TypeScript has for it.
    private void advise(JsEventLoop loop, Value instance) {
        Object advice = advisedBy;
        if (advice == null || advisedMethods.isEmpty()) {
            return;
        }
        Value host = loop.context().asValue(advice);
        advisedMethods.forEach((name, overloads) -> {
            Value method = host.getMember(name);
            if (method != null && method.canExecute() && loop.inherits(instance, name)) {
                instance.putMember(name, advice(loop, method, overloads));
            }
        });
    }

    private static ProxyExecutable advice(JsEventLoop loop, Value method, List<Argument<?>[]> overloads) {
        return given -> {
            Value result;
            try {
                result = method.execute(passed(loop, given, parametersFor(overloads, given.length)));
            } catch (org.graalvm.polyglot.PolyglotException e) {
                if (e.isHostException()) {
                    throw JsExceptions.sneak(e.asHostException());
                }
                throw e;
            }
            return result.isHostObject() ? JsConversions.dataToJs(loop, result.asHostObject()) : result;
        };
    }

    // The parameters of the overload a call goes to: the one that takes as many arguments as were given, or else the
    // first whose defaults or rest parameter take them. The engine then chooses the Java method by what it is given.
    private static Argument<?>[] parametersFor(List<Argument<?>[]> overloads, int given) {
        Argument<?>[] fits = null;
        for (Argument<?>[] parameters : overloads) {
            if (parameters.length == given) {
                return parameters;
            }
            if (fits == null && takes(parameters, given)) {
                fits = parameters;
            }
        }
        return fits != null ? fits : overloads.get(0);
    }

    // Whether the last parameter of a method is the one a rest parameter of TypeScript is
    private static boolean collects(Argument<?>[] parameters) {
        Argument<?> last = parameters.length == 0 ? null : parameters[parameters.length - 1];
        return last != null && !last.isNullable() && (last.getType().isArray() || Collection.class.isAssignableFrom(last.getType()));
    }

    // Whether a method takes a number of arguments: those it does not take are what TypeScript left out, which have
    // defaults, and those beyond its parameters are what a rest parameter takes
    private static boolean takes(Argument<?>[] parameters, int given) {
        int count = parameters.length;
        boolean collects = collects(parameters);
        int fixed = collects ? count - 1 : count;
        return !(given < fixed && !parameters[given].isNullable() || given > count && !collects);
    }

    // The arguments of a call as the Java method takes them: it has one parameter for what a rest parameter takes, and
    // takes every argument
    private static Object[] passed(JsEventLoop loop, Value[] given, Argument<?>[] parameters) {
        int count = parameters.length;
        boolean collects = collects(parameters);
        int fixed = collects ? count - 1 : count;
        if (!takes(parameters, given.length)) {
            return given;
        }
        if (given.length == count) {
            Value value = collects ? given[count - 1] : null;
            if (value == null || value.isNull() || value.hasArrayElements() || value.isHostObject()) {
                return given;
            }
        }
        // what TypeScript leaves out is null to Java, for which the method uses its default
        Object[] passed = new Object[count];
        System.arraycopy(given, 0, passed, 0, Math.min(given.length, fixed));
        if (collects) {
            Value rest = loop.newArray();
            for (int i = fixed; i < given.length; i++) {
                rest.setArrayElement(i - fixed, given[i]);
            }
            passed[fixed] = rest;
        }
        return passed;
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
        String[] marked = java.util.Arrays.copyOf(executedOn, executedOn.length + methods.length * 2);
        for (int i = 0; i < methods.length; i++) {
            marked[executedOn.length + i * 2] = methods[i];
            marked[executedOn.length + i * 2 + 1] = executor;
        }
        this.executedOn = marked;
        return this;
    }

    // The worker contexts a call made by a thread that is no event loop runs in, where the method is marked to run
    // on an executor. An object of one loop is called on that loop, and so is a call that is given one.
    private JsWorkers.@Nullable Pool workers(String method, Object... arguments) {
        String[] marked = executedOn;
        if (marked.length == 0 || home != null) {
            return null;
        }
        for (int i = 0; i < marked.length; i += 2) {
            if (marked[i].equals(method)) {
                for (Object argument : arguments) {
                    if (ownerOf(argument, 0) != null) {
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
        Map<JsEventLoop, Value> ofWorkers = workerObjects;
        return ofWorkers == null ? null : ofWorkers.get(loop);
    }

    private void hold(JsEventLoop loop, @Nullable Value object) {
        if (whereCreated && loop == home) {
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
        Map<JsEventLoop, Value> ofWorkers = workerObjects;
        if (ofWorkers == null) {
            if (object == null) {
                return;
            }
            synchronized (this) {
                ofWorkers = workerObjects;
                if (ofWorkers == null) {
                    ofWorkers = new ConcurrentHashMap<>();
                    workerObjects = ofWorkers;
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
    public JsBean onOneLoop() {
        this.home = group().first();
        return this;
    }

    // The loop that runs a call made by a thread that is no event loop. A call that is given an object of one loop,
    // which JavaScript created there, runs on that loop: the object cannot go to another.
    private JsEventLoop assigned(Object... arguments) {
        JsEventLoop loop = home;
        if (loop != null) {
            return loop;
        }
        for (Object argument : arguments) {
            JsEventLoop owner = ownerOf(argument, 0);
            if (owner != null) {
                return owner;
            }
        }
        return group().next();
    }

    // The loop of the object an argument is or holds, if it is or holds one that JavaScript created on a loop
    private static @Nullable JsEventLoop ownerOf(@Nullable Object argument, int depth) {
        if (argument instanceof JsBeanHolder given) {
            JsBean bean = given.micronautJsBean();
            return bean.objectOnly ? bean.home : null;
        }
        if (argument instanceof Copied marked) {
            return ownerOf(marked.value(), depth);
        }
        if (depth > 4) {
            return null;
        }
        if (argument instanceof java.util.Optional<?> optional) {
            return ownerOf(optional.orElse(null), depth + 1);
        }
        java.util.Collection<?> held = argument instanceof java.util.Collection<?> collection ? collection
            : argument instanceof java.util.Map<?, ?> map ? map.values() : List.of();
        for (Object element : held) {
            JsEventLoop owner = ownerOf(element, depth + 1);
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
        JsEventLoop owner = home;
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
        JsEventLoop owner = Objects.requireNonNull(home);
        try {
            return JsEventLoop.waitFor(owner.submit(() -> {
                Value value = instance(owner).getMember(member);
                return value == null || value.canExecute() ? null : JsFunctions.leaving(value);
            }));
        } catch (CompletionException e) {
            throw rethrow(e);
        }
    }

    // Whether a call made on a loop runs there: not the call of an object that lives on another loop
    private boolean runsOn(@Nullable JsEventLoop loop) {
        return loop != null && (!(objectOnly || single) || loop == home);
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
        JsEventLoopGroup bound = boundGroup;
        if (bound != null) {
            if (bound != group) {
                throw new IllegalStateException("The TypeScript class [" + exportName + "] is already bound to other event loops");
            }
            return;
        }
        instances = new Value[group.size()];
        if (single && home == null) {
            JsEventLoop current = whereCreated ? group.current() : null;
            // a worker is no loop that others carry their calls to
            home = current != null && group.loops().contains(current) ? current : whereCreated ? group.next() : group.first();
        }
        boundGroup = group;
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
            JsEventLoopGroup group = boundGroup;
            if (group != null && home == null) {
                home = group.first();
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
        JsEventLoopGroup bound = boundGroup;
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
                return leaving(converter.convert(invoke(worker, method, arguments)), method);
            } finally {
                workers.leave(worker);
            }
        }
        JsEventLoop assigned = assigned(arguments);
        try {
            // what the converter did not copy is a view of a JavaScript object, which the caller cannot be handed
            return JsEventLoop.waitFor(assigned.submit(() -> leaving(converter.convert(invoke(assigned, method, arguments)), method)));
        } catch (CompletionException e) {
            throw rethrow(e);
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
    public <T> @Nullable T call(String method, Class<T> type, Object[] arguments) {
        JsEventLoop loop = group(arguments).current();
        if (loop != null && runsOn(loop)) {
            return convert(invoke(loop, method, arguments), type);
        }
        return call(method, converter(type), arguments);
    }

    /**
     * Gives the arguments of a call of a method with a rest parameter, {@code greet(...names)}: Java has a list or an
     * array of what the parameter takes.
     *
     * @param arguments The arguments, the last of them the list or the array
     * @return The arguments with those of the list one by one
     */
    public static @Nullable Object[] spread(@Nullable Object[] arguments) {
        int fixed = arguments.length - 1;
        @Nullable Object[] rest = switch (arguments[fixed]) {
            case null -> ArrayUtils.EMPTY_OBJECT_ARRAY;
            case Collection<?> values -> values.toArray();
            case Object[] values -> values;
            case int[] values -> Arrays.stream(values).boxed().toArray();
            case long[] values -> Arrays.stream(values).boxed().toArray();
            case double[] values -> Arrays.stream(values).boxed().toArray();
            default -> new Object[] {arguments[fixed]};
        };
        @Nullable Object[] spread = Arrays.copyOf(arguments, fixed + rest.length, Object[].class);
        System.arraycopy(rest, 0, spread, fixed, rest.length);
        return spread;
    }

    /**
     * Marks an argument that holds data, such as a list of objects of a data class, to be copied for JavaScript with
     * what it holds: a collection as an array, a map as a plain object.
     *
     * @param value The argument
     * @return The marked argument, to be given to a call
     */
    public static @Nullable Object copied(@Nullable Object value) {
        return value == null ? null : new Copied(value, null);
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
        return value == null ? null : new Copied(value, plan);
    }

    /**
     * Gives an argument of a parameter that has a default value in TypeScript. Where Java has none, JavaScript is
     * given {@code undefined}, for which it uses the default.
     *
     * @param value The argument, which may be marked to be copied
     * @return The argument, to be given to a call
     */
    public static Object orDefault(@Nullable Object value) {
        return value == null || value instanceof JsBlockingMethods blocking && blocking.target() == null ? Absent.ABSENT : value;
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
        return value == null ? null : new Kept(value);
    }

    /**
     * Calls a method that returns nothing, and waits for it to return.
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    public void callVoid(String method, Object[] arguments) {
        if (boundGroup == null && initializing) {
            // called by a listener that is told of the bean before Micronaut has created it
            creationCalls.add(new CreationCall(method, arguments.clone()));
            return;
        }
        call(method, NOTHING, arguments);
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
     * the fields. {@link #created()} then creates the objects, so that a method that fails there fails the bean.
     *
     * <p>A bean that has its loops already, as the object of a test has, is called at once. A thread that is no
     * event loop waits for the method, and for the promise it returns if it returns one.</p>
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    public void callDuringCreation(String method, Object[] arguments) {
        if (boundGroup == null || whereCreated && !made) {
            // also what a scope calls once it has created the bean, as a bean of a request is handed the request
            creationCalls.add(new CreationCall(method, arguments.clone()));
            return;
        }
        JsEventLoop loop = group().current();
        if (loop == null) {
            callAwaited(method, arguments);
            return;
        }
        if (!runsOn(loop)) {
            // the one object of the bean is on another loop, which makes the call; this loop does not wait for it
            JsEventLoop owner = assigned(arguments);
            reportLater(method, owner.submit(() -> owner.toCompletableFuture(invoke(owner, method, arguments), NOTHING)).thenCompose(Function.identity()));
            return;
        }
        // an event loop cannot wait for a promise that only it can settle
        reportLater(method, loop.toCompletableFuture(invoke(loop, method, arguments), NOTHING));
    }

    /**
     * Finishes the creation of a bean that Micronaut called methods of while it created it: every event loop creates
     * its object now, and with it makes those calls. A bean of one object creates it now in any case. A method that throws, or returns a promise that is rejected,
     * fails the bean as it fails a Java bean. To be called once the bean has its loops, by whoever gave it them.
     *
     * <p>A thread that is no event loop waits for every loop. An event loop creates its own object and waits for
     * nothing else, since a loop never waits for another or for a promise only it can settle: what fails later, or on
     * another loop, is logged.</p>
     */
    public void created() {
        // a bean of one object creates it now, as a Java bean is constructed: what its constructor does happens as
        // Micronaut creates the bean, in the order it creates them. A bean of an object per loop leaves each loop to
        // create its object as it is first called
        if (classOnly || whereCreated || creationCalls.isEmpty() && !single) {
            return;
        }
        JsEventLoopGroup group = group();
        JsEventLoop current = group.current();
        List<CompletableFuture<Void>> others = new ArrayList<>();
        // a worker makes the calls when it creates its object, which is when it is first called
        for (JsEventLoop loop : group.loops()) {
            if (loop != current && (!single || loop == home)) {
                others.add(loop.submit(() -> {
                    List<CompletableFuture<?>> returned = new ArrayList<>();
                    create(loop, returned);
                    return CompletableFuture.allOf(returned.toArray(CompletableFuture[]::new));
                }).thenCompose(Function.identity()));
            }
        }
        if (current != null) {
            others.forEach(other -> reportLater("the methods called as the bean is created", other));
            if (runsOn(current)) {
                instance(current);
            }
            return;
        }
        try {
            CompletableFuture.allOf(others.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException e) {
            throw rethrow(e);
        }
    }

    /**
     * Tells the bean that Micronaut has injected its fields. While the bean is created that changes nothing: every
     * loop reads the fields as it creates its object. Later it does: Micronaut injects a bean again when it
     * refreshes it, or when something the bean depends on was built again, and the JavaScript objects the loops have
     * by then are assigned what the fields hold now. A thread that is no event loop waits until every loop has done
     * so. An event loop assigns to its own object and does not wait for the others.
     */
    public void fieldsInjected() {
        JsEventLoopGroup group = boundGroup;
        JsInjectedFields injected = injectedFields;
        if (group == null || injected == null) {
            return;
        }
        @Nullable Object[] fields = injected.micronautJsFields();
        JsEventLoop current = group.current();
        List<CompletableFuture<Object>> others = new ArrayList<>();
        for (JsEventLoop loop : group.contexts()) {
            if (loop != current) {
                others.add(loop.submit(() -> {
                    assign(loop, fields);
                    return null;
                }));
            }
        }
        if (current != null) {
            others.forEach(other -> reportLater("the fields injected again", other));
            assign(current, fields);
            return;
        }
        try {
            CompletableFuture.allOf(others.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException e) {
            throw rethrow(e);
        }
    }

    // On a loop's thread: gives the object of the loop, if it has one, what the injected fields hold
    private void assign(JsEventLoop loop, @Nullable Object[] fields) {
        Value instance = held(loop);
        if (instance != null) {
            for (int i = 0; i + 1 < fields.length; i += 2) {
                instance.putMember(String.valueOf(fields[i]), given(loop, fields[i + 1]));
            }
        }
    }

    private void reportLater(String what, CompletableFuture<?> settled) {
        settled.whenComplete((ignored, failure) -> {
            if (failure != null) {
                LOG.warn("[{}] of the TypeScript class [{}] of [{}] failed after the bean was created", what, exportName, module, JsEventLoop.unwrap(failure));
            }
        });
    }

    /**
     * Calls a method that returns a promise of nothing, and waits for the promise to settle. It is how a thread that
     * takes no result back, such as the one JUnit calls a test on, sees an {@code async} method end or fail.
     *
     * @param method The name of the method
     * @param arguments The arguments
     * @throws IllegalStateException On an event loop, which would wait for work only it can do
     */
    public void callAwaited(String method, Object[] arguments) {
        if (group(arguments).current() != null) {
            throw new IllegalStateException("The method [" + method + "] of the TypeScript class [" + exportName + "] of [" + module
                + "] is waited for, which an event loop cannot do: it is called by a thread of its own, such as the one a test runs on");
        }
        try {
            callAsync(method, NOTHING, arguments).join();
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
     * @throws IllegalStateException On an event loop, which would wait for work only it can do
     */
    public <T> @Nullable T callWaited(String method, Class<T> type, Object[] arguments) {
        return callWaited(method, converter(type), arguments);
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
     * @throws IllegalStateException On an event loop, which would wait for work only it can do
     */
    public <T> T callWaited(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        if (group(arguments).current() != null) {
            throw new IllegalStateException("The method [" + method + "] of the TypeScript class [" + exportName + "] of [" + module
                + "] returns a promise, and the Java method it implements returns the value: the caller waits for it, which an event loop cannot do. "
                + "Java calls such a method on a thread that may block");
        }
        try {
            return callAsync(method, converter, arguments).join();
        } catch (CompletionException e) {
            throw rethrow(e);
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
        return callAsync(method, converter(type), arguments);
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
        return callPublisher(method, converter(type), arguments);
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
    public <T> CompletableFuture<T> callAsync(String method, PolyglotValueConverter<T> converter, Object... arguments) {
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
    public <T> Publisher<T> callPublisher(String method, PolyglotValueConverter<T> converter, Object... arguments) {
        return subscriber -> {
            JsEventLoop current = group(arguments).current();
            JsWorkers.Pool workers = current == null ? workers(method, arguments) : null;
            JsEventLoop loop = current != null && runsOn(current) ? current : workers != null ? workers.next() : assigned(arguments);
            loop.execute(() -> {
                Publisher<T> publisher;
                try {
                    publisher = loop.toPublisher(invoke(loop, method, arguments), converter);
                } catch (Exception e) {
                    publisher = failed -> {
                        failed.onSubscribe(JsBean.NoSubscription.INSTANCE);
                        failed.onError(e);
                    };
                }
                JsDataObject copied = data;
                if (copied == null) {
                    publisher.subscribe(subscriber);
                } else {
                    // an async generator runs as its items are asked for: what it has assigned is read with each
                    Value instance = instance(loop);
                    publisher.subscribe(new ReadingBack<>(subscriber, () -> readBack(copied, instance)));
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
    public void callOnEveryObject(String method, Object[] arguments) {
        if (boundGroup == null) {
            // no loop was ever given the bean, so there is no object
            return;
        }
        JsEventLoop owner = home;
        if (whereCreated && owner != null) {
            // the scope that destroys the bean holds its lock: the object is told once the lock is free, if it was made
            if (made) {
                reportLater(method, owner.submit(() -> owner.toCompletableFuture(invoke(owner, method, arguments), NOTHING)).thenCompose(Function.identity()));
            }
            return;
        }
        if (single && owner != null) {
            // the one object is told as it is called: an interceptor that proceeds to the method on another loop waits for it
            call(method, NOTHING, arguments);
            return;
        }
        onEveryLoop(method, arguments, true);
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
    public CompletableFuture<@Nullable Void> callOnEveryObjectAsync(String method, Object[] arguments) {
        if (boundGroup == null) {
            return CompletableFuture.completedFuture(null);
        }
        JsEventLoop owner = home;
        if (whereCreated && owner != null) {
            if (!made) {
                return CompletableFuture.completedFuture(null);
            }
            CompletableFuture<@Nullable Void> told = owner.submit(() -> owner.toCompletableFuture(invoke(owner, method, arguments), NOTHING))
                .thenCompose(Function.identity()).<@Nullable Void>thenApply(ignored -> null);
            reportLater(method, told);
            return told;
        }
        CompletableFuture<@Nullable Void> finished = onEveryLoopAsync(method, arguments, true);
        if (group().current() == null) {
            try {
                finished.join();
            } catch (CompletionException e) {
                throw rethrow(e);
            }
        }
        return finished;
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

    private void onEveryLoop(String method, Object[] arguments, boolean existing) {
        JsEventLoopGroup group = group();
        JsEventLoop current = group.current();
        List<CompletableFuture<Object>> others = new ArrayList<>();
        for (JsEventLoop loop : group.contexts()) {
            if (loop != current) {
                others.add(loop.submit(() -> {
                    invoke(loop, method, arguments, existing);
                    return null;
                }));
            }
        }
        if (current != null) {
            for (CompletableFuture<Object> other : others) {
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
            throw rethrow(e);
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
        return result == null ? CompletableFuture.completedFuture(null) : loop.toCompletableFuture(result, NOTHING);
    }

    /**
     * Creates the JavaScript object of every loop now, so that no request pays for it.
     *
     * @return A stage that completes when every loop has its object
     */
    public CompletableFuture<Void> warmUp() {
        return group().onEveryLoop(this::instance);
    }

    /**
     * @param loop A loop of the group. To be called on its thread.
     * @return The JavaScript object of the bean on that loop
     */
    public Value instance(JsEventLoop loop) {
        return create(loop, null);
    }

    // Creates the object of a loop if it has none. What the methods called at creation return is added to the list,
    // for whoever waits for it; without a list nobody does, and a promise that is rejected is logged.
    private Value create(JsEventLoop loop, @Nullable List<CompletableFuture<?>> returned) {
        Value instance = held(loop);
        if (instance == null && classOnly) {
            instance = loop.exported(module, exportName);
            hold(loop, instance);
        }
        JsDataObject copied = data;
        if (instance == null && copied != null) {
            instance = loop.dataObject(copied);
            hold(loop, instance);
        }
        if (instance == null && holder instanceof InterceptedBeanProxy<?> proxy) {
            // A proxy that stands in front of the bean, as Micronaut gives a refreshable one: the bean behind it is
            // another Java object, with JavaScript objects of its own, and is replaced when it is refreshed. What
            // a class is handed follows it.
            Object standsFor = holder;
            // a method the proxy advises is called through the proxy, which finds the bean behind it itself
            Value host = advisedMethods.isEmpty() ? null : loop.context().asValue(standsFor);
            Map<String, ProxyExecutable> advised = new java.util.HashMap<>();
            instance = loop.following(() -> {
                if (proxy.interceptedTarget() instanceof JsBeanHolder behind && behind != standsFor) {
                    return behind.micronautJsBean().instance(loop);
                }
                throw new IllegalStateException("The proxy of the TypeScript class [" + exportName + "] of [" + module + "] has no bean of the class behind it");
            }, name -> {
                List<Argument<?>[]> overloads = advisedMethods.get(name);
                if (host == null || overloads == null) {
                    return null;
                }
                return advised.computeIfAbsent(name, ignored -> {
                    Value method = host.getMember(name);
                    return method != null && method.canExecute() ? advice(loop, method, overloads) : given -> null;
                });
            });
            hold(loop, instance);
            loop.remember(instance, standsFor);
            return instance;
        }
        Producer made = producer;
        if (instance == null && made != null) {
            // what a method of a factory made: this loop has the method make its own
            Value product = made.factory().invoke(loop, made.method(), made.arguments());
            if (product == null || product.isNull() || !JsEventLoop.isObject(product)) {
                throw new IllegalStateException("The method [" + made.method() + "] of the factory [" + made.factory().exportName + "] of [" + made.factory().module
                    + "] returned an object of the TypeScript class [" + exportName + "] on the event loop the bean was created on, and none on another");
            }
            instance = product;
            hold(loop, instance);
            Object standsFor = holder;
            if (standsFor != null) {
                loop.remember(instance, standsFor);
            }
        }
        if (instance == null && objectOnly) {
            throw new IllegalStateException("An object of the TypeScript class [" + exportName + "] of [" + module
                + "] belongs to the event loop that created it, and is called on another: a JavaScript object does not leave its loop");
        }
        if (instance == null && single && loop != home) {
            throw new IllegalStateException("The TypeScript class [" + exportName + "] of [" + module
                + "] extends a Java class: the bean has one object, on another event loop, which its Java object reaches");
        }
        if (instance == null) {
            Object[] arguments = new Object[dependencies.length];
            for (int i = 0; i < arguments.length; i++) {
                Object dependency = dependencies[i];
                arguments[i] = given(loop, dependency);
            }
            Value type = loop.importModule(module).getMember(exportName);
            if (type == null || !type.canInstantiate()) {
                throw new IllegalStateException("The module [" + module + "] exports no class named [" + exportName + "]");
            }
            if (javaObject != null) {
                // the constructor of the class calls super(), which asks whether the object has a Java object
                loop.creating(type);
            }
            try {
                instance = type.newInstance(arguments);
            } finally {
                loop.creating(null);
            }
            // Kept before the fields are assigned: where Micronaut permits two classes to hold each other, the
            // second finds the object of the first here, and not another one in the making
            hold(loop, instance);
            Object standsFor = holder;
            if (standsFor != null) {
                loop.remember(instance, standsFor);
            }
            Object extended = javaObject;
            if (extended != null) {
                loop.extend(instance, extended, javaMethods);
            }
            JsInjectedFields injected = injectedFields;
            if (injected != null) {
                try {
                    assign(loop, injected.micronautJsFields());
                } catch (Exception e) {
                    // an object that has some of its fields is not handed to anyone
                    hold(loop, null);
                    throw e;
                }
            }
            if (!creationCalls.isEmpty()) {
                try {
                    for (CreationCall call : creationCalls) {
                        CompletableFuture<Object> settled = loop.toCompletableFuture(
                            instance.invokeMember(call.method(), prepared(loop, call.method(), call.arguments())), NOTHING);
                        if (returned != null) {
                            returned.add(settled);
                        } else {
                            reportLater(call.method(), settled);
                        }
                    }
                } catch (Exception e) {
                    // nor is one whose method that runs after injection failed: the next call tries again
                    hold(loop, null);
                    throw e;
                }
            }
            // the methods of a class with a parameter that a schema checks are replaced before the object is handed
            // on: a caller inside JavaScript may call one before the microtask that would replace them has run
            Value checks = loop.context().getBindings("js").getMember(CHECKS_FUNCTION);
            if (checks != null && checks.canExecute()) {
                checks.execute();
            }
            advise(loop, instance);
            Object implemented = implementation;
            if (implemented != null && providedMethods.length > 0) {
                // what Java implements is called there, and the data it returns comes back as TypeScript declares it
                Value host = loop.context().asValue(implemented);
                JsBlockingMethods blocking = blockingProvided;
                Set<String> blockingNames = blocking == null ? Set.of() : blocking.methods().keySet();
                JsBlockingView view = blocking == null ? null : new JsBlockingView(loop, blocking);
                for (String name : providedMethods) {
                    if (view != null && blockingNames.contains(name)) {
                        // a method that blocks runs on a thread that may, and answers with the promise it is declared to return
                        instance.putMember(name, view.getMember(name));
                        continue;
                    }
                    int number = java.util.Arrays.asList(convertedMethods).indexOf(name);
                    if (number >= 0 && implemented instanceof JsProvidedCalls calls) {
                        // what is given is copied on the loop, so that the implementation may read it on any thread
                        instance.putMember(name, (ProxyExecutable) given -> JsConversions.dataToJs(loop, providedCall(calls, number, given)));
                        continue;
                    }
                    Value method = host.getMember(name);
                    if (method != null && method.canExecute()) {
                        instance.putMember(name, (ProxyExecutable) given -> {
                            Value result = method.execute((Object[]) given);
                            return result.isHostObject() ? JsConversions.dataToJs(loop, result.asHostObject()) : result;
                        });
                    }
                }
            }
        }
        return instance;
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

    // What the class is given for a Java object it is injected with
    @SuppressWarnings("ConstantValue") // a field that was not injected holds null, whatever the description declares
    private static @Nullable Object given(JsEventLoop loop, @Nullable Object dependency) {
        if (dependency instanceof JsBlockingMethods blocking) {
            return blocking.target() == null ? null : loop.blockingView(blocking);
        }
        return onLoop(loop, dependency);
    }

    private JsEventLoopGroup group(Object[] arguments) {
        if (boundGroup == null && arguments.length == 1 && (arguments[0] instanceof Copied copied ? copied.value() : arguments[0]) instanceof BeanCreatedEvent<?> event) {
            // a listener for beans that are created is told of no other such listener, so nobody gave it its loops
            synchronized (this) {
                if (boundGroup == null) {
                    bind(event.getSource().getBean(JsRuntime.class).group());
                    created();
                }
            }
        }
        return group();
    }

    private JsEventLoopGroup group() {
        JsEventLoopGroup group = boundGroup;
        if (group == null) {
            // An object Java created outside an application context, as an introspection creates the builder of a
            // class. A bean has its loops before anyone calls it. Created on an event loop, the object is one of
            // that loop, as an object JavaScript creates is: other loops carry their calls to it.
            JsEventLoop loop = initializing ? null : JsEventLoop.current();
            JsEventLoopGroup current = loop == null ? null : loop.group();
            if (loop != null && current != null && !classOnly) {
                synchronized (this) {
                    // two loops may be handed the object before either has called it: it is the object of the first
                    JsEventLoopGroup bound = boundGroup;
                    if (bound != null) {
                        return bound;
                    }
                    single = true;
                    home = loop;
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

    private Value invoke(JsEventLoop loop, String method, Object[] arguments) {
        Object[] given = prepared(loop, method, arguments);
        Value instance = instance(loop);
        Value result;
        if (method.startsWith(GETTER)) {
            // a property that TypeScript writes as an accessor: Java calls a method, and the property is read
            result = instance.getMember(method.substring(GETTER.length()));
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
            readBack(copied, instance);
            if (result != null && !result.isHostObject() && result.canInvokeMember("then")) {
                ProxyExecutable settled = ignored -> {
                    readBack(copied, instance);
                    return null;
                };
                result.invokeMember("then", settled, settled);
            }
        }
        return result;
    }

    // Reads what a method of a data class assigned into the Java object. A class the configuration is bound to has
    // one object, of which every loop has a copy: the other loops are told, as when Micronaut binds the object again.
    private void readBack(JsDataObject copied, Value instance) {
        copied.readPolyglotValue(instance);
        if (copied instanceof JsSharedData shared) {
            group().dataInjected(shared);
        }
    }

    // The arguments of a call as the loop is given them
    private Object[] prepared(JsEventLoop loop, String method, Object[] arguments) {
        Object[] given = arguments;
        boolean copied = false;
        for (int i = 0; i < arguments.length; i++) {
            Object argument = arguments[i];
            if (argument instanceof Value value && !loop.context().equals(value.getContext()) && !value.isHostObject() && !isScalar(value)) {
                throw new IllegalArgumentException("A JavaScript object does not leave its event loop: an argument of [" + exportName + "." + method
                    + "] belongs to another loop. Pass a Java object, or copy the data");
            }
            if (argument instanceof JsBeanHolder || argument instanceof JsDataObject || argument instanceof Copied || argument instanceof JsError
                || argument instanceof JsEnum || argument instanceof Kept || argument == Absent.ABSENT) {
                if (!copied) {
                    given = arguments.clone();
                    copied = true;
                }
                given[i] = onLoop(loop, argument);
            }
        }
        return given;
    }

    // The Java object of a TypeScript class is given to JavaScript as the object of the same loop behind it, and data
    // as a copy made on the loop
    private static @Nullable Object onLoop(JsEventLoop loop, @Nullable Object value) {
        if (value instanceof Kept kept) {
            return kept.value();
        }
        if (value instanceof JsBeanHolder holder) {
            return holder.micronautJsBean().on(loop);
        }
        if (value == Absent.ABSENT) {
            return loop.undefined();
        }
        if (value instanceof Copied marked) {
            String plan = marked.plan();
            return plan == null ? JsConversions.copyToJs(loop, marked.value()) : JsConversions.copyToJs(loop, marked.value(), plan);
        }
        return JsConversions.toJs(loop, value);
    }

    // A converter may give null, which the neutral interface does not say
    private static <T> PolyglotValueConverter<T> converter(Class<T> type) {
        return value -> convert(value, type);
    }

    private static <T> @Nullable T convert(Value value, Class<T> type) {
        if (value.isNull()) {
            return null;
        }
        if (value.isHostObject() && type.isInstance(value.asHostObject())) {
            return type.cast(value.asHostObject());
        }
        return value.as(type);
    }

    // What a caller on another thread may be handed: Java's own values, never a view of a JavaScript object
    private <T> @Nullable T leaving(@Nullable T result, String method) {
        if (result == null || result instanceof String || result instanceof Number || result instanceof Boolean || result instanceof Character) {
            return result;
        }
        Value guest = Value.asValue(result);
        if (guest.isHostObject() || isScalar(guest) || JsFunctions.isCarried(guest)) {
            // a function made the Java object of a functional interface carries its calls to its loop
            return result;
        }
        throw new IllegalStateException("A JavaScript object does not leave its event loop: [" + exportName + "." + method
            + "] returned one to a thread that is no event loop. Return a Java object or a value, or call it from an event loop");
    }

    private static boolean isScalar(Value value) {
        return value.isNull() || value.isString() || value.isNumber() || value.isBoolean();
    }

    static RuntimeException rethrow(CompletionException e) {
        Throwable cause = JsEventLoop.unwrap(e);
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause != e) {
            // a checked exception of Java, which the caller is thrown as the caller on the loop is
            throw JsExceptions.sneak(cause);
        }
        return e;
    }

    /**
     * An argument to be copied with what it holds.
     *
     * @param value The argument
     * @param plan How it is copied where the declared type says more than the value, or null
     */
    private record Copied(Object value, @Nullable String plan) {
    }

    // What stands for an argument Java does not have, of a parameter that has a default value
    private enum Absent {
        ABSENT
    }

    /**
     * An argument to be handed over as the Java object it is.
     *
     * @param value The argument
     */
    private record Kept(Object value) {
    }

    /**
     * What made the object of a bean that a factory makes.
     *
     * @param factory The factory
     * @param method The name of its method
     * @param arguments What the method was given
     */
    private record Producer(JsBean factory, String method, Object[] arguments) {
    }

    /**
     * A call Micronaut made while it created the bean.
     *
     * @param method The name of the method
     * @param arguments The arguments
     */
    private record CreationCall(String method, Object[] arguments) {
    }

    // Passes on what a method of a data class publishes, after what the method assigned has been read. The signals
    // arrive on the thread of the loop that runs the method.
    private record ReadingBack<T>(org.reactivestreams.Subscriber<? super T> subscriber, Runnable read) implements org.reactivestreams.Subscriber<T> {

        @Override
        public void onSubscribe(org.reactivestreams.Subscription subscription) {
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

    private enum NoSubscription implements org.reactivestreams.Subscription {
        INSTANCE;

        @Override
        public void request(long n) {
        }

        @Override
        public void cancel() {
        }
    }
}
