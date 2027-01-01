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
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What JavaScript holds in place of a Java object that has blocking methods. A blocking method returns a promise: its
 * arguments are converted on the loop's thread, the method runs on a thread that may block, and the promise settles
 * back on the loop. Any other member is the member of the Java object.
 */
@Internal
sealed class JsBlockingView implements ProxyObject permits JsIterableView {

    private final JsEventLoop loop;
    private final JsBlockingMethods methods;
    private final Map<String, @Nullable Object> resolved = new HashMap<>();
    private @Nullable Value host;

    JsBlockingView(JsEventLoop loop, JsBlockingMethods methods) {
        this.loop = loop;
        this.methods = methods;
    }

    /**
     * @param value What Java was given back
     * @return The Java object where it is a view of one, and the value as it is otherwise
     */
    static @Nullable Object javaObject(@Nullable Object value) {
        return value instanceof JsBlockingView view ? view.target() : value;
    }

    @Override
    public @Nullable Object getMember(String key) {
        // a member the Java object does not have is null
        @Nullable Object member = resolved.get(key);
        if (member == null) {
            JsBlockingMethods.Method method = methods.methods().get(key);
            JsBlockingMethods.Method direct = methods.directMethods().get(key);
            if (method != null && direct != null) {
                member = (ProxyExecutable) arguments -> overloaded(method, direct, arguments);
            } else if (method != null) {
                member = (ProxyExecutable) arguments -> loop.blocking(method.prepare(arguments).call());
            } else if (direct != null) {
                // called here and now: the data it returns becomes what TypeScript declares it to be
                member = (ProxyExecutable) arguments -> direct(key, direct, arguments);
            } else if (methods.returning().contains(key) && host().canInvokeMember(key)) {
                // called as the engine calls any method: the bean that comes back is the object of this loop
                Value called = host().getMember(key);
                member = (ProxyExecutable) arguments -> returned(called, arguments);
            } else {
                member = host().getMember(key);
            }
            resolved.put(key, member);
        }
        return member;
    }

    // A name that has methods that block and others that do not, as a repository has that extends one interface of
    // each kind. The build knows all methods of such a name. The engine is not asked for another: it might call one
    // that blocks here on the loop. One that the arguments fit comes before one they do not, whether it blocks or not,
    // and one that takes them as they are before one with varargs, of which the more specific comes first.
    private @Nullable Object overloaded(JsBlockingMethods.Method blocking, JsBlockingMethods.Method direct, Value[] arguments) {
        JsBlockingMethods.Prepared blocked = null;
        IllegalArgumentException refused = null;
        try {
            blocked = blocking.prepare(arguments);
            if (blocked.fits() && blocked.varargs().isEmpty()) {
                return loop.blocking(blocked.call());
            }
        } catch (IllegalArgumentException e) {
            refused = e;
        }
        JsBlockingMethods.Prepared other = null;
        try {
            other = direct.prepare(arguments);
        } catch (IllegalArgumentException e) {
            if (refused != null) {
                refused.addSuppressed(e);
                throw refused;
            }
        }
        if (blocked != null && (other == null || !other.fits() || blocked.fits() && !other.goesBefore(blocked))) {
            return loop.blocking(blocked.call());
        }
        return JsConversions.dataToJs(loop, call(Objects.requireNonNull(other).call()));
    }

    // A method the build wrote the call of. The build knows the methods of a name that are given data or return
    // it, and not the others of that name: one of those is called as the engine calls any method.
    private @Nullable Object direct(String name, JsBlockingMethods.Method direct, Value[] arguments) {
        JsBlockingMethods.Prepared prepared;
        try {
            prepared = direct.prepare(arguments);
        } catch (IllegalArgumentException e) {
            if (!host().canInvokeMember(name)) {
                throw e;
            }
            return returned(host().getMember(name), arguments);
        }
        Object result = call(prepared.call());
        return result instanceof JsBlockingMethods.Declared declared ? JsConversions.resultToJs(loop, declared.value(), declared.plan())
            : JsConversions.dataToJs(loop, result);
    }

    private @Nullable Object returned(Value method, Value[] arguments) {
        Value result;
        try {
            result = method.execute((Object[]) arguments);
        } catch (PolyglotException e) {
            if (e.isHostException()) {
                // as the method threw it: TypeScript catches what Java threw
                throw JsExceptions.sneak(e.asHostException());
            }
            throw e;
        }
        return result.isHostObject() ? JsConversions.dataToJs(loop, result.asHostObject()) : result;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> @Nullable Object call(java.util.concurrent.Callable<?> call) throws E {
        try {
            return call.call();
        } catch (Exception e) {
            // as the method threw it, a checked exception included: TypeScript catches what Java threw
            throw (E) e;
        }
    }

    @Override
    public Object getMemberKeys() {
        return host().getMemberKeys().toArray();
    }

    @Override
    public boolean hasMember(String key) {
        return describes(key) || host().hasMember(key);
    }

    // Whether the build describes the method, so that the view and not the engine calls it
    boolean describes(String name) {
        return methods.methods().containsKey(name) || methods.directMethods().containsKey(name);
    }

    @Override
    public void putMember(String key, Value value) {
        host().putMember(key, value);
    }

    Object target() {
        return methods.target();
    }

    private Value host() {
        Value value = host;
        if (value == null) {
            value = loop.context().asValue(methods.target());
            host = value;
        }
        return value;
    }
}
