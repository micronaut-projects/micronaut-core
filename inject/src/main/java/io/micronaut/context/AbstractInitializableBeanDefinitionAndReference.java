/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.context;

import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.context.conditions.MatchesDynamicCondition;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.ExecutableMethodsDefinition;
import io.micronaut.inject.annotation.EvaluatedAnnotationMetadata;

import java.util.Map;

/**
 * A variation of {@link AbstractInitializableBeanDefinition} that is also a {@link io.micronaut.inject.BeanDefinitionReference}.
 *
 * @param <T> The bean type
 * @author Denis Stepanov
 * @since 4.4.0
 */
public abstract class AbstractInitializableBeanDefinitionAndReference<T> extends AbstractInitializableBeanDefinition<T> implements BeanDefinitionReference<T> {

    /**
     * Shared empty condition array for generated definitions without {@code @Requires} conditions.
     *
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    public static final Condition[] EMPTY_CONDITIONS = new Condition[0];

    @Nullable
    private final Throwable failedInitialization;
    private final Condition @Nullable[] preLoadConditions;
    private final Condition @Nullable [] postLoadConditions;

    protected AbstractInitializableBeanDefinitionAndReference(Class<T> beanType,
                                                              @Nullable MethodOrFieldReference constructor,
                                                              @Nullable AnnotationMetadata annotationMetadata,
                                                              MethodReference @Nullable [] methodInjection,
                                                              FieldReference @Nullable [] fieldInjection,
                                                              AnnotationReference @Nullable [] annotationInjection,
                                                              @Nullable ExecutableMethodsDefinition<T> executableMethodsDefinition,
                                                              Map<String, Argument<?> @Nullable []> typeArgumentsMap,
                                                              PrecalculatedInfo precalculatedInfo) {
        this(beanType, constructor, annotationMetadata, methodInjection, fieldInjection, annotationInjection, executableMethodsDefinition, typeArgumentsMap, precalculatedInfo, null, null, null);
    }

    protected AbstractInitializableBeanDefinitionAndReference(Class<T> beanType,
                                                              @Nullable MethodOrFieldReference constructor,
                                                              @Nullable AnnotationMetadata annotationMetadata,
                                                              MethodReference @Nullable [] methodInjection,
                                                              FieldReference @Nullable [] fieldInjection,
                                                              AnnotationReference @Nullable [] annotationInjection,
                                                              @Nullable ExecutableMethodsDefinition<T> executableMethodsDefinition,
                                                              Map<String, Argument<?> @Nullable []> typeArgumentsMap,
                                                              PrecalculatedInfo precalculatedInfo,
                                                              Condition @Nullable [] preLoadConditions,
                                                              Condition @Nullable [] postLoadConditions,
                                                              @Nullable Throwable failedInitialization) {
        super(beanType, constructor, annotationMetadata, methodInjection, fieldInjection, annotationInjection, executableMethodsDefinition, typeArgumentsMap, precalculatedInfo);
        this.failedInitialization = failedInitialization;
        this.preLoadConditions = preLoadConditions;
        this.postLoadConditions = postLoadConditions;
    }

    /**
     * Is enabled bean definition.
     *
     * @param context           The bean context
     * @param resolutionContext The resolution context
     * @param preCheck          if it's a pre-load / post-load
     * @return true if enabled
     */
    public final boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext, boolean preCheck) {
        if (preLoadConditions != null && postLoadConditions != null) {
            Condition[] conditions = preCheck ? preLoadConditions : postLoadConditions;
            if (conditions.length == 0) {
                return true;
            }
            DefaultConditionContext<AbstractBeanContextConditional> conditionContext = new DefaultConditionContext<>(
                context,
                this,
                resolutionContext
            );
            if (matches(conditionContext, conditions)) {
                return true;
            }
            onFail(conditionContext, context);
            return false;
        }
        if (preCheck) {
            // new implementation of definition and reference always did all checks in post checks
            return true;
        }
        return isEnabled(context, resolutionContext);
    }

    private static boolean matches(ConditionContext<?> conditionContext, Condition[] conditions) {
        for (Condition condition : conditions) {
            if (!condition.matches(conditionContext)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Represents {@link BeanDefinitionReference#getBeanDefinitionName()} when the class implements {@link BeanDefinitionReference}.
     *
     * @return The name of this bean definition
     */
    @Override
    public final String getBeanDefinitionName() {
        return getClass().getName();
    }

    @Override
    public final BeanDefinition<T> load(BeanContext context) {
        if (failedInitialization != null) {
            throw new BeanInstantiationException("Failed to initialize the bean [" + getBeanType() + "]: " + failedInitialization.getMessage(), failedInitialization);
        }
        BeanDefinition<T> definition = load();
        if (definition instanceof EnvironmentConfigurable environmentConfigurable) {
            if (context instanceof DefaultApplicationContext applicationContext) {
                // Performance optimization to check for the actual class to avoid the type-check pollution
                environmentConfigurable.configure(applicationContext.getEnvironment());
            } else if (context instanceof ApplicationContext applicationContext) {
                environmentConfigurable.configure(applicationContext.getEnvironment());
            }
        }
        if (definition instanceof BeanContextConfigurable ctxConfigurable) {
            ctxConfigurable.configure(context);
        }
        if (postLoadConditions != null) {
            for (int i = 0; i < postLoadConditions.length; i++) {
                Condition postStartCondition = postLoadConditions[i];
                if (postStartCondition instanceof MatchesDynamicCondition matchesDynamicCondition) {
                    AnnotationMetadata annotationMetadata = EvaluatedAnnotationMetadata.wrapIfNecessary(matchesDynamicCondition.annotationMetadata());
                    if (annotationMetadata instanceof EvaluatedAnnotationMetadata eam) {
                        eam.configure(context);
                        eam.setBeanDefinition(this);
                    }
                    postLoadConditions[i] = new MatchesDynamicCondition(
                        annotationMetadata
                    );
                }
            }

        }
        return definition;
    }

    /**
     * Method returns always true, otherwise class not found would eliminate the instance.
     *
     * @return always true
     */
    @Override
    public final boolean isPresent() {
        return true;
    }

    /**
     * Whether the static initializer of this definition failed because a class it refers to is absent, as with an
     * optional dependency, which {@link #isPresent()} cannot say without eliminating the definition from every lookup.
     * A failure of any other kind is not an absent class, nor is a class that is there and whose own static initializer
     * failed earlier, which the JVM reports as a {@link NoClassDefFoundError} caused by that failure.
     *
     * @return True if loading this definition would fail for an absent class
     */
    final boolean isClassAbsent() {
        if (failedInitialization == null) {
            return false;
        }
        return switch (BeanInitializationFailure.typeOf(failedInitialization)) {
            case "java.lang.NoClassDefFoundError" -> {
                Throwable cause = failedInitialization.getCause();
                yield cause == null || !"java.lang.ExceptionInInitializerError".equals(BeanInitializationFailure.typeOf(cause));
            }
            case "java.lang.TypeNotPresentException", "java.lang.ClassNotFoundException" -> true;
            default -> false;
        };
    }

    @Override
    public int getOrder() {
        return 0;
    }
}
