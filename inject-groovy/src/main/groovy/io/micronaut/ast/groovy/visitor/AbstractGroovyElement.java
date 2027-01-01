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
package io.micronaut.ast.groovy.visitor;

import groovy.lang.groovydoc.Groovydoc;
import groovy.transform.PackageScope;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementModifier;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.inject.ast.annotation.AbstractAnnotationElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import org.codehaus.groovy.ast.AnnotatedNode;
import org.codehaus.groovy.ast.AnnotationNode;
import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.GenericsType;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.SourceUnit;

import java.lang.annotation.ElementType;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Abstract Groovy element.
 *
 * @author Graeme Rocher
 * @author Denis Stepanov
 * @since 1.1
 */
@Internal
public abstract class AbstractGroovyElement extends AbstractAnnotationElement {

    private static final Pattern JAVADOC_PATTERN = Pattern.compile("(/\\s*\\*\\*)|\\s*\\*|(\\s*[*/])");

    protected final SourceUnit sourceUnit;
    protected final CompilationUnit compilationUnit;
    protected final GroovyVisitorContext visitorContext;
    private final GroovyNativeElement nativeElement;

    /**
     * Default constructor.
     *
     * @param visitorContext The groovy visitor context
     * @param nativeElement The native element
     * @param annotationMetadataFactory The annotation metadata factory
     */
    protected AbstractGroovyElement(GroovyVisitorContext visitorContext,
                                    GroovyNativeElement nativeElement,
                                    ElementAnnotationMetadataFactory annotationMetadataFactory) {
        super(annotationMetadataFactory);
        this.visitorContext = visitorContext;
        this.compilationUnit = visitorContext.getCompilationUnit();
        this.nativeElement = nativeElement;
        this.sourceUnit = visitorContext.getSourceUnit();
    }

    /**
     * Constructs this element by invoking the constructor.
     *
     * @return the copy
     */
    @NonNull
    protected abstract AbstractGroovyElement copyConstructor();

    /**
     * Copies additional values after the element was constructed by {@link #copyConstructor()}.
     *
     * @param element the values to be copied to
     */
    protected void copyValues(@NonNull AbstractGroovyElement element) {
        element.presetAnnotationMetadata = presetAnnotationMetadata;
    }

    /**
     * Makes a copy of this element.
     *
     * @return a copy
     */
    @NonNull
    protected final AbstractGroovyElement copy() {
        AbstractGroovyElement element = copyConstructor();
        copyValues(element);
        return element;
    }

    @Override
    public io.micronaut.inject.ast.Element withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        AbstractGroovyElement element = copy();
        element.presetAnnotationMetadata = annotationMetadata;
        return element;
    }

    @Override
    public @NonNull GroovyNativeElement getNativeType() {
        return nativeElement;
    }

    @Override
    public boolean isPackagePrivate() {
        return hasDeclaredAnnotation(PackageScope.class);
    }

    @NonNull
    protected final ClassElement newClassElement(@NonNull ClassNode type,
                                                 @Nullable Map<String, ClassElement> genericsSpec) {
        if (genericsSpec == null) {
            return newClassElement(type);
        }
        return newClassElement(getNativeType(), type, genericsSpec, new HashSet<>(), false, false);
    }

    /**
     * Obtain the class element for the type of a field, method or parameter.
     *
     * @param type The type
     * @param genericsSpec The generics spec or null
     * @param use The field, method or parameter declared with this type, whose declaration
     *            annotations applicable to type uses apply to a type variable type
     * @return The class element
     */
    @NonNull
    protected final ClassElement newClassElement(@NonNull ClassNode type,
                                                 @Nullable Map<String, ClassElement> genericsSpec,
                                                 AnnotatedNode use) {
        return newClassElement(getNativeType(), type, genericsSpec == null ? Collections.emptyMap() : genericsSpec, use);
    }

    /**
     * Obtain the class element for a type with an explicit owner, such as the return type of a method.
     *
     * @param owner The owner of this type use
     * @param type The type
     * @param genericsSpec The generics spec
     * @param use The field, method or parameter declared with this type
     * @return The class element
     */
    @NonNull
    protected final ClassElement newClassElement(@NonNull GroovyNativeElement owner,
                                                 @NonNull ClassNode type,
                                                 @NonNull Map<String, ClassElement> genericsSpec,
                                                 @NonNull AnnotatedNode use) {
        return newClassElement(owner, type, genericsSpec, new HashSet<>(), false, false, false, use);
    }

    @NonNull
    protected final ClassElement newClassElement(GenericsType genericsType) {
        return newClassElement(getNativeType(), getNativeType().annotatedNode(), genericsType, genericsType, Collections.emptyMap(), new HashSet<>(), false);
    }

    @NonNull
    protected final ClassElement newClassElement(ClassNode type) {
        return newClassElement(getNativeType(), type, Collections.emptyMap(), new HashSet<>(), false, false);
    }

    @NonNull
    private ClassElement newClassElement(@Nullable GroovyNativeElement declaredElement,
                                         AnnotatedNode genericsOwner,
                                         GenericsType genericsType,
                                         GenericsType redirectType,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes,
                                         boolean isRawType) {
        return newClassElement(declaredElement, genericsOwner, genericsType, redirectType, parentTypeArguments, visitedTypes, isRawType, null, null);
    }

    @NonNull
    private ClassElement newClassElement(@Nullable GroovyNativeElement declaredElement,
                                         AnnotatedNode genericsOwner,
                                         GenericsType genericsType,
                                         GenericsType redirectType,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes,
                                         boolean isRawType,
                                         @Nullable ClassNode placeholderUse,
                                         @Nullable AnnotatedNode use) {
        if (parentTypeArguments == null) {
            parentTypeArguments = Collections.emptyMap();
        }
        if (genericsType.isWildcard()) {
            return resolveWildcard(declaredElement, genericsOwner, genericsType, redirectType, parentTypeArguments, visitedTypes);
        }
        if (genericsType.isPlaceholder()) {
            return resolvePlaceholder(declaredElement, genericsOwner, genericsType, redirectType, parentTypeArguments, visitedTypes, isRawType, placeholderUse, use);
        }
        return newClassElement(declaredElement, genericsType.getType(), parentTypeArguments, visitedTypes, genericsType.isPlaceholder(), isRawType);
    }

    @NonNull
    private ClassElement newClassElement(@Nullable GroovyNativeElement declaredElement,
                                         ClassNode classNode,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes,
                                         boolean isTypeVariable,
                                         boolean isRawTypeParameter) {
        return newClassElement(declaredElement, classNode, parentTypeArguments, visitedTypes, isTypeVariable, isRawTypeParameter, false);
    }

    @NonNull
    private ClassElement newClassElement(@Nullable GroovyNativeElement declaredElement,
                                         ClassNode classNode,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes,
                                         boolean isTypeVariable,
                                         boolean isRawTypeParameter,
                                         boolean stripTypeArguments) {
        return newClassElement(declaredElement, classNode, parentTypeArguments, visitedTypes, isTypeVariable, isRawTypeParameter, stripTypeArguments, null);
    }

    @NonNull
    private ClassElement newClassElement(@Nullable GroovyNativeElement declaredElement,
                                         ClassNode classNode,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes,
                                         boolean isTypeVariable,
                                         boolean isRawTypeParameter,
                                         boolean stripTypeArguments,
                                         @Nullable AnnotatedNode use) {
        if (parentTypeArguments == null) {
            parentTypeArguments = Collections.emptyMap();
        }
        if (classNode.isArray()) {
            ClassNode componentType = classNode.getComponentType();
            ClassElement component = newClassElement(declaredElement, componentType, parentTypeArguments, visitedTypes, isTypeVariable, isRawTypeParameter, false, use);
            // Keep every dimension separately from the legacy element type metadata, innermost first: those of
            // the component, a resolved T of T[] included, and then that of this dimension
            List<MutableAnnotationMetadataDelegate<AnnotationMetadata>> annotations = new ArrayList<>();
            for (ClassElement dimension = component; dimension.isArray(); dimension = dimension.fromArray()) {
                annotations.add(dimension.getTypeAnnotationMetadata());
            }
            Collections.reverse(annotations);
            annotations.add(elementAnnotationMetadataFactory.buildTypeAnnotations(
                visitorContext.getAnnotationMetadataBuilder().lookupOrBuildForTypeAnnotations(classNode), classNode));
            ClassElement array = component.toArray();
            if (array instanceof GroovyClassElement groovyArray) {
                return groovyArray.withArrayTypeAnnotations(annotations);
            }
            if (array instanceof PrimitiveElement primitiveArray) {
                return primitiveArray.withArrayTypeAnnotations(annotations);
            }
            return array;
        }
        if (classNode.isGenericsPlaceHolder()) {
            GenericsType genericsType;
            GenericsType redirectType;
            GenericsType[] genericsTypes = classNode.getGenericsTypes();
            if (ArrayUtils.isNotEmpty(genericsTypes)) {
                genericsType = genericsTypes[0];
                GenericsType[] redirectTypes = classNode.redirect().getGenericsTypes();
                if (genericsType.getUpperBounds() == null) {
                    // A use read from a class file has no bounds and redirects to its erasure, so bound it by that.
                    // The erasure's first type variable, the R of C extends JavaCommand<R>, would erase it to Object.
                    genericsType = new GenericsType(genericsType.getType(), new ClassNode[] {classNode.redirect()}, null);
                    redirectType = genericsType;
                } else if (ArrayUtils.isNotEmpty(redirectTypes)) {
                    redirectType = redirectTypes[0];
                } else {
                    redirectType = new GenericsType(classNode.redirect());
                }
            } else {
                // Bypass Groovy compiler weirdness
                genericsType = new GenericsType(classNode.redirect());
                redirectType = genericsType;
            }
            // The use carries its own type annotations, the generics type is the declaration
            return newClassElement(declaredElement, getNativeType().annotatedNode(), genericsType, redirectType, parentTypeArguments, visitedTypes, isRawTypeParameter, classNode, use);
        }
        if (ClassHelper.isPrimitiveType(classNode)) {
            PrimitiveElement primitiveElement = PrimitiveElement.valueOf(classNode.getName());
            if (declaredElement instanceof GroovyNativeElement.MethodReturn methodReturn) {
                List<AnnotationNode> annotations = typeAnnotations(classNode, methodReturn.annotatedNode());
                if (annotations.isEmpty() || classNode.equals(ClassHelper.VOID_TYPE)) {
                    // void is not a type use, the annotations are those of the method alone
                    return primitiveElement;
                }
                var nativeElement = new GroovyNativeElement.ClassWithOwner(classNode, methodReturn);
                var annotatedNode = new AnnotatedNode();
                annotatedNode.addAnnotations(annotations);
                return primitiveElement.withTypeAnnotationMetadata(elementAnnotationMetadataFactory.buildTypeAnnotations(
                    visitorContext.getAnnotationMetadataBuilder().lookupOrBuild(nativeElement, annotatedNode), nativeElement));
            }
            if (CollectionUtils.isNotEmpty(classNode.getTypeAnnotations())) {
                // A type annotation on a primitive, such as @A int: an annotated copy of the shared constant
                return primitiveElement.withTypeAnnotationMetadata(
                    elementAnnotationMetadataFactory.buildTypeAnnotations(visitorContext.getAnnotationMetadataBuilder().lookupOrBuildForTypeAnnotations(classNode), classNode)
                );
            }
            return primitiveElement;
        }
        if (classNode.isEnum() || classNode.isAnnotationDefinition()) {
            GroovyNativeElement nativeElement = declaredElement instanceof GroovyNativeElement.MethodReturn
                ? new GroovyNativeElement.ClassWithOwner(classNode, declaredElement)
                : new GroovyNativeElement.Class(classNode);
            return classNode.isEnum()
                ? new GroovyEnumElement(visitorContext, nativeElement, elementAnnotationMetadataFactory)
                : new GroovyAnnotationElement(visitorContext, nativeElement, elementAnnotationMetadataFactory);
        }
        Map<String, ClassElement> newTypeArguments;
        GroovyNativeElement groovyNativeElement;
        if (declaredElement == null) {
            groovyNativeElement = new GroovyNativeElement.Class(classNode);
        } else {
            groovyNativeElement = new GroovyNativeElement.ClassWithOwner(classNode, declaredElement);
        }
        if (stripTypeArguments) {
            newTypeArguments = resolveTypeArgumentsToObject(classNode);
        } else {
            newTypeArguments = resolveClassTypeArguments(groovyNativeElement, classNode, parentTypeArguments, visitedTypes);
        }
        return new GroovyClassElement(visitorContext, groovyNativeElement, elementAnnotationMetadataFactory, newTypeArguments, 0, isTypeVariable);
    }

    /**
     * The type annotations of a type use or a type variable declaration.
     * An annotation of the field, method or parameter declared with this type
     * that is also applicable to type uses applies to the type (JLS 9.7.4).
     *
     * @param type The type use or the type variable declaration
     * @param use The field, method or parameter
     * @return The annotations
     */
    public static List<AnnotationNode> typeAnnotations(ClassNode type, @Nullable AnnotatedNode use) {
        List<AnnotationNode> typeAnnotations = type.getTypeAnnotations();
        if (use == null) {
            return typeAnnotations;
        }
        List<AnnotationNode> annotations = new ArrayList<>(typeAnnotations.size() + 1);
        for (AnnotationNode annotation : use.getAnnotations()) {
            if (GroovyAnnotationElement.getTargets(annotation.getClassNode()).contains(ElementType.TYPE_USE)
                && typeAnnotations.stream().noneMatch(a -> a.getClassNode().equals(annotation.getClassNode()))) {
                annotations.add(annotation);
            }
        }
        annotations.addAll(typeAnnotations);
        return annotations;
    }

    @NonNull
    private ClassElement resolvePlaceholder(GroovyNativeElement owner,
                                            AnnotatedNode genericsOwner,
                                            GenericsType genericsType,
                                            GenericsType redirectType,
                                            Map<String, ClassElement> parentTypeArguments,
                                            Set<Object> visitedTypes,
                                            boolean isRawType,
                                            @Nullable ClassNode placeholderUse,
                                            @Nullable AnnotatedNode use) {
        ClassNode placeholderClassNode = placeholderUse != null ? placeholderUse : genericsType.getType();
        String variableName = genericsType.getName();

        // the variables of a type written raw are its own, whatever the parent binds a variable of the same name to:
        // a Child<V> extends HashMap keeps the V of HashMap raw
        ClassElement resolvedBound = isRawType ? null : parentTypeArguments.get(variableName);
        List<GroovyClassElement> bounds = null;
        Element declaredElement = this;
        GroovyClassElement resolved = null;
        int arrayDimensions = 0;
        if (resolvedBound != null) {
            if (resolvedBound instanceof WildcardElement wildcardElement) {
                if (wildcardElement.isBounded()) {
                    return wildcardElement;
                }
            } else if (resolvedBound instanceof GroovyGenericPlaceholderElement groovyGenericPlaceholderElement) {
                bounds = groovyGenericPlaceholderElement.getBounds();
                declaredElement = groovyGenericPlaceholderElement.getRequiredDeclaringElement();
                resolved = groovyGenericPlaceholderElement.getResolvedInternal();
                arrayDimensions = groovyGenericPlaceholderElement.getArrayDimensions();
                isRawType = groovyGenericPlaceholderElement.isRawType();
            } else if (resolvedBound instanceof GroovyClassElement resolvedClassElement) {
                resolved = resolvedClassElement;
                arrayDimensions = resolved.getArrayDimensions();
                isRawType = resolved.isRawType();
            } else {
                // Most likely primitive array
                return resolvedBound;
            }
        }
        GroovyNativeElement groovyPlaceholderNativeElement = new GroovyNativeElement.Placeholder(placeholderClassNode, owner, variableName, typeAnnotations(placeholderClassNode, use));
        if (bounds == null) {
            List<ClassNode> classNodeBounds = new ArrayList<>();
            addBounds(genericsType, classNodeBounds);
            if (genericsType != redirectType) {
                addBounds(redirectType, classNodeBounds);
            }

            PlaceholderEntry placeholderEntry = new PlaceholderEntry(genericsOwner, variableName);
            boolean alreadyVisitedPlaceholder = visitedTypes.contains(placeholderEntry);
            if (!alreadyVisitedPlaceholder) {
                visitedTypes.add(placeholderEntry);
            }
            boolean finalIsRawType = isRawType;
            bounds = classNodeBounds
                .stream()
                .map(classNode -> {
                    if (alreadyVisitedPlaceholder && classNode.isGenericsPlaceHolder()) {
                        classNode = classNode.redirect();
                    }
                    return classNode;
                })
                .filter(classNode -> !alreadyVisitedPlaceholder || !classNode.isGenericsPlaceHolder())
                .map(classNode -> {
                    // Strip declared type arguments and replace with an Object to prevent recursion
                    boolean stripTypeArguments = alreadyVisitedPlaceholder;

                    return (GroovyClassElement) newClassElement(groovyPlaceholderNativeElement, classNode, parentTypeArguments, visitedTypes, true, finalIsRawType, stripTypeArguments);
                })
                .toList();
            if (!alreadyVisitedPlaceholder) {
                // The variable is visited while its own bounds are resolved, which is what stops at the T within
                // the bounds of T extends Comparable<T>. It is not visited for what is resolved after it, so that
                // the T within the bounds of a sibling V extends List<? extends T> keeps its own bounds
                visitedTypes.remove(placeholderEntry);
            }
            if (bounds.isEmpty()) {
                bounds = Collections.singletonList((GroovyClassElement) getObjectClassElement());
            }
        }
        return new GroovyGenericPlaceholderElement(visitorContext, declaredElement, groovyPlaceholderNativeElement, resolved, bounds, arrayDimensions, isRawType, variableName);
    }

    private static void addBounds(GenericsType genericsType, List<ClassNode> classNodeBounds) {
        if (genericsType.getUpperBounds() != null) {
            for (ClassNode ub : genericsType.getUpperBounds()) {
                if (!classNodeBounds.contains(ub)) {
                    classNodeBounds.add(ub);
                }
            }
        } else {
            ClassNode type = genericsType.getType();
            if (!classNodeBounds.contains(type)) {
                classNodeBounds.add(type);
            }
        }
    }

    @NonNull
    private ClassElement getObjectClassElement() {
        return visitorContext.getClassElement(Object.class)
            .orElseThrow(() -> new IllegalStateException("java.lang.Object element not found"));
    }

    @NonNull
    private ClassElement resolveWildcard(GroovyNativeElement declaredElement,
                                         AnnotatedNode genericsOwner,
                                         GenericsType genericsType,
                                         GenericsType redirectType,
                                         Map<String, ClassElement> parentTypeArguments,
                                         Set<Object> visitedTypes) {
        Stream<ClassNode> lowerBounds = Stream.ofNullable(genericsType.getLowerBound());
        Stream<ClassNode> upperBounds;
        ClassNode[] genericsUpperBounds = genericsType.getUpperBounds();
        if (genericsUpperBounds == null || genericsUpperBounds.length == 0) {
            upperBounds = Stream.empty();
        } else {
            upperBounds = Arrays.stream(genericsUpperBounds);
        }
        List<ClassElement> upperBoundsAsElements = upperBounds
            .map(classNode -> newClassElement(declaredElement, classNode, parentTypeArguments, visitedTypes, true, false))
            .toList();
        List<ClassElement> lowerBoundsAsElements = lowerBounds
            .map(classNode -> newClassElement(declaredElement, classNode, parentTypeArguments, visitedTypes, true, false))
            .toList();
        if (upperBoundsAsElements.isEmpty()) {
            upperBoundsAsElements = Collections.singletonList(getObjectClassElement());
        }
        ClassElement upperType = WildcardElement.findUpperTypeRequired(upperBoundsAsElements, lowerBoundsAsElements);
        if (upperType.getType().getName().equals("java.lang.Object")) {
            // Not bounded wildcard: <?>
            if (redirectType != null && redirectType != genericsType) {
                ClassElement definedTypeBound = newClassElement(declaredElement, genericsOwner, redirectType, redirectType, parentTypeArguments, visitedTypes, false);
                // Use originating parameter to extract the bound defined
                if (definedTypeBound instanceof GroovyGenericPlaceholderElement groovyGenericPlaceholderElement) {
                    upperType = WildcardElement.findUpperTypeRequired(groovyGenericPlaceholderElement.getBounds(), Collections.emptyList());
                }
            }
        }
        if (upperBoundsAsElements.stream().anyMatch(ClassElement::isPrimitive)
            || lowerBoundsAsElements.stream().anyMatch(ClassElement::isPrimitive)) {
            // A primitive array bound, such as ? extends char[], has no Groovy class element to build the wildcard on
            return WildcardElement.of(upperBoundsAsElements, lowerBoundsAsElements);
        }
        GroovyNativeElement wildcardNativeElement = new GroovyNativeElement.ClassWithOwner(genericsType.getType(), declaredElement);
        return new GroovyWildcardElement(
            wildcardNativeElement, upperBoundsAsElements.stream().map(GroovyClassElement.class::cast).toList(), lowerBoundsAsElements.stream().map(GroovyClassElement.class::cast).toList(), elementAnnotationMetadataFactory, (GroovyClassElement) upperType
        );
    }

    @NonNull
    protected final Map<String, ClassElement> resolveMethodTypeArguments(GroovyNativeElement declaredElement,
                                                                         MethodNode methodNode,
                                                                         @Nullable Map<String, ClassElement> parentTypeArguments) {
        if (parentTypeArguments == null) {
            parentTypeArguments = Collections.emptyMap();
        }
        return resolveTypeArguments(declaredElement, methodNode, methodNode.getGenericsTypes(), methodNode.getGenericsTypes(), parentTypeArguments, new HashSet<>());
    }

    @NonNull
    protected final Map<String, ClassElement> resolveClassTypeArguments(GroovyNativeElement declaredElement,
                                                                        ClassNode classNode,
                                                                        @Nullable Map<String, ClassElement> parentTypeArguments,
                                                                        Set<Object> visitedTypes) {
        return resolveTypeArguments(declaredElement, classNode, classNode.getGenericsTypes(), classNode.redirect().getGenericsTypes(), parentTypeArguments, visitedTypes);
    }

    @NonNull
    private Map<String, ClassElement> resolveTypeArguments(GroovyNativeElement declaredElement,
                                                           AnnotatedNode genericsOwner,
                                                           GenericsType[] genericsTypes,
                                                           GenericsType[] redirectTypes,
                                                           @Nullable Map<String, ClassElement> parentTypeArguments,
                                                           Set<Object> visitedTypes) {
        if (redirectTypes == null || redirectTypes.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, ClassElement> resolved = CollectionUtils.newLinkedHashMap(redirectTypes.length);
        if (genericsTypes != null && genericsTypes.length == redirectTypes.length) {
            for (int i = 0; i < genericsTypes.length; i++) {
                GenericsType genericsType = genericsTypes[i];
                GenericsType redirectType = redirectTypes[i];
                ClassElement classElement = newClassElement(declaredElement, genericsOwner, genericsType, redirectType, parentTypeArguments, visitedTypes, false);
                resolved.put(redirectType.getName(), classElement);
            }
        } else {
            boolean isRaw = genericsTypes == null;
            for (GenericsType redirectType : redirectTypes) {
                String variableName = redirectType.getName();
                resolved.put(
                    variableName,
                    newClassElement(declaredElement, genericsOwner, redirectType, redirectType, parentTypeArguments, visitedTypes, isRaw)
                );
            }
        }
        return resolved;
    }

    @NonNull
    protected final Map<String, ClassElement> resolveTypeArgumentsToObject(ClassNode classNode) {
        GenericsType[] redirectTypes = classNode.redirect().getGenericsTypes();
        if (redirectTypes == null || redirectTypes.length == 0) {
            return Collections.emptyMap();
        }
        ClassElement objectClassElement = getObjectClassElement();
        Map<String, ClassElement> resolved = CollectionUtils.newLinkedHashMap(redirectTypes.length);
        for (GenericsType redirectType : redirectTypes) {
            String variableName = redirectType.getName();
            resolved.put(variableName, objectClassElement);
        }
        return resolved;
    }

    @Override
    public Optional<String> getDocumentation(boolean parse) {
        GroovyNativeElement nativeType = getNativeType();
        AnnotatedNode annotatedNode = nativeType.annotatedNode();
        Groovydoc groovydoc = annotatedNode.getGroovydoc();
        if (groovydoc == null || groovydoc.getContent() == null) {
            return Optional.empty();
        }
        if (parse) {
            return Optional.of(JAVADOC_PATTERN.matcher(annotatedNode.getGroovydoc().getContent()).replaceAll(StringUtils.EMPTY_STRING).trim());
        }
        return Optional.of(annotatedNode.getGroovydoc().getContent());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null) {
            return false;
        }
        if (!(o instanceof AbstractGroovyElement that)) {
            return false;
        }
        // Allow to match GroovyClassElement / GroovyGenericPlaceholderElement / GroovyWildcardElement
        return nativeElement.annotatedNode().equals(that.nativeElement.annotatedNode());
    }

    @Override
    public int hashCode() {
        return nativeElement.annotatedNode().hashCode();
    }

    /**
     * Resolve modifiers for a method node.
     *
     * @param methodNode The method node
     * @return The modifiers
     */
    protected Set<ElementModifier> resolveModifiers(MethodNode methodNode) {
        return resolveModifiers(methodNode.getModifiers());
    }

    /**
     * Resolve modifiers for a field node.
     *
     * @param fieldNode The field node
     * @return The modifiers
     */
    protected Set<ElementModifier> resolveModifiers(FieldNode fieldNode) {
        return resolveModifiers(fieldNode.getModifiers());
    }

    /**
     * Resolve modifiers for a class node.
     *
     * @param classNode The class node
     * @return The modifiers
     */
    protected Set<ElementModifier> resolveModifiers(ClassNode classNode) {
        return resolveModifiers(classNode.getModifiers());
    }

    private Set<ElementModifier> resolveModifiers(int mod) {
        Set<ElementModifier> modifiers = new HashSet<>(5);
        if (Modifier.isPrivate(mod)) {
            modifiers.add(ElementModifier.PRIVATE);
        } else if (Modifier.isProtected(mod)) {
            modifiers.add(ElementModifier.PROTECTED);
        } else if (Modifier.isPublic(mod)) {
            modifiers.add(ElementModifier.PUBLIC);
        }
        if (Modifier.isAbstract(mod)) {
            modifiers.add(ElementModifier.ABSTRACT);
        } else if (Modifier.isStatic(mod)) {
            modifiers.add(ElementModifier.STATIC);
        }
        if (Modifier.isFinal(mod)) {
            modifiers.add(ElementModifier.FINAL);
        }
        return modifiers;
    }

    record PlaceholderEntry(AnnotatedNode owner, String placeholderName) {
    }
}
