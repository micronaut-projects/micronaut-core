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
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyIterable;
import org.graalvm.polyglot.proxy.ProxyIterator;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Objects;

/**
 * The view of a Java object that can be iterated: JavaScript iterates it as it does any iterable, and is handed what the
 * {@code iterator()} of the view hands it.
 */
@Internal
final class JsIterableView extends JsBlockingView implements ProxyIterable {

    private static final Value[] NOTHING = new Value[0];

    JsIterableView(JsEventLoop loop, JsBlockingMethods methods) {
        super(loop, methods);
    }

    @Override
    public @Nullable Object getIterator() {
        Object iterator = call(this, "iterator");
        // an iterator whose items the build converts is a view too, and any other one is iterated as it is
        return iterator instanceof JsBlockingView view && view.target() instanceof Iterator<?> items ? new Items(view, items) : iterator;
    }

    private static @Nullable Object call(JsBlockingView view, String method) {
        Object member = Objects.requireNonNull(view.getMember(method));
        return member instanceof ProxyExecutable called ? called.execute(NOTHING) : ((Value) member).execute();
    }

    private record Items(JsBlockingView view, Iterator<?> items) implements ProxyIterator {

        @Override
        public boolean hasNext() {
            return items.hasNext();
        }

        @Override
        public @Nullable Object getNext() {
            return call(view, "next");
        }
    }
}
