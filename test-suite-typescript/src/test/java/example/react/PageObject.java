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
package example.react;

import io.micronaut.context.annotation.Executable;
import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

/**
 * What the page component of the React module's own tests reads from its props: a property, a property that is
 * null, and a method.
 */
@Introspected
public final class PageObject {

    private final String foo;

    /**
     * @param foo A property the page shows
     */
    public PageObject(String foo) {
        this.foo = foo;
    }

    /**
     * @return A property the page shows
     */
    public String getFoo() {
        return foo;
    }

    /**
     * @return A property without a value
     */
    public @Nullable String getBar() {
        return null;
    }

    /**
     * @param name Who to say goodbye to
     * @return A farewell
     */
    @Executable
    public String sayGoodbye(String name) {
        return "Goodbye " + name + "!";
    }
}
