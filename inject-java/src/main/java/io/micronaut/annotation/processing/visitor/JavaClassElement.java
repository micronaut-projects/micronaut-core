/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.annotation.processing.visitor;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.javadoc.Javadoc;
import com.github.javaparser.javadoc.JavadocBlockTag;
import io.micronaut.annotation.processing.PostponeToNextRoundException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NullMarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PackageElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.ast.UnresolvedTypeKind;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.utils.AstBeanPropertiesUtils;
import io.micronaut.inject.ast.utils.EnclosedElementsQuery;
import io.micronaut.inject.processing.JavaModelUtils;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Types;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A class element returning data from a {@link TypeElement}.
 *
 * @author James Kleeh
 * @author graemerocher
 * @author Denis Stepanov
 * @since 1.0
 */
@Internal
public class JavaClassElement extends AbstractTypeAwareJavaElement implements ArrayableClassElement {
    private static final String KOTLIN_METADATA = "kotlin.Metadata";
    private static final Set<String> OPTIONAL_TYPE_NAMES = Set.of(
        "java.util.Optional", "java.util.OptionalInt", "java.util.OptionalLong", "java.util.OptionalDouble");
    private static final String PREFIX_IS = "is";
    protected final TypeElement classElement;
    protected final int arrayDimensions;
    @Nullable
    protected String doc;
    @Nullable
    // Not null means raw type definition: "List myMethod()"
    // Null value means a class definition: "class List<T> {}"
    final List<? extends TypeMirror> typeArguments;

    private final boolean isTypeVariable;
    @Nullable
    private List<PropertyElement> beanProperties;
    @Nullable
    private String simpleName;
    @Nullable
    private String name;
    @Nullable
    private String packageName;
    @Nullable
    private PackageElement resolvedPackage;
    @Nullable
    private Boolean packageNullMarked;
    @Nullable
    private Map<String, ClassElement> resolvedTypeArguments;
    @Nullable
    private Map<String, Map<String, ClassElement>> resolvedAllTypeArguments;
    @Nullable
    private ClassElement resolvedSuperType;
    @Nullable
    private List<ClassElement> resolvedInterfaces;
    private boolean hasErrorousInterface;
    private final JavaEnclosedElementsQuery enclosedElementsQuery = new JavaEnclosedElementsQuery(false, element -> true);
    private final JavaEnclosedElementsQuery sourceEnclosedElementsQuery = new JavaEnclosedElementsQuery(true, element -> true);
    @Nullable
    private JavaEnclosedElementsQuery resolvedEnclosedElementsQuery;
    @Nullable
    private JavaEnclosedElementsQuery resolvedOrAbstractEnclosedElementsQuery;
    @Nullable
    private ElementAnnotationMetadata elementTypeAnnotationMetadata;
    // Innermost dimension first. These describe type uses, not the legacy injection metadata.
    private List<MutableAnnotationMetadataDelegate<AnnotationMetadata>> arrayTypeAnnotations = List.of();
    @Nullable
    private ClassElement theType;
    @Nullable
    private AnnotationMetadata annotationMetadata;

    /**
     * @param nativeType The native type
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     */
    @Internal
    public JavaClassElement(JavaNativeElement.Class nativeType, ElementAnnotationMetadataFactory annotationMetadataFactory, JavaVisitorContext visitorContext) {
        this(nativeType, annotationMetadataFactory, visitorContext, null, null, 0, false, null);
    }

    /**
     * @param nativeType The native type
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     * @param typeArguments The declared type arguments
     * @param resolvedTypeArguments The resolvedTypeArguments
     */
    JavaClassElement(JavaNativeElement.Class nativeType,
                     ElementAnnotationMetadataFactory annotationMetadataFactory,
                     JavaVisitorContext visitorContext,
                     List<? extends TypeMirror> typeArguments,
                     @Nullable
                     Map<String, ClassElement> resolvedTypeArguments) {
        this(nativeType, annotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, 0, false, null);
    }

    /**
     * @param nativeType The native type
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     * @param typeArguments The declared type arguments
     * @param resolvedTypeArguments The resolvedTypeArguments
     * @param doc The optional documentation
     */
    JavaClassElement(JavaNativeElement.Class nativeType,
                     ElementAnnotationMetadataFactory annotationMetadataFactory,
                     JavaVisitorContext visitorContext,
                     @Nullable
                     List<? extends TypeMirror> typeArguments,
                     @Nullable
                     Map<String, ClassElement> resolvedTypeArguments,
                     @Nullable
                     String doc) {
        this(nativeType, annotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, 0, false, doc);
    }

    /**
     * @param nativeType The native type
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     * @param typeArguments The declared type arguments
     * @param resolvedTypeArguments The resolvedTypeArguments
     * @param arrayDimensions The number of array dimensions
     */
    JavaClassElement(JavaNativeElement.Class nativeType,
                     ElementAnnotationMetadataFactory annotationMetadataFactory,
                     JavaVisitorContext visitorContext,
                     @Nullable
                     List<? extends TypeMirror> typeArguments,
                     @Nullable
                     Map<String, ClassElement> resolvedTypeArguments,
                     int arrayDimensions) {
        this(nativeType, annotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, arrayDimensions, false, null);
    }

    /**
     * @param nativeType The native type
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     * @param typeArguments The declared type arguments
     * @param resolvedTypeArguments The resolvedTypeArguments
     * @param arrayDimensions The number of array dimensions
     * @param doc The optional documentation
     */
    JavaClassElement(JavaNativeElement.Class nativeType,
                     ElementAnnotationMetadataFactory annotationMetadataFactory,
                     JavaVisitorContext visitorContext,
                     @Nullable
                     List<? extends TypeMirror> typeArguments,
                     @Nullable
                     Map<String, ClassElement> resolvedTypeArguments,
                     int arrayDimensions,
                     @Nullable String doc) {
        this(nativeType, annotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, arrayDimensions, false, doc);
    }

    /**
     * @param nativeType The {@link TypeElement}
     * @param annotationMetadataFactory The annotation metadata factory
     * @param visitorContext The visitor context
     * @param typeArguments The declared type arguments
     * @param resolvedTypeArguments The resolvedTypeArguments
     * @param arrayDimensions The number of array dimensions
     * @param isTypeVariable Is the type a type variable
     * @param doc            The optional documentation
     */
    JavaClassElement(JavaNativeElement.Class nativeType,
                     ElementAnnotationMetadataFactory annotationMetadataFactory,
                     JavaVisitorContext visitorContext,
                     @Nullable List<? extends TypeMirror> typeArguments,
                     @Nullable
                     Map<String, ClassElement> resolvedTypeArguments,
                     int arrayDimensions,
                     boolean isTypeVariable,
                     @Nullable
                     String doc) {
        super(nativeType, annotationMetadataFactory, visitorContext);
        this.classElement = nativeType.element();
        this.typeArguments = typeArguments;
        this.resolvedTypeArguments = resolvedTypeArguments;
        this.arrayDimensions = arrayDimensions;
        this.isTypeVariable = isTypeVariable;
        this.doc = doc;
    }

    @Override
    public Optional<String> getDocumentation(boolean parse) {
        return !parse || doc == null ? super.getDocumentation(parse) : Optional.of(doc);
    }

    @Override
    public String getCanonicalName() {
        return classElement.getQualifiedName().toString();
    }

    @Override
    public boolean hasUnresolvedTypes(UnresolvedTypeKind... kind) {
        List<? extends TypeMirror> interfaces = this.classElement.getInterfaces();
        for (UnresolvedTypeKind unresolvedTypeKind : kind) {
            switch (unresolvedTypeKind) {
                case INTERFACE -> {
                    for (TypeMirror anInterface : interfaces) {
                        if (anInterface.getKind() == TypeKind.ERROR) {
                            return true;
                        }
                    }
                }
                case SUPERCLASS -> {
                    TypeMirror superclass = this.classElement.getSuperclass();
                    if (superclass.getKind() == TypeKind.ERROR) {
                        return true;
                    }
                }
                default -> {
                    // no-op
                }
            }
        }
        return false;
    }

    @Override
    public JavaNativeElement.Class getNativeType() {
        return (JavaNativeElement.Class) super.getNativeType();
    }

    @Override
    protected JavaClassElement copyThis() {
        return copyArrayTypeAnnotations(new JavaClassElement(getNativeType(), elementAnnotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, arrayDimensions));
    }

    @Override
    public ClassElement withTypeArguments(Map<String, ClassElement> newTypeArguments) {
        return copyArrayTypeAnnotations(new JavaClassElement(getNativeType(), elementAnnotationMetadataFactory, visitorContext, typeArguments, newTypeArguments, arrayDimensions));
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (ClassElement) super.withAnnotationMetadata(annotationMetadata);
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        if (getNativeType().typeMirror() == null) {
            return super.getAnnotationMetadataToWrite();
        }
        return getTypeAnnotationMetadata();
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        if (presetAnnotationMetadata != null) {
            return presetAnnotationMetadata;
        }
        if (annotationMetadata == null) {
            if (getNativeType().typeMirror() == null) {
                annotationMetadata = super.getAnnotationMetadata();
            } else {
                annotationMetadata = new AnnotationMetadataHierarchy(true, super.getAnnotationMetadata(),
                    getNullabilityAnnotationMetadata());
            }
        }
        return annotationMetadata;
    }

    @Override
    protected MutableAnnotationMetadataDelegate<AnnotationMetadata> getNullabilityAnnotationMetadata() {
        return isArray() ? elementAnnotationMetadataFactory.buildTypeAnnotations(this) : getTypeAnnotationMetadata();
    }

    @Override
    protected boolean hasNullMarked() {
        Boolean pkgNullMarked = packageNullMarked;
        if (pkgNullMarked == null) {
            pkgNullMarked = getPackage().hasStereotype(NullMarked.class);
            packageNullMarked = pkgNullMarked;
        }
        return pkgNullMarked || hasStereotype(NullMarked.class);
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getTypeAnnotationMetadata() {
        if (isArray() && !arrayTypeAnnotations.isEmpty()) {
            return arrayDimensions <= arrayTypeAnnotations.size()
                ? arrayTypeAnnotations.get(arrayDimensions - 1)
                : ArrayableClassElement.super.getTypeAnnotationMetadata();
        }
        if (elementTypeAnnotationMetadata == null) {
            elementTypeAnnotationMetadata = elementAnnotationMetadataFactory.buildTypeAnnotations(this);
        }
        return elementTypeAnnotationMetadata;
    }

    final JavaClassElement withArrayTypeAnnotations(List<MutableAnnotationMetadataDelegate<AnnotationMetadata>> annotations) {
        JavaClassElement copy = (JavaClassElement) makeCopy();
        copy.arrayTypeAnnotations = List.copyOf(annotations);
        return copy;
    }

    protected final <T extends JavaClassElement> T copyArrayTypeAnnotations(T copy) {
        ((JavaClassElement) copy).arrayTypeAnnotations = arrayTypeAnnotations;
        return copy;
    }

    @Override
    public boolean isTypeVariable() {
        return isTypeVariable;
    }

    @Override
    public String toString() {
        return getName();
    }

    @Override
    public boolean isInner() {
        return classElement.getNestingKind().isNested();
    }

    @Override
    public boolean isRecord() {
        return JavaModelUtils.isRecord(classElement);
    }

    @Override
    public boolean isSealed() {
        return !classElement.getPermittedSubclasses().isEmpty();
    }

    @Override
    public Collection<ClassElement> getPermittedSubclasses() {
        return classElement.getPermittedSubclasses()
            .stream()
            .map(typeMirror -> newClassElement(typeMirror, getTypeArguments()))
            .toList();
    }

    @Override
    public boolean isPrimitive() {
        return ClassUtils.getPrimitiveType(getName()).isPresent();
    }

    @Override
    public Collection<ClassElement> getInterfaces() {
        if (resolvedInterfaces == null) {
            if (!visitorContext.isVisitUnresolvedInterfaces()) {
                resolvedInterfaces = classElement.getInterfaces().stream()
                    .filter(this::onlyAvailable)
                    .map(mirror -> newClassElement(mirror, getTypeArguments())).toList();
                hasErrorousInterface = classElement.getInterfaces().size() != resolvedInterfaces.size();
            } else {
                resolvedInterfaces = classElement.getInterfaces().stream()
                    .map(mirror -> newClassElement(mirror, getTypeArguments())).toList();
                hasErrorousInterface = false;
            }
        } else if (hasErrorousInterface && visitorContext.isVisitUnresolvedInterfaces()) {
            resolvedInterfaces = classElement.getInterfaces().stream()
                .map(mirror -> newClassElement(mirror, getTypeArguments())).toList();
            hasErrorousInterface = false;
        }
        return resolvedInterfaces;
    }

    private boolean onlyAvailable(TypeMirror mirror) {
        return !(mirror instanceof DeclaredType declaredType) || declaredType.getKind() != TypeKind.ERROR;
    }

    @Override
    public Optional<ClassElement> getSuperType() {
        if (resolvedSuperType == null) {
            final TypeMirror superclass = classElement.getSuperclass();
            if (superclass == null) {
                return Optional.empty();
            }
            final Element element = visitorContext.getTypes().asElement(superclass);
            if (element instanceof TypeElement superElement) {
                if (Object.class.getName().equals(superElement.getQualifiedName().toString())) {
                    return Optional.empty();
                }
                resolvedSuperType = newClassElement(superclass, getTypeArguments());
            }
        }
        return Optional.ofNullable(resolvedSuperType);
    }

    @Override
    public boolean isAbstract() {
        return classElement.getModifiers().contains(Modifier.ABSTRACT);
    }

    @Override
    public boolean isInterface() {
        return JavaModelUtils.isInterface(classElement);
    }

    @Override
    public List<PropertyElement> getBeanProperties() {
        if (beanProperties == null) {
            beanProperties = getBeanProperties(PropertyElementQuery.of(this));
        }
        return Collections.unmodifiableList(beanProperties);
    }

    @Override
    public List<PropertyElement> getBeanProperties(PropertyElementQuery propertyElementQuery) {
        return getBeanProperties(propertyElementQuery, enclosedElementsQuery);
    }

    private List<PropertyElement> getBeanProperties(PropertyElementQuery propertyElementQuery, JavaEnclosedElementsQuery members) {
        if (isRecord()) {
            return AstBeanPropertiesUtils.resolveBeanProperties(propertyElementQuery,
                this,
                () -> getRecordMethods(members.included),
                () -> getRecordFields(members.included),
                true,
                Collections.emptySet(),
                methodElement -> Optional.empty(),
                methodElement -> Optional.empty(),
                this::mapToPropertyElement);
        }
        Function<MethodElement, Optional<String>> customReaderPropertyNameResolver = methodElement -> Optional.empty();
        Function<MethodElement, Optional<String>> customWriterPropertyNameResolver = methodElement -> Optional.empty();
        if (isKotlinClass(getNativeType().element())) {
            Set<String> isProperties = members.getEnclosedElements(this, ElementQuery.ALL_METHODS)
                .stream()
                .map(io.micronaut.inject.ast.Element::getName)
                .filter(method -> method.startsWith(PREFIX_IS))
                .collect(Collectors.toSet());
            if (!isProperties.isEmpty()) {
                customReaderPropertyNameResolver = methodElement -> {
                    String methodName = methodElement.getSimpleName();
                    if (methodName.startsWith(PREFIX_IS)) {
                        return Optional.of(methodName);
                    }
                    return Optional.empty();
                };
                customWriterPropertyNameResolver = methodElement -> {
                    String methodName = methodElement.getSimpleName();
                    String propertyName = NameUtils.getPropertyNameForSetter(methodName);
                    String isPropertyName = PREFIX_IS + NameUtils.capitalize(propertyName);
                    if (isProperties.contains(isPropertyName)) {
                        return Optional.of(isPropertyName);
                    }
                    return Optional.empty();
                };
            }
        }
        return AstBeanPropertiesUtils.resolveBeanProperties(propertyElementQuery,
            this,
            () -> members.getEnclosedElements(this, ElementQuery.ALL_METHODS),
            () -> members.getEnclosedElements(this, ElementQuery.ALL_FIELDS),
            false,
            Collections.emptySet(),
            customReaderPropertyNameResolver,
            customWriterPropertyNameResolver,
            this::mapToPropertyElement);
    }

    private JavaPropertyElement mapToPropertyElement(AstBeanPropertiesUtils.BeanPropertyData value) {
        AnnotationMetadata propertyAnnotationMetadata = null;
        if (isRecord()) {
            for (RecordComponentElement recordComponentElement : classElement.getRecordComponents()) {
                if (recordComponentElement.getSimpleName().toString().equals(value.propertyName)) {
                    propertyAnnotationMetadata = visitorContext.getAnnotationMetadataBuilder().build(recordComponentElement);
                    break;
                }
            }
        }
        return new JavaPropertyElement(
            JavaClassElement.this,
            value.type,
            value.readAccessKind == null ? null : value.getter,
            value.writeAccessKind == null ? null : value.setter,
            value.field,
            value.propertyAccessMember,
            propertyAnnotationMetadata,
            elementAnnotationMetadataFactory,
            value.propertyName,
            value.readAccessKind == null ? null : PropertyElement.AccessKind.valueOf(value.readAccessKind.name()),
            value.writeAccessKind == null ? null : PropertyElement.AccessKind.valueOf(value.writeAccessKind.name()),
            value.isExcluded,
            value.constructorWriteAccess,
            visitorContext,
            findPropertyDoc(value));
    }

    @Nullable
    private String findPropertyDoc(AstBeanPropertiesUtils.BeanPropertyData value) {
        if (isRecord()) {
             try {
                 String docComment = visitorContext.getElements().getDocComment(getNativeType().element());
                 if (docComment != null) {
                     Javadoc javadoc = StaticJavaParser.parseJavadoc(docComment, false);
                     for (JavadocBlockTag t : javadoc.getBlockTags()) {
                         if (t.getType() == JavadocBlockTag.Type.PARAM && t.getName().map(n -> n.equals(value.propertyName)).orElse(false)) {
                             return t.getContent().toText();
                         }
                     }
                 }
             } catch (Exception ignore) {
                 // Ignore
             }
        }
        return null;
    }

    private List<MethodElement> getRecordMethods(Predicate<Element> included) {
        // NOTE: the accessors are resolved from the record components rather than by scanning
        // getEnclosedElements(), because the order and the relative position of the record
        // components and their accessors within the enclosed elements is compiler specific
        // (javac reports declaration order, the Eclipse JDT compiler reports alphabetical order),
        // whereas getRecordComponents() is specified to be in declaration order.
        var methodElements = new ArrayList<MethodElement>();
        for (RecordComponentElement recordComponent : classElement.getRecordComponents()) {
            ExecutableElement accessor = resolveRecordAccessor(recordComponent);
            if (!included.test(accessor)) {
                continue;
            }
            methodElements.add(
                new JavaMethodElement(
                    JavaClassElement.this,
                    new JavaNativeElement.Method(accessor),
                    elementAnnotationMetadataFactory,
                    visitorContext)
            );
        }
        return methodElements;
    }

    /**
     * Resolves the accessor declared for a record component.
     * <p>
     * When a record implements an interface that declares the accessor with a supertype
     * return type, javac emits a synthetic bridge method next to the real accessor. For a
     * record read from a class file javac resolves {@link RecordComponentElement#getAccessor()}
     * by name only and can hand back that bridge, whose return type is the interface's type
     * rather than the component's. The declaration whose return type matches the component
     * is the accessor the record declares.
     *
     * @param recordComponent The record component
     * @return The accessor returning the component type
     */
    private ExecutableElement resolveRecordAccessor(RecordComponentElement recordComponent) {
        ExecutableElement accessor = recordComponent.getAccessor();
        Types types = visitorContext.getTypes();
        TypeMirror componentType = recordComponent.asType();
        if (types.isSameType(accessor.getReturnType(), componentType)) {
            return accessor;
        }
        for (Element enclosedElement : classElement.getEnclosedElements()) {
            if (enclosedElement.getKind() == ElementKind.METHOD
                && enclosedElement instanceof ExecutableElement candidate
                && candidate.getParameters().isEmpty()
                && candidate.getSimpleName().contentEquals(recordComponent.getSimpleName())
                && types.isSameType(candidate.getReturnType(), componentType)) {
                return candidate;
            }
        }
        return accessor;
    }

    private List<FieldElement> getRecordFields(Predicate<Element> included) {
        var fieldElements = new ArrayList<FieldElement>();
        for (Element enclosedElement : classElement.getEnclosedElements()) {
            if (!JavaModelUtils.isRecordComponent(enclosedElement) && enclosedElement instanceof VariableElement variableElement && included.test(variableElement)) {
                fieldElements.add(
                    new JavaFieldElement(
                        JavaClassElement.this,
                        new JavaNativeElement.Variable(variableElement),
                        elementAnnotationMetadataFactory,
                        visitorContext)
                );
            }
        }
        return fieldElements;
    }

    private boolean isKotlinClass(Element element) {
        return element.getAnnotationMirrors().stream().anyMatch(am -> am.getAnnotationType().asElement().toString().equals(KOTLIN_METADATA));
    }

    @Override
    public <T extends io.micronaut.inject.ast.Element> List<T> getEnclosedElements(ElementQuery<T> query) {
        return enclosedElementsQuery.getEnclosedElements(this, query);
    }

    /**
     * This method will produce the elements just like {@link #getEnclosedElements(ElementQuery)}
     * but the elements are constructed as the source ones.
     * {@link io.micronaut.inject.ast.ElementFactory#newSourceMethodElement(ClassElement, Object, ElementAnnotationMetadataFactory)}.
     *
     * @param query The query
     * @param <T> The element type
     * @return The list of elements
     */
    public final <T extends io.micronaut.inject.ast.Element> List<T> getSourceEnclosedElements(ElementQuery<T> query) {
        return sourceEnclosedElementsQuery.getEnclosedElements(this, query);
    }

    /**
     * This method will produce the elements just like {@link #getEnclosedElements(ElementQuery)}
     * but without the methods, the constructors and the fields whose signature mentions a type that cannot be resolved,
     * for which that method postpones the processing to the next round. It is for a class that is compiled already: a
     * type its members mention may not be on the class path, and no later round has it.
     *
     * <p>A query for abstract methods alone leaves out none of those, and postpones for one that cannot be resolved: a
     * class has to implement it, and an interface that has it beside another method is no functional interface.</p>
     *
     * @param query The query
     * @param <T> The element type
     * @return The list of elements
     * @since 5.4.0
     */
    public final <T extends io.micronaut.inject.ast.Element> List<T> getResolvedEnclosedElements(ElementQuery<T> query) {
        if (query.result().isOnlyAbstract()) {
            if (resolvedOrAbstractEnclosedElementsQuery == null) {
                resolvedOrAbstractEnclosedElementsQuery = new JavaEnclosedElementsQuery(false, element -> {
                    boolean resolved = isResolved(element);
                    if (!resolved && element.getModifiers().contains(Modifier.ABSTRACT)) {
                        throw new PostponeToNextRoundException(this, getName() + " " + element + ": " + element.asType());
                    }
                    return resolved;
                });
            }
            return resolvedOrAbstractEnclosedElementsQuery.getEnclosedElements(this, query);
        }
        if (resolvedEnclosedElementsQuery == null) {
            resolvedEnclosedElementsQuery = new JavaEnclosedElementsQuery(false, JavaClassElement::isResolved);
        }
        return resolvedEnclosedElementsQuery.getEnclosedElements(this, query);
    }

    // Whether every type the signature of a member mentions is there
    private static boolean isResolved(Element member) {
        Set<Element> variables = new HashSet<>();
        if (member instanceof ExecutableElement executable) {
            return isResolved(executable.getReturnType(), variables)
                && executable.getParameters().stream().allMatch(parameter -> isResolved(parameter.asType(), variables))
                && executable.getThrownTypes().stream().allMatch(thrown -> isResolved(thrown, variables))
                && executable.getTypeParameters().stream().allMatch(variable -> isResolved(variable.asType(), variables));
        }
        return !(member instanceof VariableElement) || isResolved(member.asType(), variables);
    }

    // The bounds of a type variable may mention the variable again, as T extends Comparable<T>: each is looked at once
    private static boolean isResolved(@Nullable TypeMirror type, Set<Element> variables) {
        if (type == null) {
            return true;
        }
        // the kind is asked first: it is what has the compiler look for the class
        return switch (type.getKind()) {
            case ERROR -> false;
            case ARRAY -> isResolved(((ArrayType) type).getComponentType(), variables);
            // the bounds of the variables of the type are read too, where it is named with a wildcard or without arguments
            case DECLARED -> isResolved(((DeclaredType) type).getEnclosingType(), variables)
                && ((DeclaredType) type).getTypeArguments().stream().allMatch(argument -> isResolved(argument, variables))
                && ((TypeElement) ((DeclaredType) type).asElement()).getTypeParameters().stream().allMatch(variable -> isResolved(variable.asType(), variables));
            case WILDCARD -> isResolved(((WildcardType) type).getExtendsBound(), variables) && isResolved(((WildcardType) type).getSuperBound(), variables);
            case INTERSECTION -> ((IntersectionType) type).getBounds().stream().allMatch(bound -> isResolved(bound, variables));
            case TYPEVAR -> !variables.add(((TypeVariable) type).asElement()) || isResolved(((TypeVariable) type).getUpperBound(), variables);
            default -> true;
        };
    }

    @Override
    public boolean isArray() {
        return arrayDimensions > 0;
    }

    @Override
    public int getArrayDimensions() {
        return arrayDimensions;
    }

    @Override
    public ClassElement withArrayDimensions(int arrayDimensions) {
        if (arrayDimensions == this.arrayDimensions) {
            return this;
        }
        JavaNativeElement.Class nativeType = getNativeType();
        for (int i = this.arrayDimensions; i > arrayDimensions && nativeType.typeMirror() instanceof ArrayType array; i--) {
            nativeType = new JavaNativeElement.Class(nativeType.element(), array.getComponentType(), nativeType.owner());
        }
        return copyArrayTypeAnnotations(new JavaClassElement(nativeType, elementAnnotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, arrayDimensions, false, doc));
    }

    @Override
    public String getSimpleName() {
        if (simpleName == null) {
            simpleName = JavaModelUtils.getClassNameWithoutPackage(classElement);
        }
        return simpleName;
    }

    @Override
    public String getName() {
        if (name == null) {
            name = JavaModelUtils.getClassName(classElement);
        }
        return name;
    }

    @Override
    public String getPackageName() {
        if (packageName == null) {
            packageName = JavaModelUtils.getPackageName(classElement);
        }
        return packageName;
    }

    @Override
    public PackageElement getPackage() {
        PackageElement cached = resolvedPackage;
        if (cached != null) {
            return cached;
        }
        Element enclosingElement = classElement.getEnclosingElement();
        while (enclosingElement != null && enclosingElement.getKind() != ElementKind.PACKAGE) {
            enclosingElement = enclosingElement.getEnclosingElement();
        }
        if (enclosingElement instanceof javax.lang.model.element.PackageElement packageElement) {
            cached = new JavaPackageElement(
                packageElement,
                elementAnnotationMetadataFactory,
                visitorContext
            );
        } else {
            cached = PackageElement.DEFAULT_PACKAGE;
        }
        resolvedPackage = cached;
        return cached;
    }

    @Override
    public boolean isAssignable(String type) {
        if (getName().equals(type)) {
            return true; // Same type
        }
        TypeElement otherElement = visitorContext.getTypeElement(type);
        if (otherElement != null) {
            return isAssignable(otherElement);
        }
        return false;
    }

    @Override
    public boolean isAssignable(ClassElement type) {
        if (equals(type)) {
            return true; // Same type
        }
        if (type.isPrimitive()) {
            return isAssignable(type.getName());
        }
        if (type instanceof JavaClassElement javaClassElement) {
            return isAssignable(javaClassElement.getNativeType().element());
        }
        return isAssignable(type.getName());
    }

    @Override
    public boolean isOptional() {
        // the four optional types are final and isAssignable compares erasures, so matching the
        // erased name is exactly what the default does - without four type lookups per property
        return OPTIONAL_TYPE_NAMES.contains(erasedName());
    }

    @Override
    public Optional<ClassElement> getOptionalValueType() {
        return switch (erasedName()) {
            case "java.util.Optional" -> getFirstTypeArgument().or(() -> visitorContext.getClassElement(Object.class));
            case "java.util.OptionalLong" -> visitorContext.getClassElement(Long.class);
            case "java.util.OptionalDouble" -> visitorContext.getClassElement(Double.class);
            case "java.util.OptionalInt" -> visitorContext.getClassElement(Integer.class);
            default -> Optional.empty();
        };
    }

    /**
     * @return the qualified name of the erasure of this type, which is what {@link #isAssignable(String)} compares
     */
    private String erasedName() {
        return classElement.getQualifiedName().toString();
    }

    private boolean isAssignable(TypeElement otherElement) {
        Types types = visitorContext.getTypes();
        TypeMirror thisType = types.erasure(classElement.asType());
        TypeMirror thatType = types.erasure(otherElement.asType());
        return types.isAssignable(thisType, thatType);
    }

    @Override
    @SuppressWarnings("java:S1119")
    public Optional<MethodElement> getPrimaryConstructor() {
        if (JavaModelUtils.isRecord(classElement)) {
            Optional<MethodElement> staticCreator = findStaticCreator();
            if (staticCreator.isPresent()) {
                return staticCreator;
            }
            if (isInner() && !isStatic()) {
                // only static inner classes can be constructed
                return Optional.empty();
            }
            List<ConstructorElement> constructors = getAccessibleConstructors();
            Optional<ConstructorElement> annotatedConstructor = constructors.stream()
                .filter(c -> c.hasStereotype(AnnotationUtil.INJECT) || c.hasStereotype(Creator.class))
                .findFirst();
            if (annotatedConstructor.isPresent()) {
                return annotatedConstructor.map(c -> c);
            }
            // with records the record constructor is always the last constructor
            List<? extends RecordComponentElement> recordComponents = classElement.getRecordComponents();
            constructorSearch:
            for (ConstructorElement constructor : constructors) {
                ParameterElement[] parameters = constructor.getParameters();
                if (parameters.length == recordComponents.size()) {
                    for (int i = 0; i < parameters.length; i++) {
                        ParameterElement parameter = parameters[i];
                        RecordComponentElement rce = recordComponents.get(i);
                        String parameterTypeString = parameter.getType().getName();
                        TypeMirror recordType = rce.asType();
                        Element element = visitorContext.getTypes().asElement(recordType);
                        String recordTypeString = element == null ? recordType.toString() : element.toString();
                        if (!parameterTypeString.equals(recordTypeString)) {
                            // types don't match, continue searching constructors
                            continue constructorSearch;
                        }
                    }
                    return Optional.of(constructor);
                }
            }
            if (constructors.isEmpty()) {
                // constructor not accessible
                return Optional.empty();
            } else {
                return Optional.of(constructors.get(constructors.size() - 1));
            }
        }
        return ArrayableClassElement.super.getPrimaryConstructor();
    }

    @Override
    public List<MethodElement> getAccessibleStaticCreators() {
        var staticCreators = new ArrayList<>(ArrayableClassElement.super.getAccessibleStaticCreators());
        if (!staticCreators.isEmpty()) {
            return staticCreators;
        }
        // a companion is a nested type of this class, so find it among the members already loaded
        // rather than resolving "<name>$Companion" through the compiler's global type lookup, which
        // for a class that has no companion is a guaranteed miss - and then a second one, because
        // getClassElement retries the name with '$' replaced by '.'
        TypeElement companion = null;
        for (Element enclosed : classElement.getEnclosedElements()) {
            if (enclosed instanceof TypeElement nested && nested.getSimpleName().contentEquals("Companion")) {
                companion = nested;
                break;
            }
        }
        if (companion == null) {
            return List.of();
        }
        return Optional.of((ClassElement) visitorContext.getElementFactory().newClassElement(companion, elementAnnotationMetadataFactory))
            .filter(io.micronaut.inject.ast.Element::isStatic)
            .flatMap(typeElement -> typeElement.getEnclosedElements(ElementQuery.ALL_METHODS
                .annotated(am -> am.hasStereotype(Creator.class))).stream().findFirst()
            )
            .filter(method -> !method.isPrivate() && method.getReturnType().equals(this))
            .stream().toList();
    }

    @Override
    public Optional<ClassElement> getEnclosingType() {
        if (isInner()) {
            Element enclosingElement = this.classElement.getEnclosingElement();
            if (enclosingElement instanceof TypeElement typeElement) {
                return Optional.of(visitorContext.getElementFactory().newClassElement(
                    typeElement,
                    elementAnnotationMetadataFactory
                ));
            }
        }
        return Optional.empty();
    }

    @Override
    public List<ClassElement> getBoundGenericTypes() {
        if (typeArguments == null) {
            Map<String, ClassElement> typeArguments = getTypeArguments();
            if (typeArguments.isEmpty()) {
                return Collections.emptyList();
            }
            return getDeclaredGenericPlaceholders().stream()
                .map(GenericPlaceholderElement::getVariableName)
                .map(typeArguments::get)
                .filter(Objects::nonNull)
                .toList();
        }
        return typeArguments.stream()
            .map(tm -> newClassElement(tm, getTypeArguments()))
            .toList();
    }

    @Override
    public boolean isRawType() {
        if (classElement.getTypeParameters().isEmpty()) {
            return false;
        }
        // Declared without arguments, or copied without any by withTypeArguments
        return typeArguments != null && typeArguments.isEmpty()
            || resolvedTypeArguments != null && resolvedTypeArguments.isEmpty();
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredGenericPlaceholders() {
        return classElement.getTypeParameters().stream()
            // we want the *declared* variables, so we don't pass in our genericsInfo.
            .map(this::newTypeParameterElement)
            .toList();
    }

    @Override
    public ClassElement getRawClassElement() {
        return visitorContext.getElementFactory().newClassElement(classElement, elementAnnotationMetadataFactory)
            .withArrayDimensions(getArrayDimensions());
    }

    @Override
    public ClassElement withTypeArguments(Collection<ClassElement> typeArguments) {
        var boundByName = new LinkedHashMap<String, ClassElement>();
        Iterator<? extends TypeParameterElement> types = classElement.getTypeParameters().iterator();
        Iterator<? extends ClassElement> args = typeArguments.iterator();
        while (types.hasNext() && args.hasNext()) {
            ClassElement next = args.next();
            Object nativeType = next.getNativeType();
            if (nativeType instanceof Class<?> aClass) {
                next = visitorContext.getClassElement(aClass).orElse(next);
            }
            boundByName.put(types.next().getSimpleName().toString(), next);
        }
        return withTypeArguments(boundByName);
    }

    @Override
    public Map<String, ClassElement> getTypeArguments() {
        if (resolvedTypeArguments == null) {
            resolvedTypeArguments = resolveTypeArguments(classElement, typeArguments);
        }
        return resolvedTypeArguments;
    }

    @Override
    public Map<String, Map<String, ClassElement>> getAllTypeArguments() {
        if (resolvedAllTypeArguments == null) {
            resolvedAllTypeArguments = ArrayableClassElement.super.getAllTypeArguments();
        }
        return resolvedAllTypeArguments;
    }

    @Override
    public ClassElement getType() {
        if (theType == null) {
            if (getNativeType().typeMirror() == null) {
                theType = this;
            } else {
                // Strip the type mirror
                // This should eliminate type annotations
                theType = new JavaClassElement(new JavaNativeElement.Class(getNativeType().element()), elementAnnotationMetadataFactory, visitorContext, typeArguments, resolvedTypeArguments, arrayDimensions);
            }
        }
        return theType;
    }

    private final class JavaEnclosedElementsQuery extends EnclosedElementsQuery<TypeElement, Element> {

        private final boolean isSource;
        private final Predicate<Element> included;
        @Nullable
        private List<? extends Element> enclosedElements;

        private JavaEnclosedElementsQuery(boolean isSource, Predicate<Element> included) {
            this.isSource = isSource;
            this.included = included;
        }

        @Override
        protected boolean hasAnnotation(Element element, Class<? extends Annotation> annotation) {
            return element.getAnnotation(annotation) != null;
        }

        @Override
        protected TypeElement getNativeClassType(ClassElement classElement) {
            return ((JavaClassElement) classElement).getNativeType().element();
        }

        @Override
        protected Element getNativeType(io.micronaut.inject.ast.Element element) {
            return Objects.requireNonNull(((AbstractJavaElement) element).getNativeType().element());
        }

        @Override
        protected String getElementName(Element element) {
            return element.getSimpleName().toString();
        }

        @Override
        protected Set<Element> getExcludedNativeElements(ElementQuery.Result<?> result) {
            if (result.isExcludePropertyElements()) {
                var excludeElements = new HashSet<Element>();
                for (PropertyElement excludePropertyElement : this == enclosedElementsQuery || isSource
                    ? getBeanProperties() : getBeanProperties(PropertyElementQuery.of(JavaClassElement.this), this)) {
                    excludePropertyElement.getReadMethod().ifPresent(methodElement -> excludeElements.add(((JavaNativeElement) methodElement.getNativeType()).element()));
                    excludePropertyElement.getWriteMethod().ifPresent(methodElement -> excludeElements.add(((JavaNativeElement) methodElement.getNativeType()).element()));
                    excludePropertyElement.getField().ifPresent(methodElement -> excludeElements.add(((JavaNativeElement) methodElement.getNativeType()).element()));
                }
                return excludeElements;
            }
            return Collections.emptySet();
        }

        @Override
        @Nullable
        protected TypeElement getSuperClass(TypeElement classNode) {
            TypeMirror superclass = classNode.getSuperclass();
            if (superclass instanceof DeclaredType dt) {
                Element element = dt.asElement();
                if (element instanceof TypeElement typeElement) {
                    return typeElement;
                }
            }
            return null;
        }

        @Override
        protected Collection<TypeElement> getInterfaces(TypeElement classNode) {
            List<? extends TypeMirror> interfaces = classNode.getInterfaces();
            var result = new ArrayList<TypeElement>(interfaces.size());
            for (TypeMirror ifaceMirror : interfaces) {
                final Element ifaceEl = visitorContext.getTypes().asElement(ifaceMirror);
                if (ifaceEl instanceof TypeElement element) {
                    result.add(element);
                }
            }
            return result;
        }

        @Override
        protected List<Element> getEnclosedElements(TypeElement classNode, ElementQuery.Result<?> result, boolean includeAbstract) {
            List<? extends Element> ee;
            if (classNode == classElement) {
                ee = getEnclosedElements();
            } else {
                ee = classNode.getEnclosedElements();
            }
            EnumSet<ElementKind> elementKinds = getElementKind(result);
            var list = new ArrayList<Element>(ee.size());
            for (Element element : ee) {
                Set<Modifier> modifiers = element.getModifiers();
                if (elementKinds.contains(element.getKind()) && (includeAbstract || isNonAbstractMethod(modifiers))
                    && included.test(element)) {
                    list.add(element);
                }
            }
            return list;
        }

        private boolean isNonAbstractMethod(Set<Modifier> modifiers) {
            if (modifiers.contains(Modifier.DEFAULT)) {
                return true;
            }
            if (modifiers.contains(Modifier.PRIVATE)) {
                return true;
            }
            return !modifiers.contains(Modifier.ABSTRACT);
        }

        @Override
        protected boolean excludeClass(TypeElement classNode) {
            String qualifiedName = classNode.getQualifiedName().toString();
            return qualifiedName.equals(Object.class.getName())
                || qualifiedName.equals(Record.class.getName())
                || qualifiedName.equals(Enum.class.getName());
        }

        @Override
        protected boolean isAbstractClass(TypeElement classNode) {
            return classNode.getModifiers().contains(Modifier.ABSTRACT);
        }

        @Override
        protected boolean isInterface(TypeElement classNode) {
            return classNode.getKind() == ElementKind.INTERFACE;
        }

        @Override
        protected io.micronaut.inject.ast.Element toAstElement(Element nativeType, Class<?> elementType) {
            final JavaElementFactory elementFactory = visitorContext.getElementFactory();
            return switch (nativeType.getKind()) {
                case METHOD -> {
                    if (isSource) {
                        yield elementFactory.newSourceMethodElement(
                            JavaClassElement.this,
                            (ExecutableElement) nativeType,
                            elementAnnotationMetadataFactory
                        );
                    } else {
                        yield elementFactory.newMethodElement(
                            JavaClassElement.this,
                            (ExecutableElement) nativeType,
                            elementAnnotationMetadataFactory
                        );
                    }
                }
                case FIELD -> elementFactory.newFieldElement(
                    JavaClassElement.this,
                    (VariableElement) nativeType,
                    elementAnnotationMetadataFactory
                );
                case ENUM_CONSTANT -> elementFactory.newEnumConstantElement(
                    JavaClassElement.this,
                    (VariableElement) nativeType,
                    elementAnnotationMetadataFactory
                );
                case CONSTRUCTOR -> elementFactory.newConstructorElement(
                    JavaClassElement.this,
                    (ExecutableElement) nativeType,
                    elementAnnotationMetadataFactory
                );
                case CLASS, ENUM, RECORD, INTERFACE, ANNOTATION_TYPE -> {
                    if (isSource) {
                        yield elementFactory.newSourceClassElement(
                            (TypeElement) nativeType,
                            elementAnnotationMetadataFactory
                        );
                    } else {
                        yield elementFactory.newClassElement(
                            (TypeElement) nativeType,
                            elementAnnotationMetadataFactory
                        );
                    }
                }
                default -> throw new IllegalStateException("Unknown element: " + nativeType);
            };
        }

        private List<? extends Element> getEnclosedElements() {
            if (enclosedElements == null) {
                enclosedElements = classElement.getEnclosedElements();
            }
            return enclosedElements;
        }

        private EnumSet<ElementKind> getElementKind(ElementQuery.Result<?> result) {
            Class<?> elementType = result.getElementType();
            if (elementType == MemberElement.class) {
                return EnumSet.of(ElementKind.FIELD, ElementKind.METHOD);
            } else if (elementType == MethodElement.class) {
                return EnumSet.of(ElementKind.METHOD);
            } else if (elementType == FieldElement.class) {
                if (result.isIncludeEnumConstants()) {
                    return EnumSet.of(ElementKind.FIELD, ElementKind.ENUM_CONSTANT);
                }
                return EnumSet.of(ElementKind.FIELD);
            } else if (elementType == ConstructorElement.class) {
                return EnumSet.of(ElementKind.CONSTRUCTOR);
            } else if (elementType == ClassElement.class) {
                return EnumSet.of(ElementKind.CLASS, ElementKind.ENUM, ElementKind.RECORD, ElementKind.INTERFACE, ElementKind.ANNOTATION_TYPE);
            }
            throw new IllegalArgumentException("Unsupported element type for query: " + elementType);
        }

    }

}
