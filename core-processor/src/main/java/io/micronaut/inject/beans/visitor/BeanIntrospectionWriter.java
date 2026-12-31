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
package io.micronaut.inject.beans.visitor;

import io.micronaut.core.type.Buildable;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.graal.GraalReflectionConfigurer;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospectionReference;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.annotation.AnnotationMetadataGenUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.AnnotationMetadataReference;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.beans.AbstractEnumBeanIntrospectionAndReference;
import io.micronaut.inject.beans.AbstractInitializableBeanIntrospection;
import io.micronaut.inject.beans.AbstractInitializableBeanIntrospectionAndReference;
import io.micronaut.inject.beans.GeneratedBeanTypeHierarchy;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.ArgumentExpUtils;
import io.micronaut.inject.writer.DispatchWriter;
import io.micronaut.inject.writer.EvaluatedExpressionProcessor;
import io.micronaut.inject.writer.GenUtils;
import io.micronaut.inject.writer.MethodGenUtils;
import io.micronaut.inject.writer.OriginatingElements;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.annotation.ElementType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A class file writer that writes a {@link BeanIntrospectionReference} and associated
 * {@link BeanIntrospection} for the given class.
 *
 * @author graemerocher
 * @author Denis Stepanov
 * @since 1.1
 */
@NullUnmarked
@Internal
final class BeanIntrospectionWriter implements OriginatingElements, Buildable<List<OutputObjectDef>> {
    private static final String INTROSPECTION_SUFFIX = "$Introspection";
    /**
     * The longest name a generated introspection may have. The name is used as a single file name
     * component, and file systems commonly cap those at 255 bytes.
     */
    private static final int MAX_INTROSPECTION_NAME_LENGTH = 240;

    private static final String FIELD_CONSTRUCTOR_ANNOTATION_METADATA = "$FIELD_CONSTRUCTOR_ANNOTATION_METADATA";
    private static final String FIELD_CONSTRUCTOR_ARGUMENTS = "$CONSTRUCTOR_ARGUMENTS";
    private static final String FIELD_BEAN_PROPERTIES_REFERENCES = "$PROPERTIES_REFERENCES";
    private static final String FIELD_BEAN_METHODS_REFERENCES = "$METHODS_REFERENCES";
    private static final String FIELD_BEAN_CONSTRUCTORS_REFERENCES = "$CONSTRUCTORS_REFERENCES";
    private static final String FIELD_ENUM_CONSTANTS_REFERENCES = "$ENUM_CONSTANTS_REFERENCES";
    private static final String FIELD_TYPE_ARGUMENTS = "$TYPE_ARGUMENTS";
    private static final String METADATA_METHOD_SUFFIX = "$metadata";
    /**
     * The name the JDK gives the synthetic enclosing instance parameter of an inner class constructor.
     */
    private static final String ENCLOSING_INSTANCE_PARAMETER_NAME = "this$0";
    private static final java.lang.reflect.Method FIND_PROPERTY_BY_INDEX_METHOD =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "getPropertyByIndex", int.class);

    private static final java.lang.reflect.Method SEPARATES_DECLARATIONS_METHOD = ReflectionUtils.getRequiredMethod(
        BeanIntrospection.class,
        "separatesDeclarations"
    );

    private static final java.lang.reflect.Method FIND_INDEXED_PROPERTY_METHOD =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "findIndexedProperty", Class.class, String.class);

    private static final java.lang.reflect.Method GET_INDEXED_PROPERTIES =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "getIndexedProperties", Class.class);

    private static final java.lang.reflect.Method GET_TYPE_ARGUMENTS_MAP_METHOD =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "getTypeArgumentsMap");

    private static final java.lang.reflect.Method BUILD_TYPE_HIERARCHY_METHOD =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "buildTypeHierarchy");

    private static final java.lang.reflect.Constructor<?> BEAN_TYPE_HIERARCHY_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        GeneratedBeanTypeHierarchy.class, Class.class, AnnotationClassValue[].class, int[][].class, int[][].class, BeanIntrospection.class);

    private static final java.lang.reflect.Method GET_BP_INDEXED_SUBSET_METHOD =
        ReflectionUtils.getRequiredInternalMethod(AbstractInitializableBeanIntrospection.class, "getBeanPropertiesIndexedSubset", int[].class);

    private static final java.lang.reflect.Constructor<?> BEAN_METHOD_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospection.BeanMethodRef.class,
        Argument.class,
        String.class,
        AnnotationMetadata.class,
        Argument[].class,
        int.class
    );

    private static final java.lang.reflect.Constructor<?> ENUM_CONSTANT_DYNAMIC_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractEnumBeanIntrospectionAndReference.EnumConstantDynamicRef.class,
        AnnotationClassValue.class,
        String.class,
        AnnotationMetadata.class
    );

    private static final java.lang.reflect.Constructor<?> ENUM_CONSTANT_OBJECT_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractEnumBeanIntrospectionAndReference.EnumConstantObjectRef.class,
        Object.class,
        AnnotationMetadata.class
    );

    private static final java.lang.reflect.Constructor<?> INTROSPECTION_SUPER_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospectionAndReference.class,
        Class.class,
        AnnotationMetadata.class,
        AnnotationMetadata.class,
        Argument[].class,
        AbstractInitializableBeanIntrospection.BeanPropertyRef[].class,
        AbstractInitializableBeanIntrospection.BeanMethodRef[].class
    );

    private static final java.lang.reflect.Constructor<?> INTROSPECTION_SUPER_CONSTRUCTOR_WITH_CONSTRUCTORS = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospectionAndReference.class,
        Class.class,
        AnnotationMetadata.class,
        AnnotationMetadata.class,
        Argument[].class,
        AbstractInitializableBeanIntrospection.BeanPropertyRef[].class,
        AbstractInitializableBeanIntrospection.BeanMethodRef[].class,
        AbstractInitializableBeanIntrospection.BeanConstructorRef[].class
    );

    private static final java.lang.reflect.Constructor<?> BEAN_CONSTRUCTOR_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospection.BeanConstructorRef.class,
        AnnotationMetadata.class,
        Argument[].class,
        int.class,
        boolean.class
    );

    private static final java.lang.reflect.Constructor<?> ENUM_INTROSPECTION_SUPER_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractEnumBeanIntrospectionAndReference.class,
        Class.class,
        AnnotationMetadata.class,
        AnnotationMetadata.class,
        Argument[].class,
        AbstractInitializableBeanIntrospection.BeanPropertyRef[].class,
        AbstractInitializableBeanIntrospection.BeanMethodRef[].class,
        AbstractEnumBeanIntrospectionAndReference.EnumConstantDynamicRef[].class
    );

    private static final java.lang.reflect.Constructor<?> ENUM_INTROSPECTION_OBJECT_SUPER_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractEnumBeanIntrospectionAndReference.class,
        Class.class,
        AnnotationMetadata.class,
        AnnotationMetadata.class,
        Argument[].class,
        AbstractInitializableBeanIntrospection.BeanPropertyRef[].class,
        AbstractInitializableBeanIntrospection.BeanMethodRef[].class,
        AbstractEnumBeanIntrospectionAndReference.EnumConstantObjectRef[].class
    );

    private static final java.lang.reflect.Constructor<?> BEAN_PROPERTY_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospection.BeanPropertyRef.class,
        Argument.class,
        Argument.class,
        Argument.class,
        int.class,
        int.class,
        int.class,
        boolean.class,
        boolean.class
    );

    private static final java.lang.reflect.Constructor<?> BEAN_PROPERTY_REF_WITH_MEMBERS_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospection.BeanPropertyRef.class,
        Argument.class,
        Argument.class,
        Argument.class,
        int.class,
        int.class,
        int.class,
        boolean.class,
        boolean.class,
        AbstractInitializableBeanIntrospection.BeanPropertyMemberRef[].class
    );

    private static final java.lang.reflect.Constructor<?> BEAN_PROPERTY_MEMBER_REF_CONSTRUCTOR = ReflectionUtils.getRequiredInternalConstructor(
        AbstractInitializableBeanIntrospection.BeanPropertyMemberRef.class,
        ElementType.class,
        AnnotationClassValue.class,
        String.class,
        Argument.class,
        int.class,
        int.class,
        int.class
    );

    private static final java.lang.reflect.Method INSTANTIATE_METHOD = ReflectionUtils.getRequiredMethod(
            AbstractInitializableBeanIntrospection.class,
        "instantiate"
    );

    private static final java.lang.reflect.Method INSTANTIATE_INTERNAL_METHOD = ReflectionUtils.getRequiredMethod(
            AbstractInitializableBeanIntrospection.class,
        "instantiateInternal", Object[].class
    );

    private static final java.lang.reflect.Method INSTANTIATE_INTERNAL_PROVIDED_METHOD = ReflectionUtils.getRequiredInternalMethod(
            AbstractInitializableBeanIntrospection.class,
        "instantiateProvidedInternal", Object[].class, boolean[].class
    );

    private static final java.lang.reflect.Method HAS_BUILDER_METHOD = ReflectionUtils.getRequiredMethod(
            BeanIntrospection.class,
        "hasBuilder"
    );

    private static final java.lang.reflect.Method IS_BUILDABLE_METHOD = ReflectionUtils.getRequiredMethod(
            BeanIntrospection.class,
        "isBuildable"
    );
    private static final java.lang.reflect.Method HAS_CONSTRUCTOR_METHOD = ReflectionUtils.getRequiredMethod(
        AbstractInitializableBeanIntrospection.class,
        "hasConstructor"
    );

    private static final java.lang.reflect.Method IS_STATIC_CREATOR_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractInitializableBeanIntrospection.class,
        "isStaticCreator"
    );

    private static final java.lang.reflect.Method INSTANTIATE_CONSTRUCTOR_INTERNAL_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractInitializableBeanIntrospection.class,
        "instantiateConstructorInternal", int.class, Object[].class
    );

    private static final java.lang.reflect.Method UNKNOWN_DISPATCH_AT_INDEX_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractInitializableBeanIntrospection.class,
        "unknownDispatchAtIndexException", int.class
    );

    private final String introspectionName;
    private final ClassTypeDef introspectionTypeDef;
    private final Map<AnnotationWithValue, String> indexByAnnotationAndValue = new HashMap<>(2);
    private final Map<String, Set<String>> indexByAnnotations = new HashMap<>(2);
    private final Map<String, FieldDef> annotationIndexFields = new HashMap<>(2);
    private final ClassTypeDef beanType;
    private final ClassElement beanClassElement;
    private MethodElement constructor;
    private MethodElement defaultConstructor;

    private final List<BeanPropertyData> beanProperties = new ArrayList<>();
    private final List<BeanMethodData> beanMethods = new ArrayList<>();
    private final List<MethodElement> declaredConstructors = new ArrayList<>();

    private final DispatchWriter dispatchWriter;
    private final EvaluatedExpressionProcessor evaluatedExpressionProcessor;
    private final AnnotationMetadata annotationMetadata;
    private final Optional<MethodElement> enumValueOfMethod;

    private final OriginatingElements originatingElements;

    private CopyConstructorDispatchTarget copyConstructorDispatchTarget;
    /**
     * Whether the members of the properties are described, each by the type declaring it: the introspection
     * then reports that it separates the declarations.
     */
    private boolean membersDescribed;
    private boolean hierarchyDescribed;

    /**
     * Default constructor.
     *
     * @param beanClassElement   The class element
     * @param annotationMetadata The bean annotation metadata
     * @param visitorContext     The visitor context
     */
    BeanIntrospectionWriter(String targetPackage, ClassElement beanClassElement, AnnotationMetadata annotationMetadata,
                            VisitorContext visitorContext) {
        final String name = beanClassElement.getName();
        this.beanClassElement = beanClassElement;
        this.beanType = ClassTypeDef.of(beanClassElement);
        this.introspectionName = computeShortIntrospectionName(targetPackage, name);
        this.introspectionTypeDef = ClassTypeDef.of(introspectionName);
        this.dispatchWriter = new DispatchWriter(introspectionName);
        this.annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        this.originatingElements = OriginatingElements.of(beanClassElement);
        evaluatedExpressionProcessor = new EvaluatedExpressionProcessor(visitorContext, beanClassElement);
        evaluatedExpressionProcessor.processEvaluatedExpressions(annotationMetadata, null);
        enumValueOfMethod = enumValueOfMethod(beanClassElement);
    }

    /**
     * Constructor used to generate a reference for already compiled classes.
     *
     * @param generatingType     The originating type
     * @param index              A unique index
     * @param originatingElement The originating element
     * @param beanClassElement   The class element
     * @param annotationMetadata The bean annotation metadata
     * @param visitorContext     The visitor context
     */
    BeanIntrospectionWriter(
        String targetPackage,
        String generatingType,
        int index,
        ClassElement originatingElement,
        ClassElement beanClassElement,
        AnnotationMetadata annotationMetadata,
        VisitorContext visitorContext) {
        final String className = beanClassElement.getName();
        this.beanClassElement = beanClassElement;
        this.beanType = ClassTypeDef.of(beanClassElement);
        this.introspectionName = computeIntrospectionName(targetPackage, className);
        this.introspectionTypeDef = ClassTypeDef.of(introspectionName);
        this.dispatchWriter = new DispatchWriter(introspectionName);
        this.annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        this.originatingElements = OriginatingElements.of(originatingElement);
        evaluatedExpressionProcessor = new EvaluatedExpressionProcessor(visitorContext, beanClassElement);
        evaluatedExpressionProcessor.processEvaluatedExpressions(annotationMetadata, null);
        enumValueOfMethod = enumValueOfMethod(beanClassElement);
    }

    private static Optional<MethodElement> enumValueOfMethod(ClassElement beanClassElement) {
        if (beanClassElement instanceof EnumElement enumElement) {
            return enumElement.getEnumValueOfMethod().map(method -> validateEnumValueOfMethod(beanClassElement, method));
        }
        return Optional.empty();
    }

    private static MethodElement validateEnumValueOfMethod(ClassElement beanClassElement, MethodElement method) {
        ParameterElement[] parameters = method.getParameters();
        boolean validParameter = parameters.length == 1 && (
            String.class.getName().equals(parameters[0].getType().getName()) ||
                CharSequence.class.getName().equals(parameters[0].getType().getName())
        );
        if (!method.isStatic() || method.isPrivate() || !validParameter || !method.getReturnType().isAssignable(beanClassElement)) {
            throw new ProcessingException(beanClassElement,
                "The enum value lookup method [" + method.getName() + "] for [" + beanClassElement.getName() + "] " +
                    "must be static, non-private, accept exactly one java.lang.String or java.lang.CharSequence parameter, " +
                    "and return a value assignable to the enum type.");
        }
        return method;
    }

    /**
     * @return The name of the class that the introspection will write.
     */
    public String getIntrospectionName() {
        return introspectionName;
    }

    /**
     * @return The constructor.
     */
    @Nullable
    public MethodElement getConstructor() {
        return constructor;
    }

    /**
     * The bean type.
     *
     * @return The bean type
     */
    public ClassTypeDef getBeanType() {
        return beanType;
    }

    /**
     * Visit a property.
     *
     * @param type        The property type
     * @param genericType The generic type
     * @param name        The property name
     * @param readMember  The read method
     * @param readType    The read type
     * @param writeMember The write member
     * @param writeType   The write type
     * @param isReadOnly  Is read only
     * @param members     The individual members the property is composed of, empty if not requested
     */
    void visitProperty(
        ClassElement type,
        ClassElement genericType,
        String name,
        @Nullable MemberElement readMember,
        @Nullable MemberElement writeMember,
        @Nullable ClassElement readType,
        @Nullable ClassElement writeType,
        boolean isReadOnly,
        List<PropertyMemberDef> members) {
        this.evaluatedExpressionProcessor.processEvaluatedExpressions(genericType.getAnnotationMetadata(), beanClassElement);
        int readDispatchIndex = -1;
        if (readMember != null) {
            if (readMember instanceof MethodElement element) {
                readDispatchIndex = dispatchWriter.addMethod(beanClassElement, element, true);
            } else if (readMember instanceof FieldElement element) {
                readDispatchIndex = dispatchWriter.addGetField(element);
            } else {
                throw new IllegalStateException();
            }
        }
        int writeDispatchIndex = -1;
        int withMethodIndex = -1;
        if (writeMember != null) {
            if (writeMember instanceof MethodElement element) {
                writeDispatchIndex = dispatchWriter.addMethod(beanClassElement, element, true);
            } else if (writeMember instanceof FieldElement element) {
                writeDispatchIndex = dispatchWriter.addSetField(element);
            } else {
                throw new IllegalStateException();
            }
        }
        boolean isMutable = !isReadOnly || hasAssociatedConstructorArgument(name, genericType);
        if (isMutable) {
            if (writeMember == null) {
                final String prefix = this.annotationMetadata.stringValue(Introspected.class, "withPrefix").orElse("with");
                ElementQuery<MethodElement> elementQuery = ElementQuery.of(MethodElement.class)
                    .onlyAccessible()
                    .onlyDeclared()
                    .onlyInstance()
                    .filter((methodElement -> {
                        ParameterElement[] parameters = methodElement.getParameters();
                        String methodName = methodElement.getName();
                        return methodName.startsWith(prefix) && methodName.equals(prefix + NameUtils.capitalize(name))
                            && parameters.length == 1
                            && methodElement.getGenericReturnType().getName().equals(beanClassElement.getName())
                            && type.getType().isAssignable(parameters[0].getType());
                    }));
                MethodElement withMethod = beanClassElement.getEnclosedElement(elementQuery).orElse(null);
                if (withMethod != null) {
                    withMethodIndex = dispatchWriter.addMethod(beanClassElement, withMethod, true);
                } else {
                    MethodElement constructor = this.constructor == null ? defaultConstructor : this.constructor;
                    if (constructor != null) {
                        CopyConstructorDispatchTarget copyConstructorTarget;
                        if (readMember == null) {
                            copyConstructorTarget = new CopyConstructorDispatchTarget(beanType, beanProperties, dispatchWriter, constructor);
                        } else {
                            if (copyConstructorDispatchTarget == null) {
                                copyConstructorDispatchTarget = new CopyConstructorDispatchTarget(beanType, beanProperties, dispatchWriter, constructor);
                            }
                            copyConstructorTarget = copyConstructorDispatchTarget;
                        }
                        copyConstructorTarget.propertyNames.put(name, dispatchWriter.getDispatchTargets().size());
                        withMethodIndex = dispatchWriter.addDispatchTarget(copyConstructorTarget);
                    }
                }
            }
            // Otherwise, set method would be used in BeanProperty
        } else {
            withMethodIndex = dispatchWriter.addDispatchTarget(new ExceptionDispatchTarget(
                UnsupportedOperationException.class,
                "Cannot mutate property [" + name + "] that is not mutable via a setter method, field or constructor argument for type: " + beanType.getName()
            ));
        }

        beanProperties.add(new BeanPropertyData(
            name,
            genericType,
            readType,
            writeType,
            readDispatchIndex,
            writeDispatchIndex,
            withMethodIndex,
            isReadOnly,
            visitPropertyMembers(members, readMember, readDispatchIndex, writeMember, writeDispatchIndex)
        ));
    }

    /**
     * Marks the members of the properties as described: the introspection reports that it
     * {@link BeanIntrospection#separatesDeclarations() separates the declarations}.
     */
    void describeMembers() {
        this.membersDescribed = true;
    }

    /**
     * Marks the hierarchy of the bean type as described: the introspection builds its
     * {@link BeanIntrospection#getTypeHierarchy() type hierarchy}.
     */
    void describeHierarchy() {
        this.hierarchyDescribed = true;
    }

    private List<BeanPropertyMemberData> visitPropertyMembers(List<PropertyMemberDef> members,
                                                              @Nullable MemberElement readMember,
                                                              int readDispatchIndex,
                                                              @Nullable MemberElement writeMember,
                                                              int writeDispatchIndex) {
        if (members.isEmpty()) {
            return List.of();
        }
        List<BeanPropertyMemberData> result = new ArrayList<>(members.size());
        // the members of a hierarchy are read through one accessor of the bean type: the getter an interface
        // declares is read by invoking the getter overriding it, which is the same virtual call
        Map<MemberElement, Integer> dispatchByAccessor = new HashMap<>();
        for (PropertyMemberDef propertyMember : members) {
            MemberElement member = propertyMember.member();
            MemberElement accessor = propertyMember.accessor();
            this.evaluatedExpressionProcessor.processEvaluatedExpressions(propertyMember.type().getAnnotationMetadata(), beanClassElement);
            int memberReadDispatchIndex;
            if (accessor == null) {
                // a hidden field is read through the class declaring it, where the owning type finds the field
                // hiding it; the introspection has to be able to name that class
                memberReadDispatchIndex = dispatchWriter.addGetHiddenField((FieldElement) member);
            } else if (accessor.equals(readMember)) {
                // Reuse the accessor that was already generated for reading the property
                memberReadDispatchIndex = readDispatchIndex;
            } else {
                memberReadDispatchIndex = dispatchByAccessor.computeIfAbsent(accessor, key -> {
                    if (key instanceof FieldElement fieldElement) {
                        return dispatchWriter.addGetField(fieldElement);
                    } else if (key instanceof MethodElement methodElement && methodElement.getParameters().length == 0) {
                        return dispatchWriter.addMethod(beanClassElement, methodElement, true);
                    } else {
                        // A write method cannot be read
                        return -1;
                    }
                });
            }
            result.add(new BeanPropertyMemberData(
                member instanceof FieldElement ? ElementType.FIELD : ElementType.METHOD,
                member.getDeclaringType(),
                member.getName(),
                propertyMember.type(),
                memberReadDispatchIndex,
                memberWriteDispatchIndex(member, accessor, writeMember, writeDispatchIndex),
                memberFlags(member, members, memberReadDispatchIndex)
            ));
        }
        return result;
    }

    /**
     * The flags of a member: whether its read dispatch is reflective, and whether it is a record accessor whose field is listed.
     */
    private int memberFlags(MemberElement member, List<PropertyMemberDef> members, int readDispatchIndex) {
        Object target = readDispatchIndex < 0 ? null : dispatchWriter.getDispatchTargets().get(readDispatchIndex);
        boolean reflective = target instanceof DispatchWriter.FieldGetReflectionDispatchTarget || target instanceof DispatchWriter.MethodReflectionDispatchTarget;
        boolean synthetic = member instanceof MethodElement method && method.getParameters().length == 0 && method.getDeclaringType().isRecord()
            && members.stream().anyMatch(other -> other.member() instanceof FieldElement field && field.getName().equals(method.getName())
                && field.getDeclaringType().getName().equals(method.getDeclaringType().getName()));
        return (reflective ? AbstractInitializableBeanIntrospection.BeanPropertyMemberRef.REFLECTION_REQUIRED : 0)
            | (synthetic ? AbstractInitializableBeanIntrospection.BeanPropertyMemberRef.SYNTHETIC : 0);
    }

    /**
     * The dispatch index writing a field member: the field of the property is written as the property writes
     * it, a field it hides through the class declaring it. A method member and a final field cannot be written.
     */
    private int memberWriteDispatchIndex(MemberElement member,
                                         @Nullable MemberElement accessor,
                                         @Nullable MemberElement writeMember,
                                         int writeDispatchIndex) {
        if (!(member instanceof FieldElement field) || field.isFinal()) {
            return -1;
        }
        if (accessor == null) {
            return dispatchWriter.addSetHiddenField(field);
        }
        if (accessor.equals(writeMember)) {
            return writeDispatchIndex;
        }
        return dispatchWriter.addSetField(field);
    }

    /**
     * Visits a bean method.
     *
     * @param element The method
     */
    public void visitBeanMethod(MethodElement element) {
        if (element != null && !element.isPrivate()) {
            int dispatchIndex = dispatchWriter.addMethod(beanClassElement, element);
            beanMethods.add(new BeanMethodData(element, dispatchIndex));
            this.evaluatedExpressionProcessor.processEvaluatedExpressions(element.getAnnotationMetadata(), beanClassElement);
            for (ParameterElement parameter : element.getSuspendParameters()) {
                this.evaluatedExpressionProcessor.processEvaluatedExpressions(parameter.getAnnotationMetadata(), beanClassElement);
            }
        }
    }

    /**
     * Builds an index for the given property and annotation.
     *
     * @param annotationName The annotation
     * @param property       The property
     * @param value          the value of the annotation
     */
    void indexProperty(String annotationName, String property, @Nullable String value) {
        indexByAnnotationAndValue.put(new AnnotationWithValue(annotationName, value), property);
        indexByAnnotations.computeIfAbsent(annotationName, (a) -> new LinkedHashSet<>()).add(property);
    }

    @Override
    public List<OutputObjectDef> build() {
        List<OutputObjectDef> result = new ArrayList<>();
        result.add(new OutputObjectDef(
            buildClassDef(),
            BeanIntrospectionReference.class,
            originatingElements
        ));
        // the members dispatched to reflectively are registered for a native image beside the introspection
        IntrospectionReflectionConfig reflectionConfig = IntrospectionReflectionConfig.of(dispatchWriter.getDispatchTargets());
        if (!reflectionConfig.isEmpty()) {
            result.add(new OutputObjectDef(
                reflectionConfig.build(introspectionName + GraalReflectionConfigurer.CLASS_SUFFIX),
                GraalReflectionConfigurer.class,
                originatingElements
            ));
        }
        result.addAll(evaluatedExpressionProcessor.build());
        return result;
    }

    private ExpressionDef pushBeanPropertyReference(BeanPropertyData beanPropertyData,
                                                    List<StatementDef> statements,
                                                    Function<String, ExpressionDef> loadClassValueExpressionFn) {
        ClassTypeDef beanPropertyRefDef = ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanPropertyRef.class);

        boolean mutable = !beanPropertyData.isReadOnly || hasAssociatedConstructorArgument(beanPropertyData.name, beanPropertyData.type);

        StatementDef.DefineAndAssign defineAndAssign = ArgumentExpUtils.pushCreateArgument(
            annotationMetadata,
            beanClassElement,
            introspectionTypeDef,
            beanPropertyData.name,
            beanPropertyData.type,
            loadClassValueExpressionFn
        ).newLocal(beanPropertyData.name + "Arg");

        statements.add(defineAndAssign);

        VariableDef mainArgument = defineAndAssign.variable();
        ExpressionDef readArgument = null;
        ExpressionDef writeArgument = null;

        if (beanPropertyData.type.equals(beanPropertyData.readType) && beanPropertyData.type.equals(beanPropertyData.writeType)) {
            readArgument = mainArgument;
            writeArgument = mainArgument;
        } else if (beanPropertyData.type.equals(beanPropertyData.readType) && beanPropertyData.writeType == null) {
            readArgument = mainArgument;
        } else if (beanPropertyData.type.equals(beanPropertyData.writeType) && beanPropertyData.readType == null) {
            writeArgument = mainArgument;
        } else {
            readArgument = beanPropertyData.readType == null ? null : ArgumentExpUtils.pushCreateArgument(
                annotationMetadata,
                beanClassElement,
                introspectionTypeDef,
                beanPropertyData.name,
                beanPropertyData.readType,
                loadClassValueExpressionFn
            );
            writeArgument = beanPropertyData.writeType == null ? null : ArgumentExpUtils.pushCreateArgument(
                annotationMetadata,
                beanClassElement,
                introspectionTypeDef,
                beanPropertyData.name,
                beanPropertyData.writeType,
                loadClassValueExpressionFn
            );
        }
        if (beanPropertyData.members.isEmpty()) {
            return beanPropertyRefDef.instantiate(
                BEAN_PROPERTY_REF_CONSTRUCTOR,

                mainArgument,
                readArgument == null ? ExpressionDef.nullValue() : readArgument,
                writeArgument == null ? ExpressionDef.nullValue() : writeArgument,
                ExpressionDef.constant(beanPropertyData.getDispatchIndex),
                ExpressionDef.constant(beanPropertyData.setDispatchIndex),
                ExpressionDef.constant(beanPropertyData.withMethodDispatchIndex),
                ExpressionDef.constant(beanPropertyData.isReadOnly),
                ExpressionDef.constant(mutable)
            );
        }
        return beanPropertyRefDef.instantiate(
            BEAN_PROPERTY_REF_WITH_MEMBERS_CONSTRUCTOR,

            mainArgument,
            readArgument == null ? ExpressionDef.nullValue() : readArgument,
            writeArgument == null ? ExpressionDef.nullValue() : writeArgument,
            ExpressionDef.constant(beanPropertyData.getDispatchIndex),
            ExpressionDef.constant(beanPropertyData.setDispatchIndex),
            ExpressionDef.constant(beanPropertyData.withMethodDispatchIndex),
            ExpressionDef.constant(beanPropertyData.isReadOnly),
            ExpressionDef.constant(mutable),
            ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanPropertyMemberRef.class)
                .array()
                .instantiate(
                    beanPropertyData.members.stream()
                        .map(member -> newBeanPropertyMemberRef(beanPropertyData.name, member, loadClassValueExpressionFn))
                        .toList()
                )
        );
    }

    private ExpressionDef newBeanPropertyMemberRef(String propertyName,
                                                   BeanPropertyMemberData member,
                                                   Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanPropertyMemberRef.class)
            .instantiate(
                BEAN_PROPERTY_MEMBER_REF_CONSTRUCTOR,

                // 1: element type
                ClassTypeDef.of(ElementType.class).getStaticField(member.elementType.name(), TypeDef.of(ElementType.class)),
                // 2: declaring type
                loadClassValueExpressionFn.apply(member.declaringType.getName()),
                // 3: member name
                ExpressionDef.constant(member.name),
                // 4: argument
                ArgumentExpUtils.pushCreateArgument(
                    annotationMetadata,
                    beanClassElement,
                    introspectionTypeDef,
                    propertyName,
                    member.type,
                    loadClassValueExpressionFn
                ),
                // 5: read dispatch index
                ExpressionDef.constant(member.readDispatchIndex),
                // 6: write dispatch index
                ExpressionDef.constant(member.writeDispatchIndex),
                // 7: flags
                ExpressionDef.constant(member.flags)
            );
    }

    private ExpressionDef newBeanMethodRef(BeanMethodData beanMethodData, Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanMethodRef.class)
            .instantiate(
                BEAN_METHOD_REF_CONSTRUCTOR,

                // 1: return argument
                ArgumentExpUtils.pushReturnTypeArgument(
                    annotationMetadata,
                    introspectionTypeDef,
                    beanMethodData.methodElement.getOwningType(),
                    beanMethodData.methodElement.getGenericReturnType(),
                    loadClassValueExpressionFn),
                // 2: name
                ExpressionDef.constant(beanMethodData.methodElement.getName()),
                // 3: annotation metadata
                getAnnotationMetadataExpression(beanMethodData.methodElement.getAnnotationMetadata(), loadClassValueExpressionFn),
                // 4: arguments
                beanMethodData.methodElement.getSuspendParameters().length == 0 ? ExpressionDef.nullValue() : ArgumentExpUtils.pushBuildArgumentsForMethod(
                    annotationMetadata,
                    beanClassElement,
                    introspectionTypeDef,
                    Arrays.asList(beanMethodData.methodElement.getSuspendParameters()),
                    loadClassValueExpressionFn
                ),
                // 5: method index
                ExpressionDef.constant(beanMethodData.dispatchIndex)
            );
    }

    private ExpressionDef newEnumConstantRef(EnumConstantElement enumConstantElement, Function<String, ExpressionDef> loadClassValueExpressionFn) {
        ExpressionDef annotationMetadataExpression;
        if (enumConstantElement.getAnnotationMetadata() == null || enumConstantElement.getAnnotationMetadata().isEmpty()) {
            annotationMetadataExpression = ClassTypeDef.of(AnnotationMetadata.class).getStaticField("EMPTY_METADATA", TypeDef.of(AnnotationMetadata.class));
        } else {
            annotationMetadataExpression = getAnnotationMetadataExpression(enumConstantElement.getAnnotationMetadata(), loadClassValueExpressionFn);
        }
        MethodElement valueOfMethod = enumValueOfMethod.orElse(null);
        if (valueOfMethod != null) {
            return ClassTypeDef.of(AbstractEnumBeanIntrospectionAndReference.EnumConstantObjectRef.class).instantiate(
                ENUM_CONSTANT_OBJECT_REF_CONSTRUCTOR,
                ClassTypeDef.of(enumConstantElement.getOwningType())
                    .invokeStatic(valueOfMethod, List.of(ExpressionDef.constant(enumConstantElement.getName()))),
                annotationMetadataExpression
            );
        }
        return ClassTypeDef.of(AbstractEnumBeanIntrospectionAndReference.EnumConstantDynamicRef.class).instantiate(
            ENUM_CONSTANT_DYNAMIC_REF_CONSTRUCTOR,
            // 1: push annotation class value
            loadClassValueExpressionFn.apply(enumConstantElement.getOwningType().getName()),
            // 2: push enum name
            ExpressionDef.constant(enumConstantElement.getName()),
            // 3: annotation metadata
            annotationMetadataExpression
        );
    }

    private boolean hasAssociatedConstructorArgument(String name, TypedElement typedElement) {
        if (constructor != null) {
            ParameterElement[] parameters = constructor.getParameters();
            for (ParameterElement parameter : parameters) {
                if (name.equals(parameter.getName())) {
                    return typedElement.getType().isAssignable(parameter.getGenericType());
                }
            }
        }
        return false;
    }

    private ClassDef buildClassDef() {
        boolean isEnum = beanClassElement.isEnum();

        Map<String, MethodDef> loadTypeMethods = new LinkedHashMap<>();

        ClassTypeDef thisType = ClassTypeDef.of(introspectionName);

        Function<String, ExpressionDef> loadClassValueExpressionFn = AnnotationMetadataGenUtils.createLoadClassValueExpressionFn(introspectionTypeDef, loadTypeMethods);

        ClassDef.ClassDefBuilder classDefBuilder = ClassDef.builder(introspectionName).synthetic().addModifiers(Modifier.FINAL, Modifier.PUBLIC);
        classDefBuilder.superclass(isEnum ? ClassTypeDef.of(AbstractEnumBeanIntrospectionAndReference.class) : ClassTypeDef.of(AbstractInitializableBeanIntrospectionAndReference.class));

        classDefBuilder.addAnnotation(AnnotationDef.builder(Generated.class).addMember("service", introspectionName).build());
        if (membersDescribed) {
            classDefBuilder.addMethod(
                MethodDef.builder(SEPARATES_DECLARATIONS_METHOD.getName())
                    .addModifiers(Modifier.PUBLIC)
                    .returns(TypeDef.Primitive.BOOLEAN)
                    .build((aThis, methodParameters) -> ExpressionDef.trueValue().returning())
            );
        }
        // init expressions at build time
        evaluatedExpressionProcessor.registerExpressionForBuildTimeInit(classDefBuilder);

        FieldDef constructorAnnotationMetadataField;
        FieldDef constructorArgumentsField;
        FieldDef beanPropertiesField;
        FieldDef beanMethodsField;
        FieldDef enumsField;

        List<StatementDef> staticStatements = new ArrayList<>();

        if (constructor != null) {
            if (!constructor.getAnnotationMetadata().isEmpty()) {
                constructorAnnotationMetadataField = FieldDef.builder(FIELD_CONSTRUCTOR_ANNOTATION_METADATA, AnnotationMetadata.class)
                    .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                    .initializer(getAnnotationMetadataExpression(constructor.getAnnotationMetadata(), loadClassValueExpressionFn))
                    .build();
                classDefBuilder.addField(
                    constructorAnnotationMetadataField
                );
            } else {
                constructorAnnotationMetadataField = null;
            }
            if (ArrayUtils.isNotEmpty(constructor.getParameters())) {
                constructorArgumentsField = FieldDef.builder(FIELD_CONSTRUCTOR_ARGUMENTS, Argument[].class)
                    .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                    .initializer(
                        ArgumentExpUtils.pushBuildArgumentsForMethod(
                            annotationMetadata,
                            constructor.getOwningType(),
                            introspectionTypeDef,
                            Arrays.asList(constructor.getParameters()),
                            loadClassValueExpressionFn
                        )
                    )
                    .build();
                classDefBuilder.addField(
                    constructorArgumentsField
                );
            } else {
                constructorArgumentsField = null;
            }
        } else {
            constructorArgumentsField = null;
            constructorAnnotationMetadataField = null;
        }
        if (!beanProperties.isEmpty()) {
            beanPropertiesField = FieldDef.builder(FIELD_BEAN_PROPERTIES_REFERENCES, AbstractInitializableBeanIntrospection.BeanPropertyRef[].class)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .build();
            classDefBuilder.addField(beanPropertiesField);
            ClassTypeDef beanPropertyRefType = ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanPropertyRef.class);
            List<ExpressionDef> propsExpressions = new ArrayList<>();
            for (BeanPropertyData beanProperty : beanProperties) {
                MethodDef metadataMethod = MethodDef.builder("$property$" + beanProperty.name + METADATA_METHOD_SUFFIX)
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .returns(beanPropertyRefType)
                    .build((aThis, methodParameters) -> {
                        List<StatementDef> statements = new ArrayList<>();
                        statements.add(
                            pushBeanPropertyReference(beanProperty, statements, loadClassValueExpressionFn).returning()
                        );
                        return StatementDef.multi(statements);
                    });
                classDefBuilder.addMethod(
                    metadataMethod
                );
                propsExpressions.add(
                    thisType.invokeStatic(metadataMethod)
                );
            }

            staticStatements.add(
                thisType.getStaticField(beanPropertiesField).put(
                    beanPropertyRefType.array()
                        .instantiate(
                            propsExpressions
                        )
                )
            );
        } else {
            beanPropertiesField = null;
        }
        if (!beanMethods.isEmpty()) {
            ClassTypeDef beanMethodRefType = ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanMethodRef.class);
            Set<String> usedNames = new HashSet<>();
            List<ExpressionDef> methodsExpressions = new ArrayList<>();
            for (BeanMethodData beanMethod : beanMethods) {
                String methodName = beanMethod.methodElement().getName();
                int index = 2;
                while (!usedNames.add(methodName)) {
                    methodName += index++;
                }
                MethodDef metadataMethod = MethodDef.builder("$method$" + methodName + METADATA_METHOD_SUFFIX)
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .returns(beanMethodRefType)
                    .build((aThis, methodParameters) -> newBeanMethodRef(beanMethod, loadClassValueExpressionFn).returning());
                classDefBuilder.addMethod(
                    metadataMethod
                );
                methodsExpressions.add(
                    thisType.invokeStatic(metadataMethod)
                );
            }

            beanMethodsField = FieldDef.builder(FIELD_BEAN_METHODS_REFERENCES, AbstractInitializableBeanIntrospection.BeanMethodRef[].class)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .initializer(
                    beanMethodRefType.array()
                        .instantiate(
                            methodsExpressions
                        )
                )
                .build();
            classDefBuilder.addField(beanMethodsField);
        } else {
            beanMethodsField = null;
        }
        FieldDef beanConstructorsField;
        List<MethodElement> orderedDeclaredConstructors = isEnum ? List.of() : getOrderedDeclaredConstructors();
        if (!orderedDeclaredConstructors.isEmpty()) {
            ClassTypeDef beanConstructorRefType = ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanConstructorRef.class);
            List<ExpressionDef> constructorsExpressions = new ArrayList<>();
            for (int i = 0; i < orderedDeclaredConstructors.size(); i++) {
                MethodElement declaredConstructor = orderedDeclaredConstructors.get(i);
                int constructorIndex = i;
                MethodDef metadataMethod = MethodDef.builder("$constructor$" + constructorIndex + METADATA_METHOD_SUFFIX)
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .returns(beanConstructorRefType)
                    .build((aThis, methodParameters) -> newBeanConstructorRef(declaredConstructor, constructorIndex, loadClassValueExpressionFn).returning());
                classDefBuilder.addMethod(metadataMethod);
                constructorsExpressions.add(thisType.invokeStatic(metadataMethod));
            }
            beanConstructorsField = FieldDef.builder(FIELD_BEAN_CONSTRUCTORS_REFERENCES, AbstractInitializableBeanIntrospection.BeanConstructorRef[].class)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .initializer(
                    beanConstructorRefType.array()
                        .instantiate(
                            constructorsExpressions
                        )
                )
                .build();
            classDefBuilder.addField(beanConstructorsField);
        } else {
            beanConstructorsField = null;
        }
        if (isEnum) {
            Class<?> enumConstantRefType = enumValueOfMethod.isPresent()
                ? AbstractEnumBeanIntrospectionAndReference.EnumConstantObjectRef.class
                : AbstractEnumBeanIntrospectionAndReference.EnumConstantDynamicRef.class;
            ClassTypeDef enumConstantRefTypeDef = ClassTypeDef.of(enumConstantRefType);
            enumsField = FieldDef.builder(FIELD_ENUM_CONSTANTS_REFERENCES, enumConstantRefTypeDef.array())
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .initializer(
                    enumConstantRefTypeDef.array()
                        .instantiate(
                            ((EnumElement) beanClassElement).elements().stream()
                                .map(e -> newEnumConstantRef(e, loadClassValueExpressionFn))
                                .toList()
                        )
                )
                .build();
            classDefBuilder.addField(enumsField);
        } else {
            enumsField = null;
        }

        FieldDef typeArgumentsField = buildTypeArgumentsField(thisType, loadClassValueExpressionFn);
        if (typeArgumentsField != null) {
            classDefBuilder.addField(typeArgumentsField);
        }

        int indexesIndex = 0;
        for (String annotationName : indexByAnnotations.keySet()) {
            int[] indexes = indexByAnnotations.get(annotationName)
                .stream()
                .mapToInt(this::getPropertyIndex)
                .toArray();

            FieldDef field = FieldDef.builder("INDEX_" + (++indexesIndex), int[].class)
                .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
                .initializer(
                    TypeDef.Primitive.INT.array()
                        .instantiate(
                            Arrays.stream(indexes).mapToObj(TypeDef.Primitive.INT::constant).toList()
                        )
                )
                .build();
            classDefBuilder.addField(
                field
            );

            annotationIndexFields.put(annotationName, field);
        }

        AnnotationMetadataGenUtils.addAnnotationDefaults(staticStatements, annotationMetadata, loadClassValueExpressionFn);

        FieldDef annotationMetadataField = AnnotationMetadataGenUtils.createAnnotationMetadataFieldAndInitialize(annotationMetadata, loadClassValueExpressionFn);
        if (annotationMetadataField != null) {
            classDefBuilder.addField(
                annotationMetadataField
            );
        }

        if (!staticStatements.isEmpty()) {
            classDefBuilder.addStaticInitializer(StatementDef.multi(staticStatements));
        }

        classDefBuilder.addMethod(
            MethodDef.constructor()
                .addModifiers(Modifier.PUBLIC)
                .build((aThis, methodParameters) -> {
                    List<ExpressionDef> values = new ArrayList<>();
                    // 1st argument: The bean type
                    values.add(ExpressionDef.constant(beanType));
                    // 2nd argument: The annotation metadata
                    if (annotationMetadataField == null) {
                        values.add(ExpressionDef.nullValue());
                    } else {
                        values.add(introspectionTypeDef.getStaticField(annotationMetadataField));
                    }
                    // 3rd argument: constructor metadata
                    values.add(constructorAnnotationMetadataField != null ? introspectionTypeDef.getStaticField(constructorAnnotationMetadataField) : ExpressionDef.nullValue());
                    // 4th argument: constructor arguments
                    values.add(constructorArgumentsField != null ? introspectionTypeDef.getStaticField(constructorArgumentsField) : ExpressionDef.nullValue());

                    values.add(beanPropertiesField == null ? ExpressionDef.nullValue() : introspectionTypeDef.getStaticField(beanPropertiesField));
                    values.add(beanMethodsField == null ? ExpressionDef.nullValue() : introspectionTypeDef.getStaticField(beanMethodsField));

                    if (enumsField != null) {
                        values.add(introspectionTypeDef.getStaticField(enumsField));
                        java.lang.reflect.Constructor<?> enumIntrospectionSuperConstructor = enumValueOfMethod.isPresent()
                            ? ENUM_INTROSPECTION_OBJECT_SUPER_CONSTRUCTOR
                            : ENUM_INTROSPECTION_SUPER_CONSTRUCTOR;
                        return aThis.superRef().invokeSuperConstructor(enumIntrospectionSuperConstructor, values);
                    } else if (beanConstructorsField != null) {
                        values.add(introspectionTypeDef.getStaticField(beanConstructorsField));
                        return aThis.superRef().invokeSuperConstructor(INTROSPECTION_SUPER_CONSTRUCTOR_WITH_CONSTRUCTORS, values);
                    } else {
                        return aThis.superRef().invokeSuperConstructor(INTROSPECTION_SUPER_CONSTRUCTOR, values);
                    }
                })
        );

        if (!orderedDeclaredConstructors.isEmpty()) {
            classDefBuilder.addMethod(getInstantiateConstructorMethod(orderedDeclaredConstructors));
        }

        MethodDef dispatchOneMethod = dispatchWriter.buildDispatchOneMethod();
        if (dispatchOneMethod != null) {
            classDefBuilder.addMethod(dispatchOneMethod);
        }
        MethodDef dispatchOneVoidMethod = dispatchWriter.buildDispatchOneVoidMethod();
        if (dispatchOneVoidMethod != null) {
            classDefBuilder.addMethod(dispatchOneVoidMethod);
        }
        addPrimitiveDispatchMethods(classDefBuilder);
        MethodDef dispatchMethod = dispatchWriter.buildDispatchMethod();
        if (dispatchMethod != null) {
            classDefBuilder.addMethod(dispatchMethod);
        }
        MethodDef buildGetTargetMethodByIndex = dispatchWriter.buildGetTargetMethodByIndex();
        if (buildGetTargetMethodByIndex != null) {
            classDefBuilder.addMethod(buildGetTargetMethodByIndex);
        }

        MethodDef findIndexedProperty = getFindIndexedProperty();
        if (findIndexedProperty != null) {
            classDefBuilder.addMethod(findIndexedProperty);
        }
        MethodDef getIndexedProperties = getGetIndexedProperties();
        if (getIndexedProperties != null) {
            classDefBuilder.addMethod(getIndexedProperties);
        }

        boolean hasBuilder = annotationMetadata != null &&
            (annotationMetadata.isPresent(Introspected.class, "builder") || annotationMetadata.hasDeclaredAnnotation("lombok.Builder"));
        if (defaultConstructor != null || constructor != null) {
            classDefBuilder.addMethod(
                getBooleanMethod(HAS_CONSTRUCTOR_METHOD, true)
            );
        }
        boolean singletonObject = beanClassElement.isSingletonObject() && constructor == null && defaultConstructor == null;
        if (singletonObject) {
            // an object has no accessible constructor: the bean is the static INSTANCE field of its type
            classDefBuilder.addMethod(getBooleanMethod(HAS_CONSTRUCTOR_METHOD, true));
            classDefBuilder.addMethod(getBooleanMethod(IS_STATIC_CREATOR_METHOD, true));
            classDefBuilder.addMethod(getSingletonInstanceMethod(INSTANTIATE_METHOD));
            classDefBuilder.addMethod(getSingletonInstanceMethod(INSTANTIATE_INTERNAL_METHOD));
        }
        // a builder sets properties on the instance it builds, for an object the instance the whole application shares
        boolean isBuildable = hasBuilder || !beanClassElement.isSingletonObject()
            || beanProperties.stream().noneMatch(property -> property.setDispatchIndex != -1);
        MethodElement instantiatingConstructor = constructor != null ? constructor : defaultConstructor;
        // a companion object: its private constructor is left out of the class element
        boolean hiddenConstructor = instantiatingConstructor == null && !singletonObject && !beanClassElement.isAbstract()
            && beanClassElement.getEnclosedElements(ElementQuery.CONSTRUCTORS).isEmpty();
        if (beanClassElement.isEnum() || hiddenConstructor || (instantiatingConstructor != null && instantiatingConstructor.isStatic())) {
            // an enum valueOf or a static @Creator: the bean is not created through a constructor of its type
            classDefBuilder.addMethod(
                getBooleanMethod(IS_STATIC_CREATOR_METHOD, true)
            );
        }
        if (defaultConstructor != null) {
            classDefBuilder.addMethod(
                getInstantiateMethod(defaultConstructor, INSTANTIATE_METHOD)
            );
            // in case invoked directly or via instantiateUnsafe
            if (constructor == null) {
                classDefBuilder.addMethod(
                    getInstantiateMethod(defaultConstructor, INSTANTIATE_INTERNAL_METHOD)
                );
                classDefBuilder.addMethod(
                    getBooleanMethod(IS_BUILDABLE_METHOD, isBuildable)
                );
            }
        }

        if (constructor != null) {
            if (defaultConstructor == null) {
                if (ArrayUtils.isEmpty(constructor.getParameters())) {
                    classDefBuilder.addMethod(
                        getInstantiateMethod(constructor, INSTANTIATE_METHOD)
                    );
                } else {
                    boolean allParametersHaveDefaults = MethodGenUtils.hasAllDefaultsParameters(
                        Arrays.asList(constructor.getParameters())
                    );
                    if (allParametersHaveDefaults) {
                        classDefBuilder.addMethod(
                            getInstantiateMethod(constructor, INSTANTIATE_METHOD)
                        );
                    }
                }
            }
            classDefBuilder.addMethod(
                getInstantiateMethod(constructor, INSTANTIATE_INTERNAL_METHOD)
            );
            if (MethodGenUtils.hasDefaultsParameters(Arrays.asList(constructor.getParameters()))) {
                // only parameters with defaults can tell a provided null from an omitted argument
                classDefBuilder.addMethod(
                    getInstantiateWithProvidedMethod(constructor)
                );
            }
            classDefBuilder.addMethod(
                getBooleanMethod(IS_BUILDABLE_METHOD, isBuildable)
            );
        } else if (defaultConstructor == null) {
            classDefBuilder.addMethod(
                getBooleanMethod(IS_BUILDABLE_METHOD, singletonObject ? isBuildable : hasBuilder)
            );
        }
        classDefBuilder.addMethod(
            getBooleanMethod(HAS_BUILDER_METHOD, hasBuilder)
        );

        if (typeArgumentsField != null) {
            classDefBuilder.addMethod(
                MethodDef.override(GET_TYPE_ARGUMENTS_MAP_METHOD)
                    .build((aThis, methodParameters) -> thisType.getStaticField(typeArgumentsField).returning())
            );
        }
        if (hierarchyDescribed) {
            // built in the method, not in static fields: nothing is created until the hierarchy is asked for
            TypeHierarchyDef hierarchy = TypeHierarchyDef.of(beanClassElement,
                beanMethods.stream().map(BeanMethodData::methodElement).toList(), loadClassValueExpressionFn);
            classDefBuilder.addMethod(
                MethodDef.override(BUILD_TYPE_HIERARCHY_METHOD)
                    .build((aThis, methodParameters) -> ClassTypeDef.of(GeneratedBeanTypeHierarchy.class).instantiate(
                        BEAN_TYPE_HIERARCHY_CONSTRUCTOR, ExpressionDef.constant(beanType), hierarchy.types(), hierarchy.superTypes(),
                        hierarchy.methodLevels(), aThis).returning())
            );
        }

        loadTypeMethods.values().forEach(classDefBuilder::addMethod);

        return classDefBuilder.build();
    }

    /**
     * Builds the field holding the type arguments the bean binds in each of its super types, mirroring what
     * {@code BeanDefinitionWriter} writes for a bean definition. Super types that bind nothing are left out; the
     * accessor answers an empty list for a name it does not hold, so the result is the same and the metadata smaller.
     *
     * @param thisType                   The introspection type
     * @param loadClassValueExpressionFn The load type expression fn
     * @return The field, or {@code null} if the bean binds no type argument anywhere in its hierarchy
     */
    @Nullable
    private FieldDef buildTypeArgumentsField(ClassTypeDef thisType, Function<String, ExpressionDef> loadClassValueExpressionFn) {
        Map<String, Map<String, ClassElement>> allTypeArguments = beanClassElement.getAllTypeArguments();
        Map<String, Map<String, ClassElement>> typeArguments = new LinkedHashMap<>(allTypeArguments.size());
        for (Map.Entry<String, Map<String, ClassElement>> entry : allTypeArguments.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                typeArguments.put(entry.getKey(), entry.getValue());
            }
        }
        if (typeArguments.isEmpty()) {
            return null;
        }
        return FieldDef.builder(FIELD_TYPE_ARGUMENTS, Map.class)
            .addModifiers(Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC)
            .initializer(
                GenUtils.stringMapOf(
                    typeArguments, true, null, types -> ArgumentExpUtils.pushTypeArgumentElements(
                        annotationMetadata,
                        thisType,
                        ClassElement.of(introspectionName),
                        types,
                        loadClassValueExpressionFn
                    )
                )
            )
            .build();
    }

    private void addPrimitiveDispatchMethods(ClassDef.ClassDefBuilder classDefBuilder) {
        addPrimitiveDispatchMethods(classDefBuilder, "Boolean", TypeDef.Primitive.BOOLEAN);
        addPrimitiveDispatchMethods(classDefBuilder, "Byte", TypeDef.Primitive.BYTE);
        addPrimitiveDispatchMethods(classDefBuilder, "Short", TypeDef.Primitive.SHORT);
        addPrimitiveDispatchMethods(classDefBuilder, "Char", TypeDef.Primitive.CHAR);
        addPrimitiveDispatchMethods(classDefBuilder, "Int", TypeDef.Primitive.INT);
        addPrimitiveDispatchMethods(classDefBuilder, "Long", TypeDef.Primitive.LONG);
        addPrimitiveDispatchMethods(classDefBuilder, "Float", TypeDef.Primitive.FLOAT);
        addPrimitiveDispatchMethods(classDefBuilder, "Double", TypeDef.Primitive.DOUBLE);
    }

    private void addPrimitiveDispatchMethods(ClassDef.ClassDefBuilder classDefBuilder,
                                             String suffix,
                                             TypeDef.Primitive primitiveType) {
        MethodDef getMethod = dispatchWriter.buildPrimitiveGetMethod("dispatchGet" + suffix, primitiveType);
        if (getMethod != null) {
            classDefBuilder.addMethod(getMethod);
        }
        MethodDef setMethod = dispatchWriter.buildPrimitiveSetMethod("dispatchSet" + suffix, primitiveType);
        if (setMethod != null) {
            classDefBuilder.addMethod(setMethod);
        }
        MethodDef setVoidMethod = dispatchWriter.buildPrimitiveSetVoidMethod("dispatchSet" + suffix + "Void", primitiveType);
        if (setVoidMethod != null) {
            classDefBuilder.addMethod(setVoidMethod);
        }
    }

    private MethodDef getBooleanMethod(Method method, boolean state) {
        return MethodDef.override(method)
            .build((aThis, methodParameters) -> ExpressionDef.constant(state).returning());
    }

    @Nullable
    private MethodDef getFindIndexedProperty() {
        if (indexByAnnotationAndValue.isEmpty()) {
            return null;
        }
        TypeDef returnType = TypeDef.of(FIND_INDEXED_PROPERTY_METHOD.getReturnType());
        Set<String> keys = indexByAnnotationAndValue.keySet()
            .stream()
            .map(s -> s.annotationName)
            .collect(Collectors.toSet());
        return MethodDef.builder(FIND_INDEXED_PROPERTY_METHOD.getName())
            .addParameters(FIND_INDEXED_PROPERTY_METHOD.getParameterTypes())
            .addModifiers(Modifier.PUBLIC)
            .returns(returnType)
            .build((aThis, methodParameters) ->
                methodParameters.get(0).invoke("getName", TypeDef.STRING)
                    .asStatementSwitch(returnType, keys.stream()
                        .collect(Collectors.toMap(
                            ExpressionDef::constant,
                            annotationName -> onAnnotationNameMatch(aThis, methodParameters, annotationName, returnType)
                        )), ExpressionDef.nullValue().returning()));
    }

    private StatementDef onAnnotationNameMatch(VariableDef.This aThis,
                                               List<VariableDef.MethodParameter> parameters,
                                               String annotationName,
                                               TypeDef returnType) {
        List<StatementDef> statements = new ArrayList<>();
        VariableDef.MethodParameter annotationValueParameter = parameters.get(1);
        ExpressionDef nullValue;
        if (indexByAnnotationAndValue.keySet().stream().anyMatch(s -> s.annotationName.equals(annotationName) && s.value == null)) {
            String propertyName = indexByAnnotationAndValue.get(new AnnotationWithValue(annotationName, null));
            int propertyIndex = getPropertyIndex(propertyName);
            nullValue = aThis.invoke(FIND_PROPERTY_BY_INDEX_METHOD, ExpressionDef.constant(propertyIndex));
        } else {
            nullValue = ExpressionDef.nullValue();
        }
        statements.add(
            annotationValueParameter.ifNull(
                nullValue.returning()
            )
        );
        Set<String> valueMatches = indexByAnnotationAndValue.keySet()
            .stream()
            .filter(s -> s.annotationName.equals(annotationName) && s.value != null)
            .map(s -> s.value)
            .collect(Collectors.toSet());
        if (!valueMatches.isEmpty()) {
            statements.add(annotationValueParameter.asExpressionSwitch(returnType, valueMatches.stream()
                .collect(Collectors.toMap(ExpressionDef::constant, e -> {
                    String propertyName = indexByAnnotationAndValue.get(new AnnotationWithValue(annotationName, e));
                    int propertyIndex = getPropertyIndex(propertyName);
                    return aThis.invoke(FIND_PROPERTY_BY_INDEX_METHOD, ExpressionDef.constant(propertyIndex));
                })), ExpressionDef.nullValue()).returning()
            );
        }
        statements.add(ExpressionDef.nullValue().returning());
        return StatementDef.multi(statements);
    }

    @Nullable
    private MethodDef getGetIndexedProperties() {
        if (indexByAnnotations.isEmpty()) {
            return null;
        }

        TypeDef returnType = TypeDef.of(GET_INDEXED_PROPERTIES.getReturnType());
        return MethodDef.builder(GET_INDEXED_PROPERTIES.getName())
            .returns(returnType)
            .addModifiers(Modifier.PUBLIC)
            .addParameters(GET_INDEXED_PROPERTIES.getParameterTypes())
            .build((aThis, methodParameters) ->
                methodParameters.get(0).invoke("getName", TypeDef.STRING)
                    .asExpressionSwitch(returnType, indexByAnnotations.keySet().stream()
                        .collect(Collectors.toMap(
                            ExpressionDef::constant,
                            annotationName ->
                                aThis.invoke(
                                    GET_BP_INDEXED_SUBSET_METHOD,
                                    introspectionTypeDef.getStaticField(annotationIndexFields.get(annotationName))
                                )
                        )), GenUtils.listOf(List.of()))
                    .returning());
    }

    private int getPropertyIndex(String propertyName) {
        BeanPropertyData beanPropertyData = beanProperties.stream().filter(bp -> bp.name.equals(propertyName)).findFirst().orElse(null);
        if (beanPropertyData != null) {
            return beanProperties.indexOf(beanPropertyData);
        }
        throw new IllegalStateException("Property not found: " + propertyName + " " + beanClassElement.getName());
    }

    /**
     * Orders the visited declared constructors so that the constructor described by
     * {@link BeanIntrospection#getConstructor()} comes first, per the contract of
     * {@link BeanIntrospection#getConstructors()}.
     */
    private List<MethodElement> getOrderedDeclaredConstructors() {
        if (declaredConstructors.isEmpty()) {
            return List.of();
        }
        List<MethodElement> ordered = new ArrayList<>(declaredConstructors);
        MethodElement instantiatingConstructor = constructor != null ? constructor : defaultConstructor;
        if (instantiatingConstructor != null) {
            MethodElement match = instantiatingConstructor instanceof ConstructorElement
                ? ordered.stream().filter(candidate -> isSameConstructor(candidate, instantiatingConstructor)).findFirst().orElse(null)
                : null;
            if (match != null) {
                ordered.remove(match);
                ordered.add(0, match);
            } else {
                // a static creator, or a constructor that was not visited as a declared one
                ordered.add(0, instantiatingConstructor);
            }
        }
        return ordered.stream().map(BeanIntrospectionWriter::withEnclosingInstanceParameter).toList();
    }

    /**
     * The constructor of a non-static inner class takes the enclosing instance as an implicit first
     * parameter. {@link java.lang.reflect.Constructor#getParameterTypes()} reports it, the source level
     * view of the element does not. Describe it, so that a described constructor lines up with its
     * reflective counterpart and can be instantiated through
     * {@link io.micronaut.core.beans.BeanConstructor#instantiate(Object...)}.
     *
     * @param constructor The declared constructor
     * @return The constructor, with the enclosing instance parameter prepended if one is implied
     */
    private static MethodElement withEnclosingInstanceParameter(MethodElement constructor) {
        if (!(constructor instanceof ConstructorElement)) {
            // a static creator takes no enclosing instance
            return constructor;
        }
        ClassElement declaringType = constructor.getDeclaringType();
        if (!declaringType.isInner() || declaringType.isStatic()) {
            return constructor;
        }
        ClassElement enclosingType = declaringType.getEnclosingType().orElse(null);
        if (enclosingType == null) {
            return constructor;
        }
        return constructor.withParameters(ArrayUtils.concat(
            new ParameterElement[]{ParameterElement.of(enclosingType, ENCLOSING_INSTANCE_PARAMETER_NAME)},
            constructor.getParameters()
        ));
    }

    private static boolean isSameConstructor(MethodElement a, MethodElement b) {
        if (a == b) {
            return true;
        }
        ParameterElement[] parameters1 = a.getParameters();
        ParameterElement[] parameters2 = b.getParameters();
        if (parameters1.length != parameters2.length) {
            return false;
        }
        for (int i = 0; i < parameters1.length; i++) {
            if (!parameters1[i].getType().getName().equals(parameters2[i].getType().getName())) {
                return false;
            }
        }
        return true;
    }

    private ExpressionDef newBeanConstructorRef(MethodElement declaredConstructor,
                                                int constructorIndex,
                                                Function<String, ExpressionDef> loadClassValueExpressionFn) {
        return ClassTypeDef.of(AbstractInitializableBeanIntrospection.BeanConstructorRef.class)
            .instantiate(
                BEAN_CONSTRUCTOR_REF_CONSTRUCTOR,

                // 1: annotation metadata
                getAnnotationMetadataExpression(declaredConstructor.getAnnotationMetadata(), loadClassValueExpressionFn),
                // 2: arguments
                ArrayUtils.isEmpty(declaredConstructor.getParameters()) ? ExpressionDef.nullValue() : ArgumentExpUtils.pushBuildArgumentsForMethod(
                    annotationMetadata,
                    declaredConstructor.getOwningType(),
                    introspectionTypeDef,
                    Arrays.asList(declaredConstructor.getParameters()),
                    loadClassValueExpressionFn
                ),
                // 3: instantiate dispatch index
                ExpressionDef.constant(constructorIndex),
                // 4: a constructor of the bean type, or a static creator method
                ExpressionDef.constant(!declaredConstructor.isStatic())
            );
    }

    private MethodDef getInstantiateConstructorMethod(List<MethodElement> orderedDeclaredConstructors) {
        return MethodDef.override(INSTANTIATE_CONSTRUCTOR_INTERNAL_METHOD)
            .build((aThis, methodParameters) -> {
                Map<ExpressionDef.Constant, StatementDef> switchCases = new LinkedHashMap<>();
                for (int i = 0; i < orderedDeclaredConstructors.size(); i++) {
                    MethodElement declaredConstructor = orderedDeclaredConstructors.get(i);
                    List<StatementDef> statements = new ArrayList<>();
                    List<ExpressionDef> values = IntStream.range(0, declaredConstructor.getParameters().length)
                        .<ExpressionDef>mapToObj(index -> methodParameters.get(1).arrayElement(index))
                        .toList();
                    statements.add(
                        MethodGenUtils.invokeBeanConstructor(ClassElement.of(introspectionName), declaredConstructor, true, values, statements)
                            .returning()
                    );
                    switchCases.put(ExpressionDef.constant(i), StatementDef.multi(statements));
                }
                return methodParameters.get(0).asStatementSwitch(
                    TypeDef.OBJECT,
                    switchCases,
                    aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX_METHOD, methodParameters.get(0)).doThrow()
                );
            });
    }

    private MethodDef getSingletonInstanceMethod(Method method) {
        return MethodDef.override(method)
            .build((aThis, methodParameters) -> beanType.getStaticField("INSTANCE", beanType).returning());
    }

    private MethodDef getInstantiateMethod(MethodElement constructor, Method method) {
        return MethodDef.override(method)
            .build((aThis, methodParameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                if (method.getParameters().length == 0) {
                    statements.add(
                        MethodGenUtils.invokeBeanConstructor(ClassElement.of(introspectionName), constructor, true, null, statements)
                            .returning()
                    );
                } else {
                    List<ExpressionDef> values = IntStream.range(0, constructor.getSuspendParameters().length)
                            .<ExpressionDef>mapToObj(index -> methodParameters.get(0).arrayElement(index))
                            .toList();
                    statements.add(
                        MethodGenUtils.invokeBeanConstructor(ClassElement.of(introspectionName), constructor, true, values, statements).returning()
                    );
                }
                return StatementDef.multi(statements);
            });
    }

    /**
     * Builds the override of {@code instantiateProvidedInternal(Object[], boolean[])}: the presence of each
     * argument comes from the second parameter instead of from the value not being {@code null}, so an
     * argument that was not provided takes its parameter's default and a provided {@code null} stays
     * {@code null}.
     *
     * @param constructor The constructor
     * @return The method
     */
    private MethodDef getInstantiateWithProvidedMethod(MethodElement constructor) {
        return MethodDef.override(INSTANTIATE_INTERNAL_PROVIDED_METHOD)
            .build((aThis, methodParameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                int length = constructor.getParameters().length;
                List<ExpressionDef> values = IntStream.range(0, length)
                    .<ExpressionDef>mapToObj(index -> methodParameters.get(0).arrayElement(index))
                    .toList();
                List<ExpressionDef> provided = IntStream.range(0, length)
                    .<ExpressionDef>mapToObj(index -> methodParameters.get(1).arrayElement(index))
                    .toList();
                statements.add(
                    MethodGenUtils.invokeBeanConstructor(
                        constructor,
                        constructor.isReflectionRequired(ClassElement.of(introspectionName)),
                        true,
                        values,
                        provided,
                        statements
                    ).returning()
                );
                return StatementDef.multi(statements);
            });
    }

    private ExpressionDef getAnnotationMetadataExpression(AnnotationMetadata annotationMetadata, Function<String, ExpressionDef> loadClassValueExpressionFn) {
        MutableAnnotationMetadata.contributeDefaults(
            this.annotationMetadata,
            annotationMetadata
        );

        annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        if (annotationMetadata.isEmpty()) {
            return ExpressionDef.nullValue();
        } else if (annotationMetadata instanceof AnnotationMetadataReference annotationMetadataReference) {
            return AnnotationMetadataGenUtils.annotationMetadataReference(annotationMetadataReference);
        } else if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
            return AnnotationMetadataGenUtils.instantiateNewMetadataHierarchy(annotationMetadataHierarchy, loadClassValueExpressionFn);
        } else if (annotationMetadata instanceof MutableAnnotationMetadata mutableAnnotationMetadata) {
            return AnnotationMetadataGenUtils.instantiateNewMetadata(mutableAnnotationMetadata, loadClassValueExpressionFn);
        } else {
            throw new IllegalStateException("Unknown annotation metadata:  " + annotationMetadata);
        }
    }

    private static String computeShortIntrospectionName(String packageName, String className) {
        return computeIntrospectionName(packageName, NameUtils.getSimpleName(className), className);
    }

    private static String computeIntrospectionName(String packageName, String className) {
        return computeIntrospectionName(packageName, className.replace('.', '_'), className);
    }

    /**
     * Computes the name of the generated introspection, shortening it if it would be too long to
     * be used as a file name.
     *
     * <p>The name is written to the file system twice: as {@code <name>.class} and, more
     * importantly, as the file name of the
     * {@code META-INF/micronaut/io.micronaut.core.beans.BeanIntrospectionReference/<name>} service
     * descriptor, where the whole name including the package is a single path segment. Most file
     * systems reject a path segment longer than 255 bytes, which an introspection generated on
     * behalf of another element exceeds as soon as the package is deeply nested, because such a
     * name repeats the fully qualified class name after the package.</p>
     *
     * @param packageName The package the introspection is generated into
     * @param simpleName  The name of the introspection within that package, without the marker or suffix
     * @param className   The introspected type, used to keep a shortened name unique
     * @return The introspection name
     */
    private static String computeIntrospectionName(String packageName, String simpleName, String className) {
        String introspectionName = packageName + ".$" + simpleName + INTROSPECTION_SUFFIX;
        if (introspectionName.length() <= MAX_INTROSPECTION_NAME_LENGTH) {
            return introspectionName;
        }
        // Keep the tail of the name, which carries the simple name of the introspected type, and
        // make it unique again with a stable hash of the type the introspection is generated for
        String hash = "_" + Integer.toHexString(className.hashCode());
        int available = MAX_INTROSPECTION_NAME_LENGTH - packageName.length() - 2 - hash.length() - INTROSPECTION_SUFFIX.length();
        if (available < 1) {
            // the package alone is already too long, nothing but the hash can be kept
            return packageName + ".$" + hash.substring(1) + INTROSPECTION_SUFFIX;
        }
        return packageName + ".$" + simpleName.substring(simpleName.length() - available) + hash + INTROSPECTION_SUFFIX;
    }

    /**
     * Visit the constructor. If any.
     *
     * @param constructor The constructor method
     */
    void visitConstructor(MethodElement constructor) {
        this.constructor = constructor;
        processConstructorEvaluatedMetadata(constructor);
    }

    /**
     * Visit the default constructor. If any.
     *
     * @param constructor The constructor method
     */
    void visitDefaultConstructor(MethodElement constructor) {
        this.defaultConstructor = constructor;
        processConstructorEvaluatedMetadata(constructor);
    }

    /**
     * Visit a declared constructor that should be described by the introspection and exposed via
     * {@link BeanIntrospection#getConstructors()}.
     *
     * @param constructor The constructor
     */
    void visitDeclaredConstructor(MethodElement constructor) {
        declaredConstructors.add(constructor);
        processConstructorEvaluatedMetadata(constructor);
    }

    private void processConstructorEvaluatedMetadata(MethodElement constructor) {
        this.evaluatedExpressionProcessor.processEvaluatedExpressions(constructor.getAnnotationMetadata(), null);
        for (ParameterElement parameter : constructor.getParameters()) {
            this.evaluatedExpressionProcessor.processEvaluatedExpressions(parameter.getAnnotationMetadata(), null);
        }
    }

    @Override
    public Element[] getOriginatingElements() {
        return originatingElements.getOriginatingElements();
    }

    @Override
    public void addOriginatingElement(Element element) {
        originatingElements.addOriginatingElement(element);
    }

    private record ExceptionDispatchTarget(Class<?> exceptionType,
                                           String message) implements DispatchWriter.DispatchTarget {

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray) {
            return ClassTypeDef.of(exceptionType).instantiate(ExpressionDef.constant(message)).doThrow();
        }

        @Override
        public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            return ClassTypeDef.of(exceptionType).instantiate(ExpressionDef.constant(message)).doThrow();
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return null;
        }
    }

    /**
     * Copy constructor "with" method writer.
     */
    private final class CopyConstructorDispatchTarget implements DispatchWriter.DispatchTarget {

        private final ClassTypeDef beanType;
        private final List<BeanPropertyData> beanProperties;
        private final DispatchWriter dispatchWriter;
        private final MethodElement constructor;
        private final Map<String, Integer> propertyNames = new HashMap<>();
        private StatementDef statement;

        private CopyConstructorDispatchTarget(ClassTypeDef beanType,
                                              List<BeanPropertyData> beanProperties,
                                              DispatchWriter dispatchWriter,
                                              MethodElement constructor) {
            this.beanType = beanType;
            this.beanProperties = beanProperties;
            this.dispatchWriter = dispatchWriter;
            this.constructor = constructor;
        }

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            if (statement == null) {
                // The unique statement provided for the switch case should produce one case
                List<StatementDef> statements = new ArrayList<>();
                statements.add(createStatement(caseExpression, target, value, statements));
                statement = StatementDef.multi(statements);
            }
            return statement;
        }

        private StatementDef createStatement(ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value, List<StatementDef> statements) {
            // In this case we have to do the copy constructor approach
            Set<BeanPropertyData> constructorProps = new LinkedHashSet<>();

            boolean isMutable = true;
            String nonMutableMessage = null;
            ParameterElement[] parameters = constructor.getParameters();
            Object[] constructorArguments = new Object[parameters.length];
            boolean[] newValueArguments = new boolean[parameters.length];

            for (int i = 0; i < parameters.length; i++) {
                ParameterElement parameter = parameters[i];
                String parameterName = parameter.getName();
                String propertyName = resolvePropertyNameForConstructorArgument(parameterName);

                BeanPropertyData prop = beanProperties.stream()
                    .filter(bp -> bp.name.equals(propertyName))
                    .findAny().orElse(null);

                Integer propertyIndex = propertyNames.get(propertyName);
                if (propertyIndex != null && propertyNames.size() == 1) {
                    newValueArguments[i] = true;
                    if (prop != null) {
                        constructorProps.add(prop);
                    }
                    continue;
                }

                int readDispatchIndex = prop == null ? -1 : prop.getDispatchIndex;
                if (readDispatchIndex != -1) {
                    Object member;
                    ClassElement propertyType;
                    DispatchWriter.DispatchTarget dispatchTarget = dispatchWriter.getDispatchTargets().get(readDispatchIndex);
                    if (dispatchTarget instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                        MethodElement methodElement = methodDispatchTarget.getMethodElement();
                        propertyType = methodElement.getGenericReturnType();
                        member = methodElement;
                    } else if (dispatchTarget instanceof DispatchWriter.FieldGetDispatchTarget fieldGetDispatchTarget) {
                        FieldElement field = fieldGetDispatchTarget.getField();
                        propertyType = field.getGenericType();
                        member = field;
                    } else if (dispatchTarget instanceof DispatchWriter.FieldGetReflectionDispatchTarget fieldGetDispatchTarget) {
                        FieldElement field = fieldGetDispatchTarget.getField();
                        propertyType = field.getGenericType();
                        member = field;
                    } else {
                        throw new IllegalStateException();
                    }
                    if (propertyType.isAssignable(parameter.getGenericType())) {
                        constructorArguments[i] = member;
                        constructorProps.add(prop);
                    } else {
                        isMutable = false;
                        nonMutableMessage = "Cannot create copy of type [" + beanType.getName() + "]. Property of type [" + propertyType.getName() + "] is not assignable to constructor argument [" + parameterName + "]";
                    }
                } else {
                    isMutable = false;
                    nonMutableMessage = "Cannot create copy of type [" + beanType.getName() + "]. Constructor contains argument [" + parameterName + "] that is not a readable property";
                    break;
                }
            }

            if (isMutable) {
                return target.cast(beanType).newLocal("prevBean", prevBeanVar -> {
                    List<ExpressionDef> values = new ArrayList<>(constructorArguments.length);
                    for (int i = 0; i < parameters.length; i++) {
                        ParameterElement parameter = parameters[i];
                        Object constructorArgument = constructorArguments[i];

                        Integer propertyIndex = propertyNames.get(resolvePropertyNameForConstructorArgument(parameter.getName()));
                        ExpressionDef paramExp;
                        if (newValueArguments[i]) {
                            paramExp = value.cast(TypeDef.erasure(parameter.getType()));
                        } else if (propertyIndex != null) {
                            ExpressionDef oldValueExp;
                            if (constructorArgument instanceof MethodElement readMethod) {
                                oldValueExp = prevBeanVar.invoke(readMethod);
                            } else {
                                oldValueExp = prevBeanVar.field((FieldElement) constructorArgument);
                            }
                            ExpressionDef.Cast newPropertyValue = value.cast(TypeDef.erasure(parameter.getType()));
                            paramExp = caseExpression.equalsStructurally(ExpressionDef.constant((int) propertyIndex)).doIfElse(
                                newPropertyValue,
                                oldValueExp
                            );
                        } else {
                            ExpressionDef oldValueExp;
                            if (constructorArgument instanceof MethodElement readMethod) {
                                oldValueExp = prevBeanVar.invoke(readMethod);
                            } else {
                                oldValueExp = prevBeanVar.field((FieldElement) constructorArgument);
                            }
                            paramExp = oldValueExp;
                        }
                        values.add(paramExp);
                    }

                    // NOTE: It doesn't make sense to check defaults for the copy constructor
                    ExpressionDef newInstance = MethodGenUtils.invokeBeanConstructor(
                        ClassElement.of(introspectionName),
                        constructor,
                        false,
                        values,
                        statements
                    );
                    return withSetSettersAndFields(newInstance, prevBeanVar, constructorProps);
                });
            } else {
                // In this case the bean cannot be mutated via either copy constructor or setter so simply throw an exception
                return ClassTypeDef.of(UnsupportedOperationException.class).instantiate(ExpressionDef.constant(nonMutableMessage)).doThrow();
            }
        }

        @Override
        public StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray) {
            throw new IllegalStateException("Not supported");
        }

        private StatementDef withSetSettersAndFields(ExpressionDef newInstance,
                                                     VariableDef prevBeanVar,
                                                     Set<BeanPropertyData> constructorProps) {
            List<BeanPropertyData> readWriteProps = beanProperties.stream()
                    .filter(bp -> bp.setDispatchIndex != -1 && bp.getDispatchIndex != -1 && !constructorProps.contains(bp)).toList();

            if (readWriteProps.isEmpty()) {
                return newInstance.returning();
            }
            return newInstance
                    .newLocal("newBean", newBeanVar -> {
                        List<StatementDef> statements = new ArrayList<>();
                        for (BeanPropertyData readWriteProp : readWriteProps) {
                            DispatchWriter.DispatchTarget readDispatch = dispatchWriter.getDispatchTargets().get(readWriteProp.getDispatchIndex);
                            ExpressionDef oldValueExp;
                            if (readDispatch instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                                MethodElement readMethod = methodDispatchTarget.getMethodElement();
                                oldValueExp = prevBeanVar.invoke(readMethod);
                            } else if (readDispatch instanceof DispatchWriter.FieldGetDispatchTarget fieldGetDispatchTarget) {
                                FieldElement fieldElement = fieldGetDispatchTarget.getField();
                                oldValueExp = prevBeanVar.field(fieldElement);
                            } else if (readDispatch instanceof DispatchWriter.FieldGetReflectionDispatchTarget fieldGetDispatchTarget) {
                                FieldElement fieldElement = fieldGetDispatchTarget.getField();
                                oldValueExp = prevBeanVar.field(fieldElement);
                            } else {
                                throw new IllegalStateException();
                            }

                            DispatchWriter.DispatchTarget writeDispatch = dispatchWriter.getDispatchTargets().get(readWriteProp.setDispatchIndex);
                            if (writeDispatch instanceof DispatchWriter.MethodDispatchTarget methodDispatchTarget) {
                                MethodElement writeMethod = methodDispatchTarget.getMethodElement();
                                statements.add(
                                        newBeanVar.invoke(
                                                writeMethod,
                                                oldValueExp
                                        )
                                );
                            } else if (writeDispatch instanceof DispatchWriter.FieldSetDispatchTarget fieldSetDispatchTarget) {
                                FieldElement fieldElement = fieldSetDispatchTarget.getField();
                                statements.add(
                                        newBeanVar.field(fieldElement).assign(oldValueExp)
                                );
                            } else if (writeDispatch instanceof DispatchWriter.FieldSetReflectionDispatchTarget fieldSetDispatchTarget) {
                                FieldElement fieldElement = fieldSetDispatchTarget.getField();
                                statements.add(
                                        newBeanVar.field(fieldElement).assign(oldValueExp)
                                );
                            } else {
                                throw new IllegalStateException();
                            }

                        }
                        statements.add(newBeanVar.returning());
                        return StatementDef.multi(statements);
                    });
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return constructor.getDeclaringType();
        }

        private String resolvePropertyNameForConstructorArgument(String parameterName) {
            if (hasBeanProperty(parameterName)) {
                return parameterName;
            }
            if (parameterName.length() > 1 && parameterName.charAt(0) == '$') {
                String accessorPropertyName = "$" + Character.toUpperCase(parameterName.charAt(1)) + parameterName.substring(2);
                if (hasBeanProperty(accessorPropertyName)) {
                    return accessorPropertyName;
                }
            }
            return parameterName;
        }

        private boolean hasBeanProperty(String propertyName) {
            return propertyNames.containsKey(propertyName) ||
                beanProperties.stream().anyMatch(bp -> bp.name.equals(propertyName));
        }

    }

    private record BeanMethodData(MethodElement methodElement, int dispatchIndex) {
    }

    /**
     * @param name
     * @param type
     * @param readType
     * @param writeType
     * @param getDispatchIndex
     * @param setDispatchIndex
     * @param withMethodDispatchIndex
     * @param isReadOnly
     * @param members
     */
    private record BeanPropertyData(String name,
                                    ClassElement type,
                                    @Nullable ClassElement readType,
                                    @Nullable ClassElement writeType,
                                    int getDispatchIndex,
                                    int setDispatchIndex,
                                    int withMethodDispatchIndex,
                                    boolean isReadOnly,
                                    List<BeanPropertyMemberData> members) {
    }

    /**
     * A member of a property to be included in the introspection.
     *
     * @param member   The field, read method or write method, of the bean type or of a super type declaring it
     * @param accessor The member of the bean type the value of the member is read through: the field, the
     *                 read method the bean type declares or inherits, which overrides the read method of a
     *                 super type, or the write method; {@code null} for a field hidden by the field of the
     *                 property, which is read through the class declaring it
     * @param type     The type of the member carrying the member's own annotation metadata
     */
    record PropertyMemberDef(MemberElement member, @Nullable MemberElement accessor, ClassElement type) {
    }

    /**
     * @param elementType       The kind of the member
     * @param declaringType     The type declaring the member
     * @param name              The name of the member
     * @param type              The type of the member carrying the member's own annotation metadata
     * @param readDispatchIndex The dispatch index to read the member, or -1
     * @param writeDispatchIndex The dispatch index to write the member, or -1
     * @param flags             The flags of {@link AbstractInitializableBeanIntrospection.BeanPropertyMemberRef}
     */
    private record BeanPropertyMemberData(ElementType elementType,
                                          ClassElement declaringType,
                                          String name,
                                          ClassElement type,
                                          int readDispatchIndex,
                                          int writeDispatchIndex,
                                          int flags) {
    }

    /**
     * index to be created.
     *
     * @param annotationName The annotation name
     * @param value          The annotation value
     */
    private record AnnotationWithValue(String annotationName, @Nullable String value) {

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            AnnotationWithValue that = (AnnotationWithValue) o;
            return annotationName.equals(that.annotationName) && Objects.equals(value, that.value);
        }

        @Override
        public int hashCode() {
            return annotationName.hashCode();
        }
    }
}
