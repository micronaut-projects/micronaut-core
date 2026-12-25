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
package io.micronaut.typescript.processing;

import io.micronaut.annotation.processing.visitor.ElementProvider;
import io.micronaut.core.annotation.AccessorsStyle;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationMetadataDelegate;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.PackageElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.ast.utils.EnclosedElementsQuery;
import io.micronaut.polyglot.processing.GuestClassElement;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptFieldElement.FieldMember;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A class, interface or enum of a TypeScript source.
 */
@Internal
class TypeScriptClassElement extends AbstractTypeScriptElement implements ArrayableClassElement, GuestClassElement {

    static final String JS_BEAN_HOLDER = "io.micronaut.context.typescript.JsBeanHolder";
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    // what every array is, whatever it holds
    private static final Set<String> ARRAY_SUPERTYPES = Set.of(Object.class.getName(), Cloneable.class.getName(), java.io.Serializable.class.getName());

    private static final Method IMPLICIT_CONSTRUCTOR = new Method("constructor", false, false, List.of(), List.of(), TypeReference.VOID, List.of());

    private final Type type;
    private final @Nullable Map<String, ClassElement> boundTypeArguments;
    private final int arrayDimensions;
    // the annotations of one use of the type, as of the class that may be null inside Promise<Book | null>
    private @Nullable ElementAnnotationMetadata typeUse;
    // the member whose type this is, and the type as the sources declare it
    private @Nullable String usedBy;
    private @Nullable TypeScriptClassElement declared;
    private final Members members = new Members();
    private @Nullable List<TypeScriptGenericPlaceholderElement> placeholders;
    private @Nullable Map<String, ClassElement> typeArguments;
    private @Nullable List<PropertyElement> properties;
    private @Nullable List<ClassElement> javaSupertypes;
    private final Map<String, ElementAnnotationMetadata> inheritedMetadata = new HashMap<>();

    TypeScriptClassElement(TypeScriptProcessingEnvironment environment, Type type, @Nullable Map<String, ClassElement> boundTypeArguments, int arrayDimensions) {
        this(environment, type, boundTypeArguments, arrayDimensions, environment.metadataFactory());
    }

    TypeScriptClassElement(TypeScriptProcessingEnvironment environment, Type type, @Nullable Map<String, ClassElement> boundTypeArguments, int arrayDimensions,
                           ElementAnnotationMetadataFactory metadataFactory) {
        super(environment, metadataFactory);
        this.type = type;
        this.boundTypeArguments = boundTypeArguments;
        this.arrayDimensions = arrayDimensions;
    }

    /**
     * @param environment The types of the compilation
     * @param type A type of the sources
     * @param boundTypeArguments What its type variables stand for, or null for the declaration itself
     * @param arrayDimensions How many times it is an array
     * @return The element of the type: that of an enum says what its constants are
     */
    static TypeScriptClassElement of(TypeScriptProcessingEnvironment environment, Type type, @Nullable Map<String, ClassElement> boundTypeArguments, int arrayDimensions) {
        return of(environment, type, boundTypeArguments, arrayDimensions, environment.metadataFactory());
    }

    private static TypeScriptClassElement of(TypeScriptProcessingEnvironment environment, Type type, @Nullable Map<String, ClassElement> boundTypeArguments,
                                             int arrayDimensions, ElementAnnotationMetadataFactory metadataFactory) {
        return type.isEnum() && arrayDimensions == 0 ? new TypeScriptEnumElement(environment, type, metadataFactory)
            : new TypeScriptClassElement(environment, type, boundTypeArguments, arrayDimensions, metadataFactory);
    }

    /**
     * @param metadataFactory What builds the annotation metadata of the copy: one that only reads keeps what is
     *     added to the copy to the copy
     * @return A copy of the element whose annotation metadata the factory builds
     */
    TypeScriptClassElement withMetadataFactory(ElementAnnotationMetadataFactory metadataFactory) {
        return of(environment, type, boundTypeArguments, arrayDimensions, metadataFactory);
    }

    @Override
    public String getName() {
        return type.qualifiedName();
    }

    @Override
    public String getPackageName() {
        return type.packageName();
    }

    // The package as Java has it, with the annotations of its package-info
    @Override
    public PackageElement getPackage() {
        return environment.java().getClassElement(getName()).map(ClassElement::getPackage).orElseGet(() -> PackageElement.of(getPackageName()));
    }

    @Override
    public Type getNativeType() {
        return type;
    }

    @Override
    public TypeElement element() {
        return environment.stubs().type(type);
    }

    @Override
    public boolean isAbstract() {
        return type.kind() == TypeKind.ABSTRACT_CLASS || isInterface();
    }

    @Override
    public boolean isInterface() {
        // an interface that is data by its shape is a class to Java, which keeps the values
        return type.kind() == TypeKind.INTERFACE && !isData() || environment.isConfigurationInterface(type);
    }

    /**
     * @return Whether a framework implements every method of the class in Java, from an interface it reads by
     *     reflection: an object of it is a Java object, and none of JavaScript
     */
    boolean isImplementedInJava() {
        return arrayDimensions == 0 && environment.isReflectedInterface(type);
    }

    @Override
    public boolean isEnum() {
        return type.isEnum();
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
    public ClassElement withArrayDimensions(int dimensions) {
        return of(environment, type, boundTypeArguments, dimensions);
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredGenericPlaceholders() {
        List<TypeScriptGenericPlaceholderElement> declared = placeholders;
        if (declared == null) {
            declared = new ArrayList<>();
            for (TypeParameter parameter : type.typeParameters()) {
                declared.add(new TypeScriptGenericPlaceholderElement(environment, parameter, this, this::declaredVariables, 0));
            }
            placeholders = declared;
        }
        return declared;
    }

    /**
     * @return The type variables of the class by their names, each a placeholder whatever this use of the class binds it to
     */
    final Map<String, ClassElement> declaredVariables() {
        Map<String, ClassElement> variables = new LinkedHashMap<>();
        for (GenericPlaceholderElement placeholder : getDeclaredGenericPlaceholders()) {
            variables.put(placeholder.getVariableName(), placeholder);
        }
        return variables;
    }

    @Override
    public Map<String, ClassElement> getTypeArguments() {
        Map<String, ClassElement> arguments = typeArguments;
        if (arguments == null) {
            arguments = declaredVariables();
            if (boundTypeArguments != null) {
                for (Map.Entry<String, ClassElement> argument : arguments.entrySet()) {
                    ClassElement bound = boundTypeArguments.get(argument.getKey());
                    if (bound != null) {
                        argument.setValue(bound);
                    }
                }
            }
            typeArguments = arguments;
        }
        return arguments;
    }

    @Override
    public boolean isRawType() {
        // named without type arguments, which the declaration itself is not: it has its own type parameters
        return boundTypeArguments != null && boundTypeArguments.isEmpty() && !type.typeParameters().isEmpty();
    }

    @Override
    public ClassElement withTypeArguments(Map<String, ClassElement> newTypeArguments) {
        return of(environment, type, newTypeArguments, arrayDimensions);
    }

    @Override
    public Optional<ClassElement> getSuperType() {
        TypeReference superclass = type.superclass();
        if (superclass != null && superclass.name().equals(TypeScriptProcessingEnvironment.JS_ERROR) && !isData()) {
            // an error class its module keeps to itself is no exception to Java
            return Optional.empty();
        }
        if (superclass == null || environment.isJavaBaseRefused(getName())) {
            return Optional.empty();
        }
        return Optional.of(environment.supertype(superclass, getTypeArguments()));
    }

    /**
     * @return The Java class this class extends, itself or through the TypeScript classes it extends, or null if it
     *     extends none. JavaScript cannot extend a Java class: the Java type of the class does, and the JavaScript
     *     object is tied to the Java object.
     */
    @Nullable ClassElement javaBase() {
        if (!type.isClass() || isData() || arrayDimensions > 0) {
            return null;
        }
        ClassElement extended = getSuperType().orElse(null);
        return extended instanceof TypeScriptClassElement base ? base.javaBase() : extended;
    }

    /**
     * @return The Java class this class names as the one it extends, or null if it names none
     */
    @Nullable ClassElement directJavaBase() {
        ClassElement extended = type.isClass() && !isData() && arrayDimensions == 0 ? getSuperType().orElse(null) : null;
        return extended instanceof TypeScriptClassElement ? null : extended;
    }

    @Override
    public Collection<ClassElement> getInterfaces() {
        List<ClassElement> interfaces = new ArrayList<>();
        if (holdsJavaScriptObject()) {
            // what the Java type of the class adds, so that the beans written in TypeScript can be asked for as such
            environment.java().getClassElement(JS_BEAN_HOLDER).ifPresent(interfaces::add);
        }
        for (TypeReference reference : type.interfaces()) {
            // a class of the application can be named in an implements clause, where it only contributes its shape
            Type declared = environment.types().get(reference.name());
            if (declared == null || declared.kind() == TypeKind.INTERFACE && !environment.isData(declared) && environment.hasJavaType(declared)) {
                interfaces.add(environment.supertype(reference, getTypeArguments()));
            }
        }
        return interfaces;
    }

    /**
     * @return Whether the objects of this class are data, which Java keeps a copy of
     */
    boolean isData() {
        return environment.isData(type);
    }

    @Override
    public List<PropertyElement> getBeanProperties() {
        return getBeanProperties(PropertyElementQuery.of(this));
    }

    @Override
    public List<PropertyElement> getSyntheticBeanProperties() {
        return getBeanProperties();
    }

    @Override
    public List<PropertyElement> getBeanProperties(PropertyElementQuery query) {
        List<PropertyElement> all = properties;
        if (all == null) {
            all = isData() && arrayDimensions == 0 ? declaredProperties()
                : environment.isConfigurationInterface(type) ? getterProperties() : List.of();
            properties = all;
        }
        if (isData() && arrayDimensions == 0 && !Arrays.equals(query.getWritePrefixes(), new String[] {AccessorsStyle.DEFAULT_WRITE_PREFIX})
            && !hasAnnotation(AccessorsStyle.class)) {
            all = writerProperties(query);
        }
        Set<String> includes = query.getIncludes();
        Set<String> excludes = query.getExcludes();
        if (includes.isEmpty() && excludes.isEmpty()) {
            return all;
        }
        if (all.isEmpty() && !isData() && arrayDimensions == 0 && type.kind() != TypeKind.ENUM) {
            return namedProperties(query);
        }
        List<PropertyElement> selected = new ArrayList<>();
        for (PropertyElement property : all) {
            if ((includes.isEmpty() || includes.contains(property.getName())) && !excludes.contains(property.getName())) {
                selected.add(property);
            }
        }
        return selected;
    }

    // The properties of a class whose objects are no data, by their names: what it has a getter or an accessor for, as
    // an expression reads it. They are found when they are asked for, and not listed: a getter of a bean is a method
    // like any other to what processes the bean.
    private List<PropertyElement> namedProperties(PropertyElementQuery query) {
        List<PropertyElement> named = new ArrayList<>();
        for (String name : query.getIncludes()) {
            if (query.getExcludes().contains(name)) {
                continue;
            }
            Set<String> getters = new HashSet<>();
            for (String prefix : query.getReadPrefixes()) {
                getters.add(NameUtils.getterNameFor(name, prefix));
            }
            getters.add(NameUtils.getterNameFor(name, "is"));
            PropertyElement property = null;
            for (MethodElement method : members.getEnclosedElements(this, ElementQuery.ALL_METHODS.onlyInstance().named(getters::contains))) {
                if (method instanceof TypeScriptMethodElement getter && getter.isPublic() && getter.getParameters().length == 0 && !getter.getReturnType().isVoid()) {
                    property = new TypeScriptAccessorPropertyElement(environment, getter, false, name);
                    break;
                }
            }
            for (ClassElement javaType : property == null ? javaSupertypes() : List.<ClassElement>of()) {
                property = javaType.getBeanProperties(query).stream().filter(inherited -> inherited.getName().equals(name)).findFirst().orElse(null);
                if (property != null) {
                    break;
                }
            }
            if (property != null) {
                named.add(property);
            }
        }
        return named;
    }

    // The properties of a builder, which the methods with one of the prefixes of the query are given the values of
    private List<PropertyElement> writerProperties(PropertyElementQuery query) {
        Map<String, PropertyElement> writers = new LinkedHashMap<>();
        for (MethodElement method : getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            int parameters = method.getParameters().length;
            if (method instanceof TypeScriptMethodElement written && environment.isDataMethod(written.member().owner(), written.member().method())
                && NameUtils.isWriterName(method.getName(), query.getWritePrefixes())
                && (parameters == 1 || parameters == 0 && query.isAllowSetterWithZeroArgs() || parameters > 1 && query.isAllowSetterWithMultipleArgs())) {
                String name = NameUtils.getPropertyNameForSetter(method.getName(), query.getWritePrefixes());
                writers.putIfAbsent(name, new TypeScriptAccessorPropertyElement(environment, written, true, name));
            }
        }
        return List.copyOf(writers.values());
    }

    // The properties of an interface the configuration is bound to: its getters
    private List<PropertyElement> getterProperties() {
        List<PropertyElement> getters = new ArrayList<>();
        String[] styled = stringValues(AccessorsStyle.class, "readPrefixes");
        String[] prefixes = styled.length == 0 ? new String[] {"get", "is"} : styled;
        for (Method method : type.methods()) {
            if (TypeScriptAccessorPropertyElement.isGetter(method, prefixes)) {
                getters.add(new TypeScriptAccessorPropertyElement(environment,
                    new TypeScriptMethodElement(environment, new TypeScriptMethodElement.Member(type, method, false), this, this), false,
                    NameUtils.getPropertyNameForGetter(method.name(), prefixes)));
            }
        }
        return getters;
    }

    // The properties of the class and of the data classes it extends, those of the first class of the chain first. A
    // field a subclass declares again takes the place of the one it hides.
    private List<PropertyElement> declaredProperties() {
        List<Type> chain = new ArrayList<>();
        for (Type current = type; current != null && environment.isData(current) && chain.size() < 64;) {
            chain.add(0, current);
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
        }
        Map<String, PropertyElement> declared = new LinkedHashMap<>();
        for (Type current : chain) {
            TypeScriptClassElement declaring = current.equals(type) ? this : environment.classElement(current);
            for (Field field : current.fields()) {
                if (TypeScriptStubs.isProperty(field)) {
                    declared.put(field.name(), new TypeScriptPropertyElement(environment, new FieldMember(current, field), declaring, this));
                }
            }
            for (Method method : current.methods()) {
                // an accessor that says how JSON names it is a property that is read and not written
                if (method.property() != null && !method.isStatic() && method.parameters().isEmpty()
                    && method.annotations().stream().anyMatch(annotation -> annotation.name().equals(JSON_PROPERTY))) {
                    declared.putIfAbsent(method.property(), new TypeScriptAccessorPropertyElement(environment,
                        new TypeScriptMethodElement(environment, new TypeScriptMethodElement.Member(current, method, false), declaring, this), false, method.property()));
                }
            }
        }
        return List.copyOf(declared.values());
    }

    @Override
    public BeanElementBuilder addAssociatedBean(ClassElement type) {
        return environment.java().addAssociatedBean(this, type);
    }

    /**
     * @return Whether the Java type of this class is the one of its chain that holds the JavaScript objects: a class
     *     that extends no other class of the application
     */
    boolean holdsJavaScriptObject() {
        TypeReference superclass = type.superclass();
        return type.isClass() && !isData() && arrayDimensions == 0 && (superclass == null || !environment.types().containsKey(superclass.name()))
            && !environment.isConfigurationInterface(type);
    }

    @Override
    public boolean isAssignable(String name) {
        if (name.equals(Object.class.getName())) {
            return true;
        }
        if (isArray()) {
            // an array is an Object, a Cloneable and a Serializable, and of no class that a name names
            return ARRAY_SUPERTYPES.contains(name);
        }
        if (name.equals(getName())) {
            return true;
        }
        Optional<ClassElement> superType = getSuperType();
        if (superType.isPresent() && superType.get().isAssignable(name)) {
            return true;
        }
        for (ClassElement implemented : getInterfaces()) {
            if (implemented.isAssignable(name)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        return documented(environment.documentation(getName(), null), parseContent);
    }

    @Override
    public boolean isAssignable(ClassElement other) {
        int dimensions = getArrayDimensions();
        int otherDimensions = other.getArrayDimensions();
        if (otherDimensions == 0) {
            return isAssignable(other.getName());
        }
        if (dimensions < otherDimensions) {
            return false;
        }
        if (dimensions > otherDimensions) {
            // what an array of arrays holds is an array, which is an Object, a Cloneable and a Serializable
            return ARRAY_SUPERTYPES.contains(other.getName());
        }
        // arrays of as many dimensions are assignable as what they hold is
        return withArrayDimensions(0).isAssignable(other.getName());
    }

    @Override
    public <T extends Element> List<T> getEnclosedElements(ElementQuery<T> query) {
        List<T> elements = withJavaMethods(members.getEnclosedElements(this, query), query);
        if (!environment.areAddedMembersHidden()) {
            return elements;
        }
        List<T> written = new ArrayList<>(elements);
        written.removeIf(element -> element instanceof TypeScriptMethodElement method && TypeScriptProcessingEnvironment.isInjectionHook(method.getNativeType()));
        return written;
    }

    /**
     * Adds the methods the class has from the Java class it extends and the Java interfaces it implements, and does
     * not write itself: a method with a body, which runs in Java, and an abstract method, which is left to the
     * framework where the class is abstract. A TypeScript class has one implementation of a name. A method it writes
     * stands for the Java method it overrides and for every abstract Java method of that name. A Java method of the
     * name that has a body and other parameters is still the method Java wrote.
     */
    @SuppressWarnings("unchecked")
    private <T extends Element> List<T> withJavaMethods(List<T> written, ElementQuery<T> query) {
        ElementQuery.Result<T> result = query.result();
        Class<T> elementType = result.getElementType();
        if (result.isOnlyDeclared() || elementType != MethodElement.class && elementType != MemberElement.class && elementType != FieldElement.class
            || !(type.isClass() || isInterface()) || isData() || arrayDimensions > 0) {
            return written;
        }
        List<ClassElement> javaTypes = javaSupertypes();
        if (javaTypes.isEmpty()) {
            return written;
        }
        // asked without the filters of the query: a method the class writes hides a Java one whatever the query selects
        Map<String, Set<String>> overridden = new HashMap<>();
        for (MethodElement method : members.getEnclosedElements(this, ElementQuery.ALL_METHODS.includeHiddenElements().includeOverriddenMethods())) {
            Set<String> signatures = overridden.computeIfAbsent(method.getName(), ignored -> new HashSet<>());
            MethodElement implemented = method instanceof TypeScriptMethodElement own ? own.javaMethod() : null;
            if (implemented != null) {
                signatures.add(signature(implemented));
            }
        }
        List<T> all = new ArrayList<>(written);
        Map<String, MethodElement> inherited = new LinkedHashMap<>();
        for (ClassElement javaType : javaTypes) {
            for (Element member : javaType.getEnclosedElements((ElementQuery<Element>) query)) {
                Set<String> byWritten = member instanceof MethodElement named ? overridden.get(named.getName()) : null;
                if (member instanceof MethodElement method && !method.isStatic() && !method.isPrivate()
                    && (byWritten == null || !method.isAbstract() && !byWritten.contains(signature(method)))) {
                    inherited.merge(signature(method), method, TypeScriptClassElement::moreSpecific);
                } else if (member instanceof MethodElement method && method.isPrivate() && !method.isStatic()
                    && (method.hasAnnotation(AnnotationUtil.INJECT) || method.hasAnnotation(AnnotationUtil.POST_CONSTRUCT) || method.hasAnnotation(AnnotationUtil.PRE_DESTROY))) {
                    // a private method that Micronaut calls is called whatever the class writes: nothing overrides it
                    all.add((T) ownedByThis(method));
                } else if (member instanceof FieldElement field && !field.isStatic() && !javaType.isInterface()) {
                    // a field of the Java class the class extends, which Micronaut injects where it is marked so
                    all.add((T) field);
                }
            }
        }
        inherited.values().forEach(method -> all.add((T) ownedByThis(method)));
        return all;
    }

    /**
     * @param name The name of a method
     * @return The methods of that name the Java types declare that this type extends and implements, each signature
     *     once. A TypeScript method of the name implements or overrides them.
     */
    List<JavaMethod> javaMethods(String name) {
        Map<String, JavaMethod> named = new LinkedHashMap<>();
        for (ClassElement javaType : javaSupertypes()) {
            for (MethodElement method : javaType.getEnclosedElements(ElementQuery.ALL_METHODS.named(name))) {
                if (!method.isStatic() && !method.isPrivate()) {
                    named.merge(signature(method), new JavaMethod(environment, method, typeArguments(javaType, method)),
                        (first, second) -> moreSpecific(first.method(), second.method()) == first.method() ? first : second);
                }
            }
        }
        return new ArrayList<>(named.values());
    }

    // Two Java interfaces may declare one method with different results: what implements both returns the narrower
    private static MethodElement moreSpecific(MethodElement first, MethodElement second) {
        ClassElement result = first.getReturnType();
        ClassElement other = second.getReturnType();
        return !other.getName().equals(result.getName()) && other.isAssignable(result) ? second : first;
    }

    /**
     * @param javaType A Java type with the type arguments a class gives it
     * @param method A method the type declares or inherits
     * @return What the type variables of the type that declares the method stand for, by their names
     */
    static Map<String, ClassElement> typeArguments(ClassElement javaType, MethodElement method) {
        String declaring = method.getDeclaringType().getName();
        return declaring.equals(javaType.getName()) ? javaType.getTypeArguments() : javaType.getTypeArguments(declaring);
    }

    // The Java types the class extends and implements, itself or through the TypeScript types it extends, each once
    private List<ClassElement> javaSupertypes() {
        List<ClassElement> found = javaSupertypes;
        if (found == null) {
            Map<String, ClassElement> collected = new LinkedHashMap<>();
            collectJavaSupertypes(this, collected, new HashSet<>());
            found = List.copyOf(collected.values());
            javaSupertypes = found;
        }
        return found;
    }

    private static void collectJavaSupertypes(TypeScriptClassElement type, Map<String, ClassElement> found, Set<String> visited) {
        if (!visited.add(type.getName())) {
            return;
        }
        ClassElement superType = type.getSuperType().orElse(null);
        if (superType instanceof TypeScriptClassElement extended) {
            collectJavaSupertypes(extended, found, visited);
        } else if (superType != null) {
            // a Java class the class extends, with what that class inherits
            found.putIfAbsent(superType.getName(), superType);
        }
        for (ClassElement implemented : type.getInterfaces()) {
            if (implemented instanceof TypeScriptClassElement declared) {
                collectJavaSupertypes(declared, found, visited);
            } else if (!implemented.getName().equals(JS_BEAN_HOLDER)) {
                // what the Java type of a class adds for itself is implemented by that type
                found.putIfAbsent(implemented.getName(), implemented);
            }
        }
    }

    private static String signature(MethodElement method) {
        StringBuilder signature = new StringBuilder(method.getName()).append('(');
        for (ParameterElement parameter : method.getParameters()) {
            signature.append(parameter.getType().getName()).append(parameter.getType().getArrayDimensions()).append(',');
        }
        return signature.append(')').toString();
    }

    // A Java method cannot be given a TypeScript class as its owner. It is given what the owner would add: the
    // annotations of this class above its own, so that what is put on the class reaches the methods it inherits.
    private MethodElement ownedByThis(MethodElement method) {
        ElementAnnotationMetadata own = inheritedMetadata.computeIfAbsent(method.getDeclaringType().getName() + "#" + signature(method),
            key -> environment.metadataFactory().buildMutable(MutableAnnotationMetadata.of(method.getMethodAnnotationMetadata())));
        // read when it is asked for: the annotations of the class are not known while its Java type is being written
        AnnotationMetadataDelegate ofThisClass = new AnnotationMetadataDelegate() {
            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                return TypeScriptClassElement.this.getAnnotationMetadata();
            }
        };
        return method.withAnnotationMetadata(new AnnotationMetadataHierarchy(ofThisClass, own));
    }

    @Override
    protected TypeScriptClassElement copyThis() {
        return of(environment, type, boundTypeArguments, arrayDimensions, elementAnnotationMetadataFactory);
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (ClassElement) copyWith(annotationMetadata);
    }

    /**
     * The type as it is used in one place, with the annotations of that use, which Java writes on a type argument:
     * the class inside a promise that may give null is nullable there. It stays a type of TypeScript, which the
     * build asks what it is by its class.
     *
     * @param annotations The annotations of the use
     * @return The type of that use
     */
    ClassElement withTypeUse(ElementAnnotationMetadata annotations) {
        TypeScriptClassElement copy = copyThis();
        copy.typeUse = annotations;
        copy.declared = declared == null ? this : declared;
        return copy;
    }

    /**
     * The type as a member has it. What a visitor annotates it with is kept for the member, and is not put on the
     * class.
     *
     * @param member The member
     * @return The type of the member
     */
    TypeScriptClassElement usedBy(String member) {
        TypeScriptClassElement copy = copyThis();
        copy.presetAnnotationMetadata = presetAnnotationMetadata;
        copy.typeUse = typeUse;
        copy.usedBy = member;
        copy.declared = declared == null ? this : declared;
        return copy;
    }

    @Override
    public ClassElement getType() {
        return declared == null ? this : declared;
    }

    private @Nullable ElementAnnotationMetadata typeUse() {
        ElementAnnotationMetadata changed = usedBy == null ? null : environment.typeUse(usedBy);
        return changed == null ? typeUse : changed;
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        AnnotationMetadata own = super.getAnnotationMetadata();
        ElementAnnotationMetadata use = typeUse();
        return use == null ? own : new AnnotationMetadataHierarchy(true, own, use);
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getTypeAnnotationMetadata() {
        ElementAnnotationMetadata use = typeUse();
        return use == null ? ArrayableClassElement.super.getTypeAnnotationMetadata() : use;
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        if (usedBy != null) {
            return environment.writableTypeUse(usedBy, typeUse);
        }
        return typeUse == null ? super.getAnnotationMetadataToWrite() : typeUse;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptClassElement element && element.getName().equals(getName()) && element.arrayDimensions == arrayDimensions;
    }

    @Override
    public int hashCode() {
        return getName().hashCode();
    }

    /**
     * A method of a Java type as a class has it: the element says {@code E} where the class has said what
     * {@code E} is.
     *
     * @param environment The types of the compilation
     * @param method The method
     * @param typeArguments What the type variables of the type that declares the method stand for, by their names
     */
    record JavaMethod(TypeScriptProcessingEnvironment environment, MethodElement method, Map<String, ClassElement> typeArguments) {

        // no name of a type variable, so none of the class has it
        private static final String BOUND = "<bound>";

        /**
         * @return The type the method returns, as the class has it
         */
        ClassElement returned() {
            ClassElement type = bound(method.getGenericReturnType());
            ExecutableElement executable = executable();
            return executable == null ? type : withOwnVariables(executable.getReturnType(), type, 0);
        }

        /**
         * @param index The index of a parameter
         * @return The type of the parameter, as the class has it
         */
        ClassElement parameter(int index) {
            ClassElement type = bound(method.getParameters()[index].getGenericType());
            ExecutableElement executable = executable();
            return executable == null ? type : withOwnVariables(executable.getParameters().get(index).asType(), type, 0);
        }

        /**
         * @param index The index of a parameter
         * @return The type of the parameter as the Java method declares it, or null if its declaration is not known
         */
        @Nullable TypeMirror declaredParameter(int index) {
            ExecutableElement executable = executable();
            return executable == null ? null : executable.getParameters().get(index).asType();
        }

        private @Nullable ExecutableElement executable() {
            return method.getNativeType() instanceof ElementProvider provider && provider.element() instanceof ExecutableElement executable ? executable : null;
        }

        // The element of a type variable of the method, <S extends E>, is what E stands for where that is a class or a
        // type variable of TypeScript, as the variable of Java is bounded by types of Java alone. A signature without the
        // variable overrides nothing, so it is put back wherever the method names it.
        private ClassElement withOwnVariables(TypeMirror declared, ClassElement type, int depth) {
            if (declared instanceof TypeVariable variable) {
                boolean kept = type instanceof GenericPlaceholderElement && !(type instanceof TypeScriptGenericPlaceholderElement);
                return kept || type.isArray() || !(variable.asElement().getEnclosingElement() instanceof ExecutableElement) ? type
                    : new TypeScriptGenericPlaceholderElement(environment, new TypeParameter(variable.asElement().getSimpleName().toString(),
                        new TypeReference(BOUND, List.of(), true, false)), method, () -> Map.of(BOUND, type), 0);
            }
            Map<String, ClassElement> own = type.getTypeArguments();
            if (depth > 8 || !(declared instanceof DeclaredType generic) || generic.getTypeArguments().size() != own.size()) {
                return type;
            }
            Map<String, ClassElement> replaced = new LinkedHashMap<>();
            boolean changed = false;
            int index = 0;
            for (Map.Entry<String, ClassElement> argument : own.entrySet()) {
                ClassElement value = withOwnVariables(generic.getTypeArguments().get(index++), argument.getValue(), depth + 1);
                changed |= value != argument.getValue();
                replaced.put(argument.getKey(), value);
            }
            return changed ? type.withTypeArguments(replaced) : type;
        }

        /**
         * @return The indexes of the parameters whose type has a wildcard that is bounded by a type variable of the
         *     class that declares the method, as in {@code Function<? super K, ? extends V>}, and
         *     {@link TypeScriptMethodElement#RETURN_TYPE} for the return type. There is no element for such a wildcard once
         *     the variable stands for something, so Java is given the type without its arguments.
         */
        Set<Integer> erasedParameters() {
            Set<Integer> erased = new HashSet<>();
            ExecutableElement executable = executable();
            if (!typeArguments.isEmpty() && executable != null) {
                if (boundsWildcard(executable.getReturnType())) {
                    erased.add(TypeScriptMethodElement.RETURN_TYPE);
                }
                for (int i = 0; i < executable.getParameters().size(); i++) {
                    if (boundsWildcard(executable.getParameters().get(i).asType())) {
                        erased.add(i);
                    }
                }
            }
            return erased;
        }

        private static boolean boundsWildcard(TypeMirror type) {
            if (type instanceof ArrayType array) {
                // nor is there one for an array of a type that has the variable, as in List<T>[]
                return !(array.getComponentType() instanceof TypeVariable) && namesClassVariable(array.getComponentType());
            }
            return type instanceof DeclaredType declared && declared.getTypeArguments().stream().anyMatch(argument -> argument instanceof WildcardType wildcard
                ? namesClassVariable(wildcard.getSuperBound()) || namesClassVariable(wildcard.getExtendsBound()) : boundsWildcard(argument));
        }

        private static boolean namesClassVariable(@Nullable TypeMirror type) {
            return switch (type) {
                case TypeVariable variable -> variable.asElement().getEnclosingElement() instanceof TypeElement;
                case ArrayType array -> namesClassVariable(array.getComponentType());
                case WildcardType wildcard -> namesClassVariable(wildcard.getSuperBound()) || namesClassVariable(wildcard.getExtendsBound());
                case DeclaredType declared -> declared.getTypeArguments().stream().anyMatch(JavaMethod::namesClassVariable);
                case null, default -> false;
            };
        }

        /**
         * @param type A type of the signature of the method
         * @return The type with the type variables of the declaring type replaced by what they stand for. A type
         *     variable of the method itself stays one.
         */
        ClassElement bound(ClassElement type) {
            return bound(type, 0);
        }

        private ClassElement bound(ClassElement type, int depth) {
            if (type instanceof TypeScriptGenericPlaceholderElement) {
                // what a type variable of Java stands for already: it has the name of another one only by chance
                return type;
            }
            if (type instanceof GenericPlaceholderElement placeholder) {
                ClassElement argument = typeArguments.get(placeholder.getVariableName());
                if (argument == null || method.getDeclaredTypeVariables().stream().anyMatch(own -> own.getVariableName().equals(placeholder.getVariableName()))) {
                    return type;
                }
                ClassElement replaced = argument;
                for (int i = 0; i < type.getArrayDimensions(); i++) {
                    replaced = replaced.toArray();
                }
                return replaced;
            }
            Map<String, ClassElement> own = type.getTypeArguments();
            if (own.isEmpty() || depth > 8) {
                return type;
            }
            Map<String, ClassElement> replaced = new LinkedHashMap<>();
            boolean changed = false;
            for (Map.Entry<String, ClassElement> argument : own.entrySet()) {
                ClassElement value = bound(argument.getValue(), depth + 1);
                changed |= value != argument.getValue();
                replaced.put(argument.getKey(), value);
            }
            return changed ? type.withTypeArguments(replaced) : type;
        }
    }

    /**
     * The members of the class and of the TypeScript types it extends. What a Java supertype declares is added to
     * what this finds.
     */
    private final class Members extends EnclosedElementsQuery<Type, Object> {

        @Override
        protected Object getNativeType(Element element) {
            return element instanceof TypeScriptFieldElement field ? field.member() : ((TypeScriptMethodElement) element).member();
        }

        @Override
        protected boolean hasAnnotation(Object element, Class<? extends Annotation> annotation) {
            List<TypeScriptModel.Annotation> decorators = element instanceof FieldMember field ? field.field().annotations() : ((Member) element).method().annotations();
            return decorators.stream().anyMatch(decorator -> decorator.name().equals(annotation.getName()));
        }

        @Override
        protected String getElementName(Object element) {
            return element instanceof FieldMember field ? field.field().name() : ((Member) element).method().name();
        }

        @Override
        protected @Nullable Type getSuperClass(Type classNode) {
            TypeReference superclass = classNode.superclass();
            return superclass == null ? null : environment.types().get(superclass.name());
        }

        @Override
        protected Collection<Type> getInterfaces(Type classNode) {
            List<Type> interfaces = new ArrayList<>();
            for (TypeReference reference : classNode.interfaces()) {
                Type declared = environment.types().get(reference.name());
                if (declared != null && declared.kind() == TypeKind.INTERFACE && !environment.isData(declared) && environment.hasJavaType(declared)) {
                    interfaces.add(declared);
                }
            }
            return interfaces;
        }

        @Override
        protected List<Object> getEnclosedElements(Type classNode, ElementQuery.Result<?> result, boolean includeAbstract) {
            List<Object> enclosed = new ArrayList<>();
            Class<?> elementType = result.getElementType();
            // a constructor belongs to the class it creates: a superclass contributes none
            if (elementType == ConstructorElement.class && (classNode.isClass() || environment.isData(classNode)) && classNode.equals(type)
                && !environment.isConfigurationInterface(classNode)) {
                Method constructor = TypeScriptModel.constructor(classNode, environment.types());
                enclosed.add(new Member(classNode, constructor == null ? IMPLICIT_CONSTRUCTOR : constructor, true));
                if (classNode.constructor() != null) {
                    // the constructor of the body comes first, as the one with every parameter: then those of its overloads
                    for (Method other : classNode.otherConstructors()) {
                        enclosed.add(new Member(classNode, other, true));
                    }
                }
            }
            // The Java type of a data class has a field for each property. Any other class keeps its fields in JavaScript,
            // where nothing of Java reaches them, but for the fields Micronaut injects: it sets a field of the Java type,
            // and the JavaScript object of each event loop is assigned the value.
            if (elementType == FieldElement.class || elementType == MemberElement.class) {
                boolean data = environment.isData(classNode);
                if (data || classNode.isClass()) {
                    for (Field field : classNode.fields()) {
                        if (data ? TypeScriptStubs.isProperty(field) : environment.isInjected(field)) {
                            enclosed.add(new FieldMember(classNode, field));
                        }
                    }
                }
            }
            if (environment.isData(classNode)) {
                // And it has the methods Java can declare, which run on a JavaScript object created from the copy,
                // and the method the build adds to a class the configuration is bound to
                if (elementType == MethodElement.class || elementType == MemberElement.class) {
                    for (Method method : classNode.methods()) {
                        if (TypeScriptProcessingEnvironment.isInjectionHook(method)
                            || environment.isDataMethod(classNode, method) && (includeAbstract || !method.isAbstract())) {
                            enclosed.add(new Member(classNode, method, false));
                        }
                    }
                }
                return enclosed;
            }
            if (elementType == MethodElement.class || elementType == MemberElement.class) {
                boolean isInterface = classNode.kind() == TypeKind.INTERFACE;
                for (Method method : classNode.methods()) {
                    // a method of Object is Object's: an interface needs none, and none may declare a final one
                    if (isInterface ? TypeScriptProcessingEnvironment.isObjectMethod(method.name(), method.parameters().size())
                        : TypeScriptProcessingEnvironment.clashesWithObject(method)) {
                        continue;
                    }
                    if (SourceVersion.isKeyword(method.name())) {
                        // no Java type can declare it
                        continue;
                    }
                    if (method.isProtected() && !overridesJavaMethod(classNode, method)) {
                        // what a class keeps to itself and its subclasses is nothing Java calls
                        continue;
                    }
                    if (includeAbstract || !(method.isAbstract() || isInterface)) {
                        enclosed.add(new Member(classNode, method, false));
                    }
                }
            }
            return enclosed;
        }

        // A protected method that overrides one of a Java class is what Java calls where it calls that one
        private boolean overridesJavaMethod(Type classNode, Method method) {
            TypeScriptClassElement declaring = classNode.equals(type) ? TypeScriptClassElement.this : environment.classElement(classNode);
            for (JavaMethod candidate : declaring.javaMethods(method.name())) {
                if (candidate.method().getParameters().length == method.parameters().size()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        protected boolean excludeClass(Type classNode) {
            return false;
        }

        @Override
        protected boolean isAbstractClass(Type classNode) {
            return classNode.kind() == TypeKind.ABSTRACT_CLASS;
        }

        @Override
        protected boolean isInterface(Type classNode) {
            return classNode.kind() == TypeKind.INTERFACE || environment.isConfigurationInterface(classNode);
        }

        @Override
        protected Element toAstElement(Object enclosed, Class<?> elementType) {
            TypeScriptClassElement owner = TypeScriptClassElement.this;
            if (enclosed instanceof FieldMember field) {
                return new TypeScriptFieldElement(environment, field, field.owner().equals(type) ? owner : environment.classElement(field.owner()), owner);
            }
            Member nativeType = (Member) enclosed;
            TypeScriptClassElement declaring = nativeType.owner().equals(type) ? owner : environment.classElement(nativeType.owner());
            if (nativeType.constructor()) {
                return new TypeScriptConstructorElement(environment, nativeType, declaring);
            }
            return new TypeScriptMethodElement(environment, nativeType, declaring, owner);
        }
    }
}
