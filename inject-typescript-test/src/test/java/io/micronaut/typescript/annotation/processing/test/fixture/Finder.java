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
package io.micronaut.typescript.annotation.processing.test.fixture;

import io.micronaut.core.annotation.Blocking;

/**
 * Methods of one name of which one takes a subtype of what another takes, declared after it, as those of a repository
 * that take a sort and a page do.
 */
public class Finder {

    @Blocking
    public String find(Order order) {
        return "sorted";
    }

    @Blocking
    public Integer find(Paged paged) {
        return paged.page();
    }

    @Blocking
    public String kind(Object value) {
        return "object";
    }

    @Blocking
    public String kind(CharSequence value) {
        return "text";
    }

    @Blocking
    public String kind(int value) {
        return "number";
    }

    /**
     * How what is found is sorted.
     */
    public static class Order {
    }

    /**
     * A page of what is found, sorted.
     */
    public static class Paged extends Order {
        private final int page;

        public Paged(int page) {
            this.page = page;
        }

        public int page() {
            return page;
        }
    }
}
