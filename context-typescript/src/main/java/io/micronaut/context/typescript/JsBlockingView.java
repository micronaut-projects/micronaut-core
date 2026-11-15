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

import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * What JavaScript holds in place of a Java object that has blocking methods. A blocking method returns a promise: its
 * arguments are converted on the loop's thread, the method runs on a thread that may block, and the promise settles
 * back on the loop. Any other member is the member of the Java object.
 */
final class JsBlockingView implements ProxyObject {

    private final JsEventLoop loop;
    private final JsBlockingMethods methods;
    private final Map<String, Object> resolved = new HashMap<>();
    private @Nullable Value host;

    JsBlockingView(JsEventLoop loop, JsBlockingMethods methods) {
        this.loop = loop;
        this.methods = methods;
    }

    @Override
    public @Nullable Object getMember(String key) {
        Object member = resolved.get(key);
        if (member == null) {
            JsBlockingMethods.Method method = methods.methods().get(key);
            JsBlockingMethods.Method direct = methods.directMethods().get(key);
            if (method != null) {
                member = (ProxyExecutable) arguments -> loop.blocking(method.prepare(arguments));
            } else if (direct != null) {
                // called here and now: the data it returns becomes what TypeScript declares it to be
                member = (ProxyExecutable) arguments -> JsConversions.dataToJs(loop, call(direct.prepare(arguments)));
            } else {
                member = host().getMember(key);
            }
            resolved.put(key, member);
        }
        return member;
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
        return methods.methods().containsKey(key) || methods.directMethods().containsKey(key) || host().hasMember(key);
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
