/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.python.processing.element;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.python.processing.PythonProcessingEnvironment;
import io.micronaut.python.processing.model.ArgumentDef;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.model.FunctionDef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents a Python constructor as a Micronaut {@link ConstructorElement}.
 * <p>
 * This class wraps a {@link PythonMethodElement} representing a constructor
 * (a method with name "__init__") and provides the {@link ConstructorElement} interface.
 * </p>
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
@Experimental
public final class PythonConstructorElement extends PythonMethodElement implements ConstructorElement {
    private static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    private static final String SERDE_REQUIRED = "required";
    private ParameterElement[] constructorParameters;

    private final PythonProcessingEnvironment constructorEnvironment;

    /**
     * Constructs a new {@code PythonConstructorElement} from the given {@code FunctionDef}.
     *
     * @param constructorDef the constructor function definition; must not be {@code null}
     * @param environment the Python processing environment; must not be {@code null}
     * @param declaringType the class that declares this constructor; must not be {@code null}
     * @param owningType the class that owns this constructor (may be a subclass); must not be {@code null}
     * @param metadataFactory the annotation metadata factory; must not be {@code null}
     * @throws NullPointerException if any parameter is {@code null}
     */
    public PythonConstructorElement(FunctionDef constructorDef,
                                    PythonProcessingEnvironment environment,
                                    AbstractPythonClassElement declaringType,
                                    AbstractPythonClassElement owningType,
                                    ElementAnnotationMetadataFactory metadataFactory) {
        this(constructorDef, environment, declaringType, owningType, metadataFactory, null);
    }

    private PythonConstructorElement(FunctionDef constructorDef,
                                     PythonProcessingEnvironment environment,
                                     ClassElement declaringType,
                                     ClassElement owningType,
                                     ElementAnnotationMetadataFactory metadataFactory,
                                     @Nullable AnnotationMetadata presetAnnotationMetadata) {
        super(constructorDef, environment, declaringType, owningType, metadataFactory, presetAnnotationMetadata);
        this.constructorEnvironment = environment;
        if (presetAnnotationMetadata == null) {
            ClassDef classDef = constructorDef.declaringClass();
            if (classDef != null && owningType.hasDeclaredStereotype(ConfigurationReader.class)) {
                for (DecoratorDef decorator : classDef.decorators()) {
                    if (isDataclassDecorator(decorator)) {
                        // data classes use configuration inject
                        annotate(ConfigurationInject.class);
                        break;
                    }
                }
            }
        }
    }

    private static boolean isDataclassDecorator(DecoratorDef decorator) {
        String name = decorator.name();
        return "dataclass".equals(name)
            || "dataclasses.dataclass".equals(name)
            || "dataclasses.dataclass".equals(decorator.annotationName());
    }

    @Override
    public boolean isPublic() {
        return true;
    }

    @Override
    public String getName() {
        // Micronaut's bean/introspection writers distinguish constructors from
        // factory methods by the logical JVM constructor name. The underlying
        // FunctionDef still represents Python's __init__ method.
        return "<init>";
    }

    @Override
    public ParameterElement[] getParameters() {
        if (constructorParameters == null) {
            ParameterElement[] parameters = super.getParameters();
            List<ArgumentDef> arguments = getNativeType().arguments().arguments();
            Map<String, ArgumentDef> argumentsByName = new LinkedHashMap<>(arguments.size());
            for (ArgumentDef argument : arguments) {
                argumentsByName.put(argument.name(), argument);
            }
            for (int i = 0; i < parameters.length; i++) {
                ArgumentDef argument = argumentsByName.get(parameters[i].getName());
                if (argument == null) {
                    continue;
                }
                if (argument.hasDefaultValue()) {
                    if (parameters[i] instanceof PythonParameterElement pythonParameter && pythonParameter.getType().isPrimitive()) {
                        // null stands for an argument that is not given, which gets the default: a primitive
                        // (count: int = 5) is taken as its wrapper, so that a deserializer can leave it out
                        parameters[i] = pythonParameter.withBoxedPrimitiveType();
                    }
                    if (!parameters[i].hasDeclaredAnnotation(AnnotationUtil.NULLABLE)) {
                        parameters[i].annotate(AnnotationUtil.NULLABLE);
                    }
                } else if (!argument.variadic()
                    && !parameters[i].isNullable()
                    && !parameters[i].getType().isOptional()
                    && !parameters[i].hasAnnotation(SERDE_CONFIG)) {
                    // Python cannot call the constructor without this argument: a deserializer has to
                    // reject a document that omits it, rather than construct the object with None. An
                    // Optional[str] (a java.util.Optional) is empty instead, as str | None is None.
                    parameters[i].annotate(SERDE_CONFIG, builder -> builder.member(SERDE_REQUIRED, true));
                }
            }
            constructorParameters = parameters;
        }
        return constructorParameters.clone();
    }

    @Override
    public ClassElement getReturnType() {
        // Constructor return type is the declaring class
        return getDeclaringType();
    }

    @Override
    protected PythonConstructorElement copyThis() {
        return new PythonConstructorElement(
            getNativeType(),
            constructorEnvironment,
            getDeclaringType(),
            getOwningType(),
            getElementAnnotationMetadataFactory(),
            null
        );
    }

    @Override
    public MethodElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        PythonConstructorElement constructorElement = new PythonConstructorElement(
            getNativeType(),
            constructorEnvironment,
            getDeclaringType(),
            getOwningType(),
            getElementAnnotationMetadataFactory(),
            annotationMetadata
        );
        copyValues(constructorElement);
        constructorElement.presetAnnotationMetadata = annotationMetadata;
        return constructorElement;
    }

    @Override
    public MethodElement withNewOwningType(ClassElement owningType) {
        PythonConstructorElement constructorElement = new PythonConstructorElement(
            getNativeType(),
            constructorEnvironment,
            getDeclaringType(),
            owningType,
            getElementAnnotationMetadataFactory(),
            null
        );
        copyValues(constructorElement);
        return constructorElement;
    }
}
