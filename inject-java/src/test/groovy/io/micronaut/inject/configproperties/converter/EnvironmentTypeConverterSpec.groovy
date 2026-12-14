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
package io.micronaut.inject.configproperties
package io.micronaut.inject.configproperties.converter

import io.micronaut.context.ApplicationContext
import spock.lang.Specification

import java.time.LocalDate

class EnvironmentTypeConverterSpec extends Specification {

    void "a custom TypeConverter converts a map from an environment specific property source"() {
        given:
        ApplicationContext context = ApplicationContext.run("typeconverterenv")

        expect:
        context.getProperty("typeconverter.updated-at", LocalDate).get() == LocalDate.of(1982, 10, 28)
        context.getBean(DateConfigurationProperties).updatedAt == LocalDate.of(1982, 10, 28)

        cleanup:
        context.close()
    }

    void "a custom TypeConverter converts a map passed directly to the context"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["typeconverter.updatedAt": [day: 28, month: 10, year: 1982]],
                "typeconverterenv"
        )

        expect:
        context.getBean(DateConfigurationProperties).updatedAt == LocalDate.of(1982, 10, 28)

        cleanup:
        context.close()
    }
}
