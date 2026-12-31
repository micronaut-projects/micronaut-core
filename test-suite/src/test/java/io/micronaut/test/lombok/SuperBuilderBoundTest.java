package io.micronaut.test.lombok;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

// https://github.com/micronaut-projects/micronaut-core/issues/7976
class SuperBuilderBoundTest {

    @Test
    void testInjectTypeBoundedByGeneratedBuilder() {
        try (ApplicationContext context = ApplicationContext.run()) {
            ActionUser user = context.getBean(ActionUser.class);

            assertInstanceOf(BuilderAction.class, user.action);
            assertEquals(
                MyDto.MyDtoBuilder.class,
                context.getBeanDefinition(ActionUser.class).getInjectedFields().iterator().next()
                    .asArgument().getTypeParameters()[0].getType()
            );
        }
    }

    @Singleton
    static class ActionUser {
        @Inject
        protected Action<?> action;
    }

    interface Action<B extends MyDto.MyDtoBuilder<?, ?>> {
    }

    @Singleton
    static class BuilderAction implements Action<MyDto.MyDtoBuilder<?, ?>> {
    }

    @SuperBuilder
    static class MyDto {
    }
}
