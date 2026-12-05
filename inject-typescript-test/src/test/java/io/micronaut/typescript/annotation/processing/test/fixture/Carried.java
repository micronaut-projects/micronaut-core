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

import io.micronaut.core.propagation.PropagatedContextElement;

/**
 * An element of the propagated context, as a filter adds one for the handlers of a request.
 */
public final class Carried implements PropagatedContextElement {

    private final String label;

    /**
     * @param label What it carries
     */
    public Carried(String label) {
        this.label = label;
    }

    /**
     * @return What it carries
     */
    public String label() {
        return label;
    }
}
