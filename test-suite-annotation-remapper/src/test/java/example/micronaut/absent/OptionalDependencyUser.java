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
package example.micronaut.absent;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/**
 * A bean of an optional dependency, as with a tracing instrumentation whose library is not there. The static initializer
 * of its definition fails, for its constructor refers to the absent type.
 */
@Singleton
@Requires(beans = OptionalDependency.class)
public final class OptionalDependencyUser {

    private final OptionalDependency dependency;

    public OptionalDependencyUser(OptionalDependency dependency) {
        this.dependency = dependency;
    }

    public OptionalDependency getDependency() {
        return dependency;
    }
}
