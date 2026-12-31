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
package example.micronaut.introspection;

import io.micronaut.core.beans.BeanConstructor;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanPropertyMember;
import jakarta.inject.Named;
import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies that a native image can hold the introspections of types that opt in to
 * {@code @Introspected(constructors = true)} and {@code @Introspected(members = true)}.
 *
 * <p>Introspections are initialized when the native image is built, so what their static fields refer to is in the image
 * heap, and its type must be initialized at build time too. Before the types describing the constructors and the property
 * members were, the native image of these tests failed to build, so only the {@code nativeTest} run is a regression test;
 * on the JVM they pass either way.</p>
 */
class IntrospectionInNativeImageTest {

    @Test
    void describesEveryConstructor() {
        BeanIntrospection<Message> introspection = BeanIntrospection.getIntrospection(Message.class);

        List<BeanConstructor<Message>> constructors = introspection.getConstructors();

        // the constructor that instantiates the bean comes first
        assertEquals(List.of(1, 2), constructors.stream().map(c -> c.getArguments().length).toList());
        BeanConstructor<Message> constructor = constructors.get(1);
        assertEquals("body", constructor.getArguments()[0].getAnnotationMetadata().stringValue(Named.class).orElse(null));
        Message message = constructor.instantiate("hello", 5);
        assertEquals("hello", message.getText());
        assertEquals(5, message.getPriority());
    }

    @Test
    void describesTheMembersOfAProperty() {
        BeanIntrospection<Label> introspection = BeanIntrospection.getIntrospection(Label.class);

        List<? extends BeanPropertyMember<Label, ?>> members = introspection.getRequiredProperty("name", String.class).getMembers();

        assertEquals(List.of("name", "getName", "setName"), members.stream().map(BeanPropertyMember::getName).toList());
        assertEquals(List.of(ElementType.FIELD, ElementType.METHOD, ElementType.METHOD), members.stream().map(BeanPropertyMember::getElementType).toList());
        Label label = introspection.instantiate();
        BeanPropertyMember<Label, ?> field = members.get(0);
        assertEquals("field", field.getAnnotationMetadata().stringValue(Named.class).orElse(null));
        assertEquals("from the field", field.read(label));
        BeanPropertyMember<Label, ?> getter = members.get(1);
        assertEquals("getter", getter.getAnnotationMetadata().stringValue(Named.class).orElse(null));
        assertEquals("from the getter", getter.read(label));
    }
}
