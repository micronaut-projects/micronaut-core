package io.micronaut.test.lombok.copyable;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.BeanDefinition;
import jakarta.inject.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code lombok.config} of this package lists {@link Named} in {@code lombok.copyableAnnotations}, so Lombok puts
 * the qualifier on the constructor parameter and leaves it on the field.
 */
class LombokCopyableAnnotationsTest {

    @ParameterizedTest
    @ValueSource(classes = {PrivateFinalConsumer.class, FieldDefaultsConsumer.class})
    void lombokPutsTheQualifierOnTheFieldAndTheConstructorParameter(Class<?> type) throws Exception {
        Field field = type.getDeclaredField("service");
        Constructor<?> constructor = type.getDeclaredConstructor(QualifiedService.class);

        assertTrue(Modifier.isPrivate(field.getModifiers()));
        assertTrue(Modifier.isFinal(field.getModifiers()));
        assertEquals("first", field.getAnnotation(Named.class).value());
        assertEquals("first", constructor.getParameters()[0].getAnnotation(Named.class).value());
    }

    @ParameterizedTest
    @ValueSource(classes = {
        PrivateFinalConsumer.class,
        FieldDefaultsConsumer.class,
        FieldDefaultsPropertyConsumer.class,
        FieldDefaultsSubclass.class,
        ValueConsumer.class
    })
    void theBeanIsInjectedOnlyThroughTheConstructor(Class<?> type) {
        try (ApplicationContext context = ApplicationContext.run()) {
            BeanDefinition<?> definition = context.getBeanDefinition(type);

            assertEquals(1, definition.getConstructor().getArguments().length);
            assertTrue(definition.getInjectedFields().isEmpty());
            assertTrue(definition.getInjectedMethods().isEmpty());
        }
    }

    @Test
    void theValuesAreInjected() {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertInstanceOf(QualifiedService.First.class, context.getBean(PrivateFinalConsumer.class).getService());
            assertInstanceOf(QualifiedService.First.class, context.getBean(FieldDefaultsConsumer.class).getService());
            assertInstanceOf(QualifiedService.First.class, context.getBean(FieldDefaultsSubclass.class).getService());
            assertInstanceOf(QualifiedService.First.class, context.getBean(ValueConsumer.class).getService());
            assertEquals("x", context.getBean(FieldDefaultsPropertyConsumer.class).getValue());
        }
    }

    @Test
    void aMutableFieldIsStillInjected() {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertInstanceOf(QualifiedService.First.class, context.inject(new MutableConsumer(null)).service);
            assertInstanceOf(QualifiedService.First.class, context.inject(new NonFinalConsumer(null)).service);
            assertInstanceOf(QualifiedService.First.class, context.getBean(MutableSubclass.class).service);
            assertInstanceOf(QualifiedService.First.class, context.getBean(DollarFieldConsumer.class).$service);
        }
    }
}
