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

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-loop Java/JavaScript object bridging state for a {@link JsEventLoop}: exported class cache, shared data copies,
 * Java base class adoption, subclass lookup, prototype inheritance helpers, stand-ins, and object identity tables.
 */
@Internal
final class JsLoopInterop {

    private final JsEventLoop loop;
    // the classes the generated types create objects of, by the module and the name they are exported with
    private final Map<String, Value> exported = new HashMap<>();
    // the one copy the loop has of each shared object, of a class the configuration is bound to, by the Java object
    private final Map<Object, SharedCopy> sharedData = new IdentityHashMap<>();
    // the functions that make the Java copy of an object of a data class in JavaScript, by the type's JsDataCopy
    private final IdentityHashMap<JsDataCopy, Value> dataCopies = new IdentityHashMap<>();
    // what those functions share, evaluated when first needed
    private @Nullable Value dataCopyParts;
    // the copies made of data that Java handed over as it is, by the Java object, for as long as that is held
    private final JsStandIns standIns = new JsStandIns();
    private final Map<Value, Optional<JsJavaBaseMapping<?>>> adopters = new HashMap<>();
    private final AtomicReference<@Nullable Set<Object>> sharedByGroup = new AtomicReference<>();
    // the class Micronaut is creating an object of, where that class extends a Java class
    private @Nullable Value creating;
    private volatile List<JsJavaBaseMapping<?>> javaBases = List.of(); // NOSONAR an immutable value, replaced whole: the volatile write publishes it
    // the classes that extend a class compiled before them, by the Java type of that class, the most derived first
    private volatile Map<Class<?>, List<JsClassMapping<?>>> laterSubclasses = Map.of(); // NOSONAR an immutable value, replaced whole: the volatile write publishes it
    // reads and writes the Java object a JavaScript object carries, evaluated when first needed
    private @Nullable Value javaObjects;
    // ties an object of a class that extends a Java class to its Java object, evaluated when first needed
    private @Nullable Value javaTie;
    // keeps what the copy of a shared object holds, evaluated when first needed
    private @Nullable Value keeping;
    // makes the object that follows a bean behind a proxy, evaluated when first needed
    private @Nullable Value following;
    // reaches the methods an object has from its class, evaluated when first needed
    private @Nullable Value inheritance;
    // answers the mapping of the class an object was handed to Java as, evaluated when first needed
    private @Nullable Value classMappings;

    JsLoopInterop(JsEventLoop loop) {
        this.loop = loop;
    }

    Value exported(String path, String name) {
        loop.requireEventLoop();
        return exported.computeIfAbsent(path + "#" + name, ignored -> {
            Value type = loop.importModule(path).getMember(name);
            if (type == null || !type.canInstantiate()) {
                throw new IllegalStateException("The module [" + path + "] exports no class named [" + name + "]");
            }
            return type;
        });
    }

    Value dataCopy(JsDataCopy copy) {
        loop.requireEventLoop();
        Value function = dataCopies.get(copy);
        if (function == null) {
            function = copy.evaluate(loop);
            dataCopies.put(copy, function);
        }
        return function;
    }

    // the function that makes, for one of those functions, what all of them share
    Value dataCopyParts() {
        loop.requireEventLoop();
        Value parts = dataCopyParts;
        if (parts == null) {
            parts = loop.context().eval(JsScript.DATA_COPIES.source());
            dataCopyParts = parts;
        }
        return parts;
    }

    void creating(@Nullable Value type) {
        this.creating = type;
    }

    void javaBases(List<JsJavaBaseMapping<?>> mappings) {
        this.javaBases = mappings;
    }

    void laterSubclasses(Map<Class<?>, List<JsClassMapping<?>>> subclasses) {
        this.laterSubclasses = subclasses;
    }

    boolean isExtendedLater(Class<?> type) {
        return laterSubclasses.containsKey(type);
    }

    @Nullable Object laterSubclass(Value value, Class<?> type) {
        List<JsClassMapping<?>> subclasses = laterSubclasses.get(type);
        if (subclasses != null) {
            for (JsClassMapping<?> subclass : subclasses) {
                if (subclass.isInstance(value)) {
                    return subclass.convert(value);
                }
            }
        }
        return null;
    }

    // Called as the constructor of a class that extends a Java class calls super()
    void adopt(Value object, Value newTarget, Value arguments) {
        Value byMicronaut = creating;
        if (byMicronaut != null && byMicronaut.equals(newTarget)) {
            // the object of a bean, which has its Java object already
            creating = null;
            return;
        }
        JsJavaBaseMapping<?> mapping = adopters.computeIfAbsent(newTarget, type -> {
            for (JsJavaBaseMapping<?> candidate : javaBases) {
                if (candidate.isClass(type)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        }).orElse(null);
        if (mapping == null) {
            Value name = newTarget.getMember("name");
            throw new IllegalStateException("The class [" + (name == null ? "?" : name.asString()) + "] extends a Java class and is created with new, "
                + "but the build wrote no Java type to create for it: the class has to be exported by its module");
        }
        mapping.adopt(object, arguments);
    }

    Value dataObject(JsDataObject data) {
        if (!(data instanceof JsSharedData)) {
            return data.asPolyglotValue(loop);
        }
        loop.requireEventLoop();
        SharedCopy shared = sharedData.get(data);
        if (shared == null) {
            Value copy = data.asPolyglotValue(loop);
            shared = new SharedCopy(copy, kept(copy));
            sharedData.put(data, shared);
            Set<Object> copied = sharedByGroup.get();
            if (copied != null) {
                copied.add(data);
            }
        }
        return shared.copy();
    }

    void refresh(JsSharedData data) {
        loop.requireEventLoop();
        SharedCopy shared = sharedData.get(data);
        if (shared != null) {
            Value copy = shared.copy();
            Value now = data.asPolyglotValue(loop);
            for (String member : now.getMemberKeys()) {
                copy.putMember(member, now.getMember(member));
            }
            sharedData.put(data, new SharedCopy(copy, kept(copy)));
        }
    }

    Set<String> assigned(JsSharedData data) {
        loop.requireEventLoop();
        SharedCopy shared = sharedData.get(data);
        Value names = shared == null ? null : shared.assigned().execute();
        if (names == null || names.isNull()) {
            return Set.of();
        }
        Set<String> assigned = new HashSet<>();
        for (long i = 0; i < names.getArraySize(); i++) {
            assigned.add(names.getArrayElement(i).asString());
        }
        return assigned;
    }

    private Value kept(Value copy) {
        Value keeps = keeping;
        if (keeps == null) {
            keeps = loop.context().eval(JsScript.SHARED_DATA.source());
            keeping = keeps;
        }
        return keeps.execute(copy, (ProxyExecutable) value -> value[0].isHostObject());
    }

    void forget(JsSharedData data) {
        sharedData.remove(data);
    }

    void shareWith(Set<Object> copiedByGroup) {
        this.sharedByGroup.set(copiedByGroup);
    }

    Value following(Supplier<Value> current, Function<String, @Nullable ProxyExecutable> advised) {
        loop.requireEventLoop();
        Value factory = following;
        if (factory == null) {
            factory = loop.context().eval(JsScript.FOLLOWING.source());
            following = factory;
        }
        return factory.execute((ProxyExecutable) ignored -> current.get(), (ProxyExecutable) name -> advised.apply(name[0].asString()));
    }

    boolean inherits(Value instance, String name) {
        return inheritance().getMember("has").execute(instance, name).asBoolean();
    }

    Value inherited(Value instance, String name, Object[] arguments) {
        Object[] given = new Object[arguments.length + 2];
        given[0] = instance;
        given[1] = name;
        System.arraycopy(arguments, 0, given, 2, arguments.length);
        return inheritance().getMember("call").execute(given);
    }

    // The object this loop has for a Java object that a Java method handed to TypeScript as it is: the object of a
    // bean, or a copy of data, which is made once for each Java object so that what is read twice is the same
    @Nullable Object standsFor(Object java) {
        if (java instanceof JsBeanHolder holder) {
            // the one object of a bean that lives on another loop has no member this loop can read: it is read there
            JsBean bean = holder.micronautJsBean();
            return bean.elsewhere(loop) ? null : bean.instance(loop);
        }
        return standIns.copyOf(java, copied -> JsConversions.toJs(loop, copied));
    }

    // A field of the one object of a bean that lives on another loop, read there; undefined for anything else
    @Nullable Object readElsewhere(Object java, String member) {
        if (java instanceof JsBeanHolder holder && holder.micronautJsBean().elsewhere(loop)) {
            Object read = holder.micronautJsBean().readElsewhere(member);
            return read == null ? null : JsConversions.toJs(loop, read);
        }
        return null;
    }

    void remember(Value object, Object java) {
        loop.requireEventLoop();
        javaObjects().getMember("set").executeVoid(object, java);
    }

    @Nullable Object javaObjectOf(Value object) {
        loop.requireEventLoop();
        Value java = javaObjects().getMember("get").execute(object);
        return java.isHostObject() ? java.asHostObject() : null;
    }

    void extend(Value instance, Object java, String[] methods) {
        loop.requireEventLoop();
        Value tie = javaTie;
        if (tie == null) {
            tie = loop.context().eval(JsScript.JAVA_TIE.source());
            javaTie = tie;
        }
        // what the Java method returns comes back as TypeScript declares it: data as an object of its class
        ProxyExecutable converted = returned -> returned[0].isHostObject() ? JsConversions.dataToJs(loop, returned[0].asHostObject()) : returned[0];
        tie.executeVoid(instance, java, ProxyArray.fromArray((Object[]) methods), JsBean.SUPER_PREFIX, converted);
    }

    Value classMappings() {
        Value known = classMappings;
        if (known == null) {
            known = loop.context().eval(JsScript.CLASS_MAPPINGS.source());
            classMappings = known;
        }
        return known;
    }

    private Value inheritance() {
        loop.requireEventLoop();
        Value known = inheritance;
        if (known == null) {
            known = loop.context().eval(JsScript.INHERITANCE.source());
            inheritance = known;
        }
        return known;
    }

    private Value javaObjects() {
        Value known = javaObjects;
        if (known == null) {
            known = loop.context().eval(JsScript.JAVA_OBJECTS.source());
            javaObjects = known;
        }
        return known;
    }

    /**
     * The copy a loop has of a shared object.
     *
     * @param copy The copy, which stays the same object
     * @param assigned Gives the names of the properties that were assigned since the copy was last brought up to date
     */
    private record SharedCopy(Value copy, Value assigned) {
    }
}
