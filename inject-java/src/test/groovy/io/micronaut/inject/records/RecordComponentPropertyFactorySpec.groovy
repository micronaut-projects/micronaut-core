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
package io.micronaut.inject.records

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec

class RecordComponentPropertyFactorySpec extends AbstractTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-core/issues/14228
    void 'a property on a record component leaves the factory as the sole bean producer'() {
        given:
        def context = buildContext('test.DisplayOptions', '''
package test;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Singleton;

public record DisplayOptions(@Property(name = "display.theme") String theme) {
}

@Factory
class DisplayOptionsFactory {
    @Singleton
    DisplayOptions options() {
        return new DisplayOptions("factory-theme");
    }
}
''', false, ['display.theme': 'configured-theme'])
        Class<?> recordType = context.classLoader.loadClass('test.DisplayOptions')

        expect:
        context.getBean(recordType).theme() == 'factory-theme'
        context.getBeanDefinitions(recordType).size() == 1

        cleanup:
        context?.close()
    }
}
