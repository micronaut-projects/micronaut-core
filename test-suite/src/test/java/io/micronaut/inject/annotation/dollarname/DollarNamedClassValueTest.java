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
package io.micronaut.inject.annotation.dollarname;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.BeanDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The class value of a top-level class whose own name holds a {@code $}. The generated definition loads the class
 * through a class literal, which names the class as the written language spells it: a generator that reads the name
 * alone takes the {@code $} for the separator of a nested class, and writes a literal that names no class.
 */
class DollarNamedClassValueTest {

    @Test
    void classValueOfAnArrayCarriesTheArrayClass() {
        try (ApplicationContext context = ApplicationContext.run()) {
            BeanDefinition<ArrayPricedBean> definition = context.getBeanDefinition(ArrayPricedBean.class);
            AnnotationValue<PricedIn> annotation = definition.getAnnotation(PricedIn.class);
            AnnotationClassValue<?> classValue = annotation.annotationClassValue("value").orElseThrow();

            // the array type is not a class of the compilation, and its class is still on the value
            assertEquals(String[].class, classValue.getType().orElseThrow());
        }
    }

    @Test
    void classValueOfAPrimitiveArrayCarriesEveryDimension() {
        try (ApplicationContext context = ApplicationContext.run()) {
            BeanDefinition<MultiArrayPricedBean> definition = context.getBeanDefinition(MultiArrayPricedBean.class);
            AnnotationValue<PricedIn> annotation = definition.getAnnotation(PricedIn.class);
            AnnotationClassValue<?> classValue = annotation.annotationClassValue("value").orElseThrow();

            // the primitive descriptor and both dimensions of the binary name `[[I`
            assertEquals(int[][].class, classValue.getType().orElseThrow());
        }
    }

    @Test
    void classValueNamesTheTopLevelClass() {
        try (ApplicationContext context = ApplicationContext.run()) {
            BeanDefinition<DollarPricedBean> definition = context.getBeanDefinition(DollarPricedBean.class);
            AnnotationValue<PricedIn> annotation = definition.getAnnotation(PricedIn.class);
            AnnotationClassValue<?> classValue = annotation.annotationClassValue("value").orElseThrow();

            assertEquals("io.micronaut.inject.annotation.dollarname.Price$USD", classValue.getName());
            // the literal is written, so the class itself is on the value, not only its name
            assertEquals(Price$USD.class, classValue.getType().orElseThrow());
        }
    }
}
