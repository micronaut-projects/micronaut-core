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
package io.micronaut.docs.replaces.named

import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Specification

class ReplacesNamedSpec extends Specification {

    void "test replacing the bean of one factory keeps the named bean"() {
        given:
        ApplicationContext context = ApplicationContext.run()

        expect:
        context.getBean(RateLimit).permits == 50
        context.getBean(RateLimit, Qualifiers.byName("search")).permits == 100
        context.getBeansOfType(RateLimit).size() == 2

        cleanup:
        context.close()
    }
}
