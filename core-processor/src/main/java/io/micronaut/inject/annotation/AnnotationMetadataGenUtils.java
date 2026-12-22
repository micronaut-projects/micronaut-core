/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.inject.annotation;

import io.micronaut.context.expressions.AbstractEvaluatedExpression;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationDefaultValuesProvider;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GenUtils;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;

import javax.lang.model.element.Modifier;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Responsible for writing class files that are instances of {@link AnnotationMetadata}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@NullUnmarked
@Internal
public final class AnnotationMetadataGenUtils {

    /**
     * Field name for annotation metadata.
     */
    public static final String FIELD_ANNOTATION_METADATA_NAME = "$ANNOTATION_METADATA";
    public static final ClassTypeDef TYPE_ANNOTATION_METADATA = ClassTypeDef.of(AnnotationMetadata.class);

    public static final FieldDef FIELD_ANNOTATION_METADATA = FieldDef.builder(FIELD_ANNOTATION_METADATA_NAME, TYPE_ANNOTATION_METADATA).build();
    public static final ExpressionDef EMPTY_METADATA = TYPE_ANNOTATION_METADATA.getStaticField(
        FieldDef.builder("EMPTY_METADATA", TYPE_ANNOTATION_METADATA).build()
    );

    private static final ClassTypeDef TYPE_DEFAULT_ANNOTATION_METADATA = ClassTypeDef.of(DefaultAnnotationMetadata.class);
    private static final ClassTypeDef TYPE_DEFAULT_ANNOTATION_METADATA_HIERARCHY = ClassTypeDef.of(AnnotationMetadataHierarchy.class);
    private static final ClassTypeDef TYPE_ANNOTATION_CLASS_VALUE = ClassTypeDef.of(AnnotationClassValue.class);

    private static final String LOAD_CLASS_PREFIX = "$micronaut_load_class_value_";

    // The binary name of an array type, as the annotation metadata records it, spells the array and its component in
    // the descriptors of the JVM: `[[I` for `int[][]`, `[Ljava.lang.String;` for `String[]`
    private static final char ARRAY_OF = '[';
    private static final char COMPONENT_REFERENCE = 'L';
    private static final char COMPONENT_REFERENCE_END = ';';
    private static final char COMPONENT_BOOLEAN = 'Z';
    private static final char COMPONENT_BYTE = 'B';
    private static final char COMPONENT_SHORT = 'S';
    private static final char COMPONENT_CHAR = 'C';
    private static final char COMPONENT_INT = 'I';
    private static final char COMPONENT_LONG = 'J';
    private static final char COMPONENT_FLOAT = 'F';
    private static final char COMPONENT_DOUBLE = 'D';

    private static final Method METHOD_REGISTER_ANNOTATION_DEFAULTS = ReflectionUtils.getRequiredInternalMethod(
        DefaultAnnotationMetadata.class,
        "registerAnnotationDefaults",
        AnnotationClassValue.class,
        Map.class
    );

    private static final Method METHOD_OF_DECLARED = ReflectionUtils.getRequiredInternalMethod(
        DefaultAnnotationMetadata.class,
        "ofDeclared",
        Map.class,
        Map.class,
        Map.class,
        boolean.class,
        boolean.class
    );

    private static final Method METHOD_REGISTER_ANNOTATION_TYPE = ReflectionUtils.getRequiredInternalMethod(
        DefaultAnnotationMetadata.class,
        "registerAnnotationType",
        AnnotationClassValue.class
    );

    private static final Method METHOD_REGISTER_REPEATABLE_ANNOTATIONS = ReflectionUtils.getRequiredInternalMethod(
        DefaultAnnotationMetadata.class,
        "registerRepeatableAnnotations",
        Map.class
    );

    private static final Constructor<?> CONSTRUCTOR_ANNOTATION_METADATA = ReflectionUtils.getRequiredInternalConstructor(
        DefaultAnnotationMetadata.class,
        Map.class,
        Map.class,
        Map.class,
        Map.class,
        Map.class,
        boolean.class,
        boolean.class
    );

    private static final Constructor<?> CONSTRUCTOR_ANNOTATION_METADATA_HIERARCHY = ReflectionUtils.getRequiredInternalConstructor(
        AnnotationMetadataHierarchy.class,
        AnnotationMetadata[].class
    );

    private static final Constructor<?> CONSTRUCTOR_ANNOTATION_VALUE_AND_MAP = ReflectionUtils.getRequiredInternalConstructor(
        AnnotationValue.class,
        String.class,
        Map.class,
        AnnotationDefaultValuesProvider.class
    );

    private static final Constructor<?> CONSTRUCTOR_CLASS_VALUE = ReflectionUtils.getRequiredInternalConstructor(
        AnnotationClassValue.class,
        String.class
    );

    private static final Constructor<?> CONSTRUCTOR_CLASS_VALUE_WITH_CLASS = ReflectionUtils.getRequiredInternalConstructor(
        AnnotationClassValue.class,
        Class.class
    );

    private static final Constructor<?> CONSTRUCTOR_CLASS_VALUE_WITH_INSTANCE = ReflectionUtils.getRequiredInternalConstructor(
        AnnotationClassValue.class,
        Object.class
    );

    private static final Constructor<?> CONSTRUCTOR_CONTEXT_EVALUATED_EXPRESSION = ReflectionUtils.getRequiredInternalConstructor(
        AbstractEvaluatedExpression.class,
        Object.class
    );

    private static final Field ANNOTATION_DEFAULT_VALUES_PROVIDER = ReflectionUtils.getRequiredField(
        AnnotationMetadataSupport.class,
        "ANNOTATION_DEFAULT_VALUES_PROVIDER"
    );

    private AnnotationMetadataGenUtils() {
    }

    /**
     * Instantiate new metadata expression.
     *
     * @param annotationMetadata         The annotation metadata
     * @param loadClassValueExpressionFn The load type expression fn
     * @return The expression
     */
    public static ExpressionDef instantiateNewMetadata(MutableAnnotationMetadata annotationMetadata,
                                                       Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return instantiateInternal(annotationMetadata, loadClassValueExpressionFn);
    }

    /**
     * Instantiate new metadata hierarchy expression.
     *
     * @param hierarchy                  The annotation metadata hierarchy
     * @param loadClassValueExpressionFn The load type expression fn
     * @return The expression
     */
    public static ExpressionDef instantiateNewMetadataHierarchy(AnnotationMetadataHierarchy hierarchy,
                                                                Function<String, ExpressionDef> loadClassValueExpressionFn) {

        if (hierarchy.isEmpty()) {
            return emptyMetadata();
        }
        List<AnnotationMetadata> notEmpty = CollectionUtils.iterableToList(hierarchy)
            .stream().filter(h -> !h.isEmpty()).toList();
        if (notEmpty.size() == 1) {
            return pushNewAnnotationMetadataOrReference(notEmpty.get(0), loadClassValueExpressionFn);
        }

        return TYPE_DEFAULT_ANNOTATION_METADATA_HIERARCHY.instantiate(
            CONSTRUCTOR_ANNOTATION_METADATA_HIERARCHY,

            TYPE_ANNOTATION_METADATA.array().instantiate(
                pushNewAnnotationMetadataOrReference(hierarchy.getRootMetadata(), loadClassValueExpressionFn),
                pushNewAnnotationMetadataOrReference(hierarchy.getDeclaredMetadata(), loadClassValueExpressionFn)
            )
        );
    }

    /**
     * The annotation metadata reference expression.
     *
     * @param annotationMetadata The annotation metadata
     * @return The expression
     */
    public static ExpressionDef annotationMetadataReference(AnnotationMetadataReference annotationMetadata) {
        return ClassTypeDef.of(annotationMetadata.getClassName()).getStaticField(FIELD_ANNOTATION_METADATA);
    }

    /**
     * The empty annotation metadata expression.
     *
     * @return The expression
     */
    public static ExpressionDef emptyMetadata() {
        return TYPE_ANNOTATION_METADATA.getStaticField("EMPTY_METADATA", TYPE_ANNOTATION_METADATA);
    }

    /**
     * Create a new load class value expression function.
     *
     * @param declaringType   The declaring type
     * @param loadTypeMethods The load type methods
     * @return The function
     */
    public static Function<String, ExpressionDef> createLoadClassValueExpressionFn(ClassTypeDef declaringType,
                                                                                   Map<String, MethodDef> loadTypeMethods) {
        return createLoadClassValueExpressionFn(declaringType, loadTypeMethods, null);
    }

    /**
     * Create a new load class value expression function.
     *
     * @param declaringType   The declaring type
     * @param loadTypeMethods The load type methods
     * @param visitorContext  The visitor context, used to leave out the class literal of an inaccessible class
     * @return The function
     * @since 5.2
     */
    public static Function<String, ExpressionDef> createLoadClassValueExpressionFn(ClassTypeDef declaringType,
                                                                                   Map<String, MethodDef> loadTypeMethods,
                                                                                   @Nullable VisitorContext visitorContext) {
        return typeName -> invokeLoadClassValueMethod(declaringType, loadTypeMethods, typeName, visitorContext);
    }

    /**
     * Creates a `getAnnotationMetadata` method.
     *
     * @param owningType         The owning type
     * @param annotationMetadata The annotation metadata
     * @return The new method
     */
    public static MethodDef createGetAnnotationMetadataMethodDef(ClassTypeDef owningType, AnnotationMetadata annotationMetadata) {
        return MethodDef.builder("getAnnotationMetadata").returns(TYPE_ANNOTATION_METADATA)
            .addModifiers(Modifier.PUBLIC)
            .build((aThis, methodParameters) -> {
                // in order to save memory of a method doesn't have any annotations of its own but merely references class metadata
                // then we set up an annotation metadata reference from the method to the class (or inherited method) metadata
                AnnotationMetadata targetAnnotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
                if (targetAnnotationMetadata.isEmpty()) {
                    return AnnotationMetadataGenUtils.EMPTY_METADATA.returning();
                }
                if (targetAnnotationMetadata instanceof AnnotationMetadataReference reference) {
                    return annotationMetadataReference(reference).returning();
                }
                return owningType.getStaticField(FIELD_ANNOTATION_METADATA).returning();
            });
    }

    /**
     * Create annotation metadata field and initialize it to the metadata provided.
     *
     * @param annotationMetadata         The annotation metadata
     * @param loadClassValueExpressionFn The function to get the class value
     * @return The new field
     */
    @Nullable
    public static FieldDef createAnnotationMetadataFieldAndInitialize(AnnotationMetadata annotationMetadata,
                                                                      Function<String, ExpressionDef> loadClassValueExpressionFn) {
        if (annotationMetadata instanceof AnnotationMetadataReference) {
            return null;
        }
        FieldDef.FieldDefBuilder fieldDefBuilder = FieldDef.builder(FIELD_ANNOTATION_METADATA_NAME, TYPE_ANNOTATION_METADATA)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL, Modifier.STATIC);

        ExpressionDef initializer;
        annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        if (annotationMetadata.isEmpty()) {
            initializer = AnnotationMetadataGenUtils.EMPTY_METADATA;
        } else if (annotationMetadata instanceof MutableAnnotationMetadata mutableAnnotationMetadata) {
            initializer = AnnotationMetadataGenUtils.instantiateNewMetadata(mutableAnnotationMetadata, loadClassValueExpressionFn);
        } else if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
            initializer = AnnotationMetadataGenUtils.instantiateNewMetadataHierarchy(annotationMetadataHierarchy, loadClassValueExpressionFn);
        } else {
            throw new IllegalStateException("Unknown annotation metadata: " + annotationMetadata);
        }
        fieldDefBuilder.initializer(initializer);

        return fieldDefBuilder.build();
    }

    /**
     * Adds the annotation metadata defaults statement/s.
     *
     * @param statements                 The statements
     * @param annotationMetadata         The annotation metadata
     * @param loadClassValueExpressionFn The load type expression fn
     */
    public static void addAnnotationDefaults(List<StatementDef> statements,
                                             AnnotationMetadata annotationMetadata,
                                             Function<String, ExpressionDef> loadClassValueExpressionFn) {
        annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
            annotationMetadata = annotationMetadataHierarchy.merge();
        }
        if (annotationMetadata instanceof MutableAnnotationMetadata mutableAnnotationMetadata) {
            AnnotationMetadataGenUtils.addAnnotationDefaults(
                statements,
                mutableAnnotationMetadata,
                loadClassValueExpressionFn
            );
        } else if (!annotationMetadata.isEmpty()) {
            throw new IllegalStateException("Unknown annotation metadata: " + annotationMetadata);
        } else {
            return;
        }
    }

    private static ExpressionDef. InvokeStaticMethod invokeLoadClassValueMethod(ClassTypeDef declaringType,
                                                                               Map<String, MethodDef> loadTypeMethods,
                                                                               String typeName,
                                                                               @Nullable VisitorContext visitorContext) {
        final MethodDef loadTypeGeneratorMethod = loadTypeMethods.computeIfAbsent(typeName, type -> {

            final String methodName = LOAD_CLASS_PREFIX + loadTypeMethods.size();
            // The component of an array decides: its name is what the source of the literal spells, and whether the
            // compilation reaches it is what the literal needs, the array type itself having no class of its own
            String componentName = componentName(typeName);
            boolean primitive = componentName != null && TypeDef.of(componentName) instanceof TypeDef.Primitive;
            ClassElement classElement = visitorContext == null || componentName == null || primitive
                ? null
                : visitorContext.getClassElement(componentName).orElse(null);

            if (componentName == null
                || nameOnly(classElement, visitorContext, NameUtils.getPackageName(declaringType.getName()), primitive)) {
                // The class literal of an inaccessible class fails at runtime anyway, and neither it nor the literal
                // of a class the compilation cannot resolve compiles as source
                return MethodDef.builder(methodName)
                    .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                    .returns(TYPE_ANNOTATION_CLASS_VALUE)
                    .buildStatic(methodParameters -> TYPE_ANNOTATION_CLASS_VALUE.instantiate(
                        CONSTRUCTOR_CLASS_VALUE,
                        ExpressionDef.constant(typeName)
                    ).returning());
            }

            // This logic will generate a method such as the following, allowing non-dynamic classloading:
            //
            // AnnotationClassValue $micronaut_load_class_value_0() {
            //     try {
            //          return new AnnotationClassValue(test.MyClass.class);
            //     } catch(Throwable e) {
            //          return new AnnotationClassValue("test.MyClass");
            //     }
            // }

            return MethodDef.builder(methodName)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .returns(TYPE_ANNOTATION_CLASS_VALUE)
                .buildStatic(methodParameters -> StatementDef.doTry(
                    TYPE_ANNOTATION_CLASS_VALUE.instantiate(
                        CONSTRUCTOR_CLASS_VALUE_WITH_CLASS,
                        ExpressionDef.constant(typeDefOf(typeName, componentName, primitive, classElement))
                    ).returning()
                ).doCatch(Throwable.class, exceptionVar -> TYPE_ANNOTATION_CLASS_VALUE.instantiate(
                    CONSTRUCTOR_CLASS_VALUE,
                    ExpressionDef.constant(typeName)
                ).returning()));
        });

        return declaringType.invokeStatic(loadTypeGeneratorMethod);
    }

    /**
     * Whether the class value is written by name alone, without the class literal that the method below falls back
     * from at runtime.
     *
     * @param classElement   The class of the value, or of the component of an array, where the compilation resolves it
     * @param visitorContext The visitor context, null where the writer has none
     * @param packageName    The package of the class being written
     * @param primitive      Whether the value is a primitive type, or an array of one, which is always reachable
     * @return Whether the name alone is written
     */
    private static boolean nameOnly(@Nullable ClassElement classElement,
                                    @Nullable VisitorContext visitorContext,
                                    String packageName,
                                    boolean primitive) {
        if (visitorContext == null || primitive) {
            return false;
        }
        if (classElement == null) {
            // Not a class of the compilation or of its classpath: an optional class named by the metadata of a
            // dependency, for one. Source does not compile with its literal, while bytecode falls back at runtime
            return visitorContext.isWritingJavaSource();
        }
        return !isAccessibleFrom(classElement, packageName);
    }

    private static boolean isAccessibleFrom(ClassElement classElement, String packageName) {
        ClassElement type = classElement;
        while (type != null) {
            if (!type.isPublic() && (type.isPrivate() || !type.getPackageName().equals(packageName))) {
                return false;
            }
            type = type.getEnclosingType().orElse(null);
        }
        return true;
    }

    /**
     * The name the source of a class literal spells for a by-name class reference: the name itself, or, for an array
     * type, the name of the component the array is of.
     *
     * @param typeName The fully qualified (binary) class name
     * @return The name, or null where the binary name of an array holds a descriptor that is none of the JVM's
     */
    @Nullable
    private static String componentName(String typeName) {
        int dimensions = arrayDimensions(typeName);
        if (dimensions == 0) {
            return typeName;
        }
        String descriptor = typeName.substring(dimensions);
        if (descriptor.length() > 2
            && descriptor.charAt(0) == COMPONENT_REFERENCE
            && descriptor.charAt(descriptor.length() - 1) == COMPONENT_REFERENCE_END) {
            return descriptor.substring(1, descriptor.length() - 1);
        }
        if (descriptor.length() != 1) {
            return null;
        }
        return switch (descriptor.charAt(0)) {
            case COMPONENT_BOOLEAN -> ClassUtils.PRIMITIVE_TYPE_NAME_BOOLEAN;
            case COMPONENT_BYTE -> ClassUtils.PRIMITIVE_TYPE_NAME_BYTE;
            case COMPONENT_SHORT -> ClassUtils.PRIMITIVE_TYPE_NAME_SHORT;
            case COMPONENT_CHAR -> ClassUtils.PRIMITIVE_TYPE_NAME_CHAR;
            case COMPONENT_INT -> ClassUtils.PRIMITIVE_TYPE_NAME_INT;
            case COMPONENT_LONG -> ClassUtils.PRIMITIVE_TYPE_NAME_LONG;
            case COMPONENT_FLOAT -> ClassUtils.PRIMITIVE_TYPE_NAME_FLOAT;
            case COMPONENT_DOUBLE -> ClassUtils.PRIMITIVE_TYPE_NAME_DOUBLE;
            default -> null;
        };
    }

    /**
     * The type whose class literal is written for a by-name class reference, an array type included.
     *
     * @param typeName      The fully qualified (binary) class name
     * @param componentName The name of the class itself, or of the component an array is of
     * @param primitive     Whether the component is a primitive type
     * @param classElement  The component's class, where the compilation resolves it
     * @return The type definition
     */
    private static TypeDef typeDefOf(String typeName,
                                     String componentName,
                                     boolean primitive,
                                     @Nullable ClassElement classElement) {
        TypeDef component = primitive
            ? TypeDef.primitive(componentName)
            : classTypeDefOf(componentName, classElement);
        int dimensions = arrayDimensions(typeName);
        return dimensions == 0 ? component : component.array(dimensions);
    }

    /**
     * The number of dimensions the binary name of a type spells, which is none for a type that is not an array.
     *
     * @param typeName The fully qualified (binary) class name
     * @return The number of dimensions
     */
    private static int arrayDimensions(String typeName) {
        int dimensions = 0;
        while (dimensions < typeName.length() && typeName.charAt(dimensions) == ARRAY_OF) {
            dimensions++;
        }
        return dimensions;
    }

    /**
     * Builds a {@link ClassTypeDef} for an arbitrary, by-name class reference (e.g. an annotation
     * member's class value), correctly flagging it as an inner (member) class when its binary name
     * contains a {@code $} that isn't the leading character of the simple name - the JVM's own nested
     * class separator - as opposed to a Micronaut-generated name, which always leads with {@code $}
     * (e.g. {@code $Foo$Bar}) despite denoting a single, flat top-level class.
     *
     * <p>Where the compilation resolves the class, the element says whether it is a member class, and the name is
     * only read when it does not: a top-level class whose own name contains {@code $} is not a member class.</p>
     *
     * @param typeName     The fully qualified (binary) class name
     * @param classElement The class, where the compilation resolves it
     * @return The class type definition
     */
    private static ClassTypeDef classTypeDefOf(String typeName, @Nullable ClassElement classElement) {
        if (classElement != null) {
            return ClassTypeDef.of(typeName, classElement.getEnclosingType().isPresent());
        }
        int simpleNameStart = typeName.lastIndexOf('.') + 1;
        boolean isInner = simpleNameStart < typeName.length()
            && typeName.charAt(simpleNameStart) != '$'
            && typeName.indexOf('$', simpleNameStart + 1) != -1;
        return ClassTypeDef.of(typeName, isInner);
    }

    private static void addAnnotationDefaults(List<StatementDef> statements,
                                              MutableAnnotationMetadata annotationMetadata,
                                              Function<String, ExpressionDef> loadClassValueExpressionFn) {
        final Map<String, Map<CharSequence, Object>> annotationDefaultValues = annotationMetadata.annotationDefaultValues;

        if (CollectionUtils.isNotEmpty(annotationDefaultValues)) {
            addAnnotationDefaultsInternal(statements, annotationDefaultValues, new HashSet<>(), loadClassValueExpressionFn);
        }
        if (annotationMetadata.annotationRepeatableContainer != null && !annotationMetadata.annotationRepeatableContainer.isEmpty()) {
            Map<String, String> annotationRepeatableContainer = new LinkedHashMap<>(annotationMetadata.annotationRepeatableContainer);
            AnnotationMetadataSupport.getCoreRepeatableAnnotationsContainers().forEach(annotationRepeatableContainer::remove);
            AnnotationMetadataSupport.registerRepeatableAnnotations(annotationRepeatableContainer);
            if (!annotationRepeatableContainer.isEmpty()) {
                statements.add(
                    TYPE_DEFAULT_ANNOTATION_METADATA.invokeStatic(
                        METHOD_REGISTER_REPEATABLE_ANNOTATIONS,
                        stringMapOf(annotationRepeatableContainer, loadClassValueExpressionFn)
                    )
                );
            }
        }
    }

    private static void addAnnotationDefaultsInternal(List<StatementDef> statements,
                                                      Map<String, Map<CharSequence, Object>> annotationDefaultValues,
                                                      Set<String> writtenAnnotations,
                                                      Function<String, ExpressionDef> loadClassValueExpressionFn) {
        for (Map.Entry<String, Map<CharSequence, Object>> entry : annotationDefaultValues.entrySet()) {
            addAnnotationDefaultsInternal(statements,
                writtenAnnotations,
                entry.getKey(),
                entry.getValue(),
                loadClassValueExpressionFn);
        }
    }

    private static void addAnnotationDefaultsInternal(List<StatementDef> statements,
                                                      Set<String> writtenAnnotations,
                                                      String annotationName,
                                                      Map<CharSequence, Object> annotationValues,
                                                      Function<String, ExpressionDef> loadClassValueExpressionFn) {
        final boolean typeOnly = CollectionUtils.isEmpty(annotationValues);

        // skip the types the runtime registers itself; not those registered by code that ran in this JVM, which would
        // make the generated class depend on what ran before the compilation, as in a compiler embedded in a running application
        if (typeOnly && AnnotationMetadataSupport.isCoreAnnotationType(annotationName)
            || AnnotationMetadataSupport.getCoreAnnotationDefaults().containsKey(annotationName)) {
            return;
        }

        if (!writtenAnnotations.add(annotationName)) {
            return;
        }

        for (Map.Entry<CharSequence, Object> values : annotationValues.entrySet()) {
            Object value = values.getValue();
            if (value instanceof AnnotationValue<?> annotationValue && CollectionUtils.isNotEmpty(annotationValue.getDefaultValues())) {
                addAnnotationDefaultsInternal(
                    statements,
                    writtenAnnotations,
                    annotationValue.getAnnotationName(),
                    annotationValue.getDefaultValues(),
                    loadClassValueExpressionFn
                );
            }
        }

        if (!typeOnly) {
            statements.add(
                TYPE_DEFAULT_ANNOTATION_METADATA.invokeStatic(
                    METHOD_REGISTER_ANNOTATION_DEFAULTS,
                    loadClassValueExpressionFn.apply(annotationName),
                    stringMapOf(annotationValues, loadClassValueExpressionFn)
                )
            );
        } else {
            statements.add(
                TYPE_DEFAULT_ANNOTATION_METADATA.invokeStatic(
                    METHOD_REGISTER_ANNOTATION_TYPE,
                    loadClassValueExpressionFn.apply(annotationName)
                )
            );
        }
        writtenAnnotations.add(annotationName);
    }

    private static ExpressionDef instantiateInternal(MutableAnnotationMetadata annotationMetadata,
                                                     Function<String, ExpressionDef> loadClassValueExpressionFn) {
        Map<String, List<String>> annotationsByStereotype = annotationMetadata.annotationsByStereotype;
        if (annotationMetadata.getSourceRetentionAnnotations() != null && annotationsByStereotype != null) {
            annotationsByStereotype = new LinkedHashMap<>(annotationsByStereotype);
            for (String sourceRetentionAnnotation : annotationMetadata.getSourceRetentionAnnotations()) {
                annotationsByStereotype.remove(sourceRetentionAnnotation);
            }
        }
        Set<String> sourceRetentionAnnotations = annotationMetadata.getSourceRetentionAnnotations();
        if (Objects.equals(withoutSourceRetention(annotationMetadata.declaredAnnotations, sourceRetentionAnnotations),
                withoutSourceRetention(annotationMetadata.allAnnotations, sourceRetentionAnnotations))
            && Objects.equals(withoutSourceRetention(annotationMetadata.declaredStereotypes, sourceRetentionAnnotations),
                withoutSourceRetention(annotationMetadata.allStereotypes, sourceRetentionAnnotations))) {
            // The element declares everything it has (nothing is inherited): emit the maps once and share them,
            // instead of building identical declared and all maps
            return TYPE_DEFAULT_ANNOTATION_METADATA.invokeStatic(
                METHOD_OF_DECLARED,
                pushCreateAnnotationData(annotationMetadata.declaredAnnotations, sourceRetentionAnnotations, loadClassValueExpressionFn),
                pushCreateAnnotationData(annotationMetadata.declaredStereotypes, sourceRetentionAnnotations, loadClassValueExpressionFn),
                GenUtils.stringMapOf(annotationsByStereotype, false, Collections.emptyList(), GenUtils::listOfString),
                ExpressionDef.constant(annotationMetadata.hasPropertyExpressions()),
                ExpressionDef.constant(annotationMetadata.hasEvaluatedExpressions())
            );
        }
        return TYPE_DEFAULT_ANNOTATION_METADATA
            .instantiate(
                CONSTRUCTOR_ANNOTATION_METADATA,

                // 1st argument: the declared annotations
                pushCreateAnnotationData(annotationMetadata.declaredAnnotations, annotationMetadata.getSourceRetentionAnnotations(), loadClassValueExpressionFn),
                // 2nd argument: the declared stereotypes
                pushCreateAnnotationData(annotationMetadata.declaredStereotypes, annotationMetadata.getSourceRetentionAnnotations(), loadClassValueExpressionFn),
                // 3rd argument: all stereotypes
                pushCreateAnnotationData(annotationMetadata.allStereotypes, annotationMetadata.getSourceRetentionAnnotations(), loadClassValueExpressionFn),
                // 4th argument: all annotations
                pushCreateAnnotationData(annotationMetadata.allAnnotations, annotationMetadata.getSourceRetentionAnnotations(), loadClassValueExpressionFn),
                // 5th argument: annotations by stereotype,
                GenUtils.stringMapOf(annotationsByStereotype, false, Collections.emptyList(), GenUtils::listOfString),
                // 6th argument: has property expressions,
                ExpressionDef.constant(annotationMetadata.hasPropertyExpressions()),
                // 7th argument: has evaluated expressions
                ExpressionDef.constant(annotationMetadata.hasEvaluatedExpressions())
            );
    }

    @Nullable
    private static Map<String, Map<CharSequence, Object>> withoutSourceRetention(@Nullable Map<String, Map<CharSequence, Object>> annotationData,
                                                                               @Nullable Set<String> sourceRetentionAnnotations) {
        if (annotationData == null || sourceRetentionAnnotations == null || sourceRetentionAnnotations.isEmpty()) {
            return annotationData;
        }
        Map<String, Map<CharSequence, Object>> filtered = new LinkedHashMap<>(annotationData);
        filtered.keySet().removeAll(sourceRetentionAnnotations);
        return filtered;
    }

    private static ExpressionDef pushCreateAnnotationData(Map<String, Map<CharSequence, Object>> annotationData,
                                                          Set<String> sourceRetentionAnnotations,
                                                          Function<String, ExpressionDef> loadClassValueExpressionFn) {
        if (annotationData != null) {
            annotationData = new LinkedHashMap<>(annotationData);
            for (String sourceRetentionAnnotation : sourceRetentionAnnotations) {
                annotationData.remove(sourceRetentionAnnotation);
            }
        }

        return GenUtils.stringMapOf(annotationData, false, Collections.emptyMap(),
            attributes -> GenUtils.stringMapOf(writableValues(attributes), true, null,
                value -> asValueExpression(value, loadClassValueExpressionFn)));
    }

    /**
     * Creates the expression of a map of the given annotation values, in the form the annotation metadata
     * records them.
     *
     * @param values                   The values by member name
     * @param loadClassValueExpressionFn The function creating the expression loading a class value
     * @return The expression of an immutable map
     * @since 5.3.0
     */
    public static ExpressionDef valuesMapExpression(Map<CharSequence, Object> values,
                                                    Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return stringMapOf(values, loadClassValueExpressionFn);
    }

    private static ExpressionDef asValueExpression(Object value,
                                                   Function<String, ExpressionDef> loadClassValueExpressionFn) {
        if (value == null) {
            throw new IllegalStateException("Cannot map null value");
        }
        if (value instanceof Enum<?> anEnum) {
            return ExpressionDef.constant(anEnum.name());
        }
        if (value instanceof Boolean || value instanceof String || value instanceof Number || value instanceof Character) {
            return ExpressionDef.constant(value);
        }
        if (value instanceof AnnotationClassValue<?> acv) {
            if (acv.isInstantiated()) {
                return TYPE_ANNOTATION_CLASS_VALUE
                    .instantiate(CONSTRUCTOR_CLASS_VALUE_WITH_INSTANCE,
                        ClassTypeDef.of(acv.getName()).instantiate()
                    );
            } else {
                return loadClassValueExpressionFn.apply(acv.getName());
            }
        }
        if (value.getClass().isArray()) {
            Class<?> arrayComponentType = value.getClass().getComponentType();
            if (Enum.class.isAssignableFrom(arrayComponentType)) {
                // Express enums as strings
                arrayComponentType = String.class;
            }
            if (getArray(value).length == 0 && arrayComponentType.isAnnotation()) {
                // An empty array carries no values, so its component type is unobservable except through the
                // array's own class. A typed empty array is a hard reference to that type in the generated class,
                // which fails class loading when the type is only on the compile classpath (for example a
                // compileOnly annotation type such as a swagger annotation), and the bean definition is then
                // silently skipped. Emit it untyped instead, as empty collections already are below.
                return ExpressionDef.constant(new Object[0]);
            }
            return TypeDef.of(arrayComponentType).array().instantiate(Arrays.stream(getArray(value))
                .map(v -> asValueExpression(v, loadClassValueExpressionFn))
                .toList());
        }
        if (value instanceof Collection<?> collection) {
            if (collection.isEmpty()) {
                return ExpressionDef.constant(new Object[0]);
            }
            Class<?> componentType = null;
            for (Object o : collection) {
                if (componentType == null) {
                    componentType = o.getClass();
                } else if (!o.getClass().equals(componentType)) {
                    componentType = Object.class;
                    break;
                }
            }
            if (Enum.class.isAssignableFrom(componentType)) {
                // Express enums as strings
                componentType = String.class;
            }
            return TypeDef.of(componentType).array()
                .instantiate(collection.stream().map(i -> asValueExpression(i, loadClassValueExpressionFn)).toList());
        }
        if (value instanceof AnnotationValue<?> data) {
            return ClassTypeDef.of(AnnotationValue.class)
                .instantiate(
                    CONSTRUCTOR_ANNOTATION_VALUE_AND_MAP,
                    ExpressionDef.constant(data.getAnnotationName()),
                    stringMapOf(writableValues(data), loadClassValueExpressionFn),
                    ClassTypeDef.of(AnnotationMetadataSupport.class).getStaticField(ANNOTATION_DEFAULT_VALUES_PROVIDER)
                );
        }
        if (value instanceof EvaluatedExpressionReference expressionReference) {
            Object annotationValue = expressionReference.annotationValue();
            if (annotationValue instanceof String || annotationValue instanceof String[]) {
                return ClassTypeDef.of(expressionReference.expressionClassName())
                    .instantiate(
                        CONSTRUCTOR_CONTEXT_EVALUATED_EXPRESSION,

                        ExpressionDef.constant(annotationValue)
                    );
            } else {
                throw new IllegalStateException();
            }
        }
        throw new IllegalStateException("Unsupported Map value:  " + value + " " + value.getClass().getName());
    }

    /**
     * The values of an annotation as they are written: the reserved {@link AnnotationUtil#STEREOTYPES_MEMBER}
     * member keeps only the retained annotations that are available at runtime, and is dropped when none is.
     *
     * @param values The annotation values
     * @return The values to write
     */
    private static Map<CharSequence, Object> writableValues(Map<CharSequence, Object> values) {
        Object retained = values.get(AnnotationUtil.STEREOTYPES_MEMBER);
        if (retained == null) {
            return values;
        }
        Object[] stereotypes = retained instanceof Collection<?> collection ? collection.toArray() : (Object[]) retained;
        List<AnnotationValue<?>> runtimeStereotypes = new ArrayList<>(stereotypes.length);
        for (Object stereotype : stereotypes) {
            if (stereotype instanceof AnnotationValue<?> annotationValue && annotationValue.getRetentionPolicy() == RetentionPolicy.RUNTIME) {
                runtimeStereotypes.add(annotationValue);
            }
        }
        Map<CharSequence, Object> writable = new LinkedHashMap<>(values);
        if (runtimeStereotypes.isEmpty()) {
            writable.remove(AnnotationUtil.STEREOTYPES_MEMBER);
        } else {
            writable.put(AnnotationUtil.STEREOTYPES_MEMBER, runtimeStereotypes.toArray(AnnotationValue[]::new));
        }
        return writable;
    }

    private static Map<CharSequence, Object> writableValues(AnnotationValue<?> annotationValue) {
        if (!annotationValue.contains(AnnotationUtil.STEREOTYPES_MEMBER)) {
            return annotationValue.getValues();
        }
        Map<CharSequence, Object> values = new LinkedHashMap<>(annotationValue.getValues());
        values.put(AnnotationUtil.STEREOTYPES_MEMBER, annotationValue.getAnnotations(AnnotationUtil.STEREOTYPES_MEMBER).toArray(AnnotationValue[]::new));
        return writableValues(values);
    }

    private static <T> ExpressionDef stringMapOf(Map<? extends CharSequence, T> annotationData,
                                                 Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return GenUtils.stringMapOf(
            annotationData,
            true,
            null,
            AnnotationMetadataGenUtils::isSupportedMapValue,
            o -> asValueExpression(o, loadClassValueExpressionFn)
        );
    }

    private static ExpressionDef pushNewAnnotationMetadataOrReference(AnnotationMetadata annotationMetadata,
                                                                      Function<String, ExpressionDef> loadClassValueExpressionFn) {
        annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
            // Synthetic property getters / setters can consist of field + (setter / getter) annotation hierarchy
            annotationMetadata = MutableAnnotationMetadata.of(annotationMetadataHierarchy);
        }
        if (annotationMetadata.isEmpty()) {
            return emptyMetadata();
        } else if (annotationMetadata instanceof MutableAnnotationMetadata mutableAnnotationMetadata) {
            return instantiateNewMetadata(mutableAnnotationMetadata, loadClassValueExpressionFn);
        } else if (annotationMetadata instanceof AnnotationMetadataReference reference) {
            return annotationMetadataReference(reference);
        } else {
            throw new IllegalStateException("Unknown annotation metadata: " + annotationMetadata);
        }
    }

    private static Object[] getArray(Object val) {
        if (val instanceof Object[]) {
            return (Object[]) val;
        }
        Object[] outputArray = new Object[Array.getLength(val)];
        for (int i = 0; i < outputArray.length; ++i) {
            outputArray[i] = Array.get(val, i);
        }
        return outputArray;
    }

    private static boolean isSupportedMapValue(Object value) {
        if (value == null) {
            return false;
        } else if (value instanceof Boolean) {
            return true;
        } else if (value instanceof String) {
            return true;
        } else if (value instanceof AnnotationClassValue<?>) {
            return true;
        } else if (value instanceof Enum<?>) {
            return true;
        } else if (value.getClass().isArray()) {
            return true;
        } else if (value instanceof Collection<?>) {
            return true;
        } else if (value instanceof Map) {
            return true;
        } else if (value instanceof Long) {
            return true;
        } else if (value instanceof Double) {
            return true;
        } else if (value instanceof Float) {
            return true;
        } else if (value instanceof Byte) {
            return true;
        } else if (value instanceof Short) {
            return true;
        } else if (value instanceof Character) {
            return true;
        } else if (value instanceof Number) {
            return true;
        } else if (value instanceof AnnotationValue<?>) {
            return true;
        } else if (value instanceof EvaluatedExpressionReference) {
            return true;
        } else if (value instanceof Class<?>) {
            // The class should be added as AnnotationClassValue
            return false;
        }
        return false;
    }

}
