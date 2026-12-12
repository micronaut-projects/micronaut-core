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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.serde.SerdeIntrospections
import io.micronaut.serde.config.SerdeConfiguration
import io.micronaut.serde.support.DefaultSerdeIntrospections
import io.micronaut.validation.validator.DefaultValidatorConfiguration

/**
 * Points the parts of the framework that look introspections up at the ones a compilation in memory wrote. They find
 * them by the class path, which the classes of a specification are not on. The application itself needs none of
 * this: the conversions between Java and TypeScript are generated and look nothing up.
 */
final class CompiledIntrospections {

    private CompiledIntrospections() {
    }

    /**
     * @param context A context built from TypeScript sources, before anything is serialized or validated
     */
    static void register(ApplicationContext context) {
        BeanIntrospector introspector = new CompiledIntrospector(context.classLoader)
        // Micronaut Serialization
        context.registerSingleton(SerdeIntrospections, new DefaultSerdeIntrospections(context.getBean(SerdeConfiguration)) {
            @Override
            BeanIntrospector getBeanIntrospector() {
                return introspector
            }
        })
        // Micronaut Validation, which reads the introspector when the validator is created
        context.findBean(DefaultValidatorConfiguration).ifPresent { it.setBeanIntrospector(introspector) }
    }
}
