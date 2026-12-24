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

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.InterfaceDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Builds the Java type that stands for each TypeScript type: the same name, type parameters, supertypes, constructor
 * and methods, read from the elements of the TypeScript source. How a type of a signature is written in Java is
 * decided by {@link JavaSignatures}, which the guest languages share. The types carry none of the annotations the
 * decorators name, so the Java annotation processors pass them by: they are what the Java compiler and the generated
 * classes refer to, while the bean definitions are built from the TypeScript elements. An annotation declared in
 * TypeScript becomes a Java annotation type, with the annotations that make it a stereotype.
 *
 * <p>A class holds no JavaScript object. Its constructor names the module and the class, the application context gives
 * it the event loops as it creates the bean, each loop creates its JavaScript object when it is first called, and
 * each method asks for the method of the same name to be called. What is given and returned is converted there. Static methods only throw for now.</p>
 */
@Internal
final class TypeScriptStubGenerator {

    static final String RUNTIME_PACKAGE = "io.micronaut.context.typescript.";
    static final Set<String> SCALARS = Set.of("java.lang.String", "java.lang.Integer", "java.lang.Long", "java.lang.Double", "java.lang.Float",
        "java.lang.Short", "java.lang.Byte", "java.lang.Boolean", "java.lang.Character", "java.lang.Void", "java.math.BigInteger");
    static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";
    static final String COMPLETABLE_FUTURE = "java.util.concurrent.CompletableFuture";
    static final String PUBLISHER = "org.reactivestreams.Publisher";
    static final ClassTypeDef JS_BEAN = ClassTypeDef.of(RUNTIME_PACKAGE + "JsBean");
    static final ClassTypeDef JS_CONVERSIONS = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConversions");
    static final ClassTypeDef JS_EVENT_LOOP = ClassTypeDef.of(RUNTIME_PACKAGE + "JsEventLoop");
    static final ClassTypeDef JS_RUNTIME = ClassTypeDef.of(RUNTIME_PACKAGE + "JsRuntime");
    static final ClassTypeDef VALUE = ClassTypeDef.of("org.graalvm.polyglot.Value");
    static final ClassTypeDef CONVERTER = ClassTypeDef.of("io.micronaut.context.polyglot.PolyglotValueConverter");
    static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    static final TypeDef.Array OBJECT_ARRAY = TypeDef.OBJECT.array();
    static final ClassTypeDef MARKER = ClassTypeDef.of(RUNTIME_PACKAGE + "JsConstruction");
    // the names the Python generator gives the same two conversions
    static final String FROM_POLYGLOT_VALUE = GuestConversions.FROM_POLYGLOT_VALUE;
    static final String ADOPT = "micronautAdopt";
    static final String BEAN = "micronautJsBean";
    static final Set<String> CONTAINERS = Set.of("java.util.List", "java.util.Collection", "java.util.Set", "java.util.Map", "java.util.Optional",
        "java.lang.Iterable");

    private final TypeScriptProcessingEnvironment environment;
    private final TypeScriptAnnotationStubs annotations;
    private final TypeScriptClassStubs classStubs;
    private final TypeScriptDataStubs dataStubs;
    private final TypeScriptMappingStubs mappingStubs;
    // the Java types TypeScript is given a view of, with what they extend and implement, by binary name
    private final Set<String> viewedTypes = new TreeSet<>();
    // the type each definition was written for, by the name of the definition, and what each type is given a view of
    private final Map<String, String> owners = new LinkedHashMap<>();
    private final Map<String, Set<String>> viewedBy = new LinkedHashMap<>();
    private @Nullable String generating;

    TypeScriptStubGenerator(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
        this.annotations = new TypeScriptAnnotationStubs(environment);
        TypeScriptStubConversions conversions = new TypeScriptStubConversions(this::isHandedOver);
        this.mappingStubs = new TypeScriptMappingStubs(environment, this::isHandedOver);
        this.dataStubs = new TypeScriptDataStubs(environment, annotations, conversions);
        this.classStubs = new TypeScriptClassStubs(environment, annotations, conversions, mappingStubs, this::isHandedOver, this::viewed);
    }

    /**
     * @return The Java types TypeScript is given a view of, once the definitions are generated: an object the
     *     class is injected with whose methods block, or are given or return what TypeScript has an object of
     */
    Set<String> viewedTypes() {
        return viewedTypes;
    }

    /**
     * @return The qualified name of the TypeScript type each definition was written for, by the name of the
     *     definition, once the definitions are generated
     */
    Map<String, String> owners() {
        return owners;
    }

    /**
     * @return The Java types each TypeScript type is given a view of, by the qualified name of the type
     */
    Map<String, Set<String>> viewedBy() {
        return viewedBy;
    }

    /**
     * @return The definition of the Java type of every TypeScript type and annotation
     */
    List<ObjectDef> generate() {
        List<ObjectDef> definitions = new ArrayList<>();
        for (Type type : environment.types().values()) {
            if (!environment.isWritten(type)) {
                // it has no Java type, or the sources compiled before have written it
                continue;
            }
            int first = definitions.size();
            generating = type.qualifiedName();
            generate(type, definitions);
            generating = null;
            for (ObjectDef definition : definitions.subList(first, definitions.size())) {
                owners.put(definition.getName(), type.qualifiedName());
            }
        }
        return definitions;
    }

    // Whether a type only holds other values: a collection, a map, an optional or an array. JavaScript is given it
    // as it is, or as a copy that holds the objects JavaScript has for what it holds, and never as a view whose
    // methods are called in Java: a list is an array to TypeScript.
    static boolean isContainer(ClassElement type) {
        return type.isArray() || CONTAINERS.contains(type.getName());
    }

    /**
     * @param environment The types of the compilation
     * @param element A class whose objects are data
     * @return The names of the fields the class keeps to itself that the Java copy of an object keeps all the same
     */
    static Set<String> keptFields(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        return TypeScriptDataStubs.keptFields(environment, element);
    }

    /**
     * The fields a class whose objects are data declares that the Java copy of an object does not keep, though the
     * class may change them: a field with a private name, which nothing outside the class reads, and a field that
     * holds what cannot be copied. A field declared {@code readonly} is left out, since the class sets it itself
     * each time an object is created.
     *
     * @param environment The types of the compilation
     * @param element A class whose objects are data
     * @return The names of the fields, each with why the copy does not keep it
     */
    static Map<String, String> lostFields(TypeScriptProcessingEnvironment environment, TypeScriptClassElement element) {
        return TypeScriptDataStubs.lostFields(environment, element);
    }

    // The type a type variable stands for where the use of the type that declares it says which, as the variable of
    // Iterator does in the type that Iterable<Hit<Book>>.iterator() returns. A variable that is free stays one.
    static ClassElement bound(ClassElement type) {
        ClassElement bound = type;
        for (int i = 0; i < 8 && bound instanceof GenericPlaceholderElement placeholder; i++) {
            ClassElement resolved = placeholder.getResolved().orElse(null);
            if (resolved == null) {
                break;
            }
            bound = resolved;
        }
        return bound;
    }

    // Whether a value of the type is, or holds, what JavaScript has an object of its own for: data, which is copied,
    // and an object of a class or an interface of the application, which stands for a JavaScript object
    static boolean mentionsData(ClassElement type, int depth) {
        if (type instanceof TypeScriptClassElement declared) {
            // a constant of an enum is the value of the member there, so what holds one is copied as well
            return declared.isData() || depth > 0;
        }
        if (depth > 8 || type instanceof GenericPlaceholderElement || type.isPrimitive()) {
            return false;
        }
        for (ClassElement argument : type.getTypeArguments().values()) {
            if (mentionsData(argument, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The methods of a Java type that are given data or return it, with the type arguments the type is named with:
     * a parameter or a result that is an object of a data class, or holds one.
     *
     * @param type A Java class element
     * @return The public instance methods that mention data
     */
    static List<MethodElement> dataMethods(ClassElement type) {
        if (type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray()) {
            return List.of();
        }
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (!method.isPublic()) {
                continue;
            }
            boolean data = mentionsData(bound(method.getGenericReturnType()), 0);
            for (ParameterElement parameter : method.getParameters()) {
                data |= mentionsData(parameter.getGenericType(), 0);
            }
            if (data) {
                methods.add(method);
            }
        }
        return methods;
    }

    static List<MethodElement> declaredMethods(TypeScriptClassElement element) {
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            // a name Java reserves cannot be declared; such a method is reached through the TypeScript object only
            if (!SourceVersion.isKeyword(method.getName())) {
                methods.add(method);
            }
        }
        return methods;
    }

    private void viewed(Collection<String> types) {
        viewedTypes.addAll(types);
        if (generating != null) {
            viewedBy.computeIfAbsent(generating, ignored -> new TreeSet<>()).addAll(types);
        }
    }

    private void generate(Type type, List<ObjectDef> definitions) {
        if (type.isAnnotation()) {
            definitions.add(annotations.annotationType(type));
            return;
        }
        TypeScriptClassElement element = environment.classElement(type);
        if (type.isEnum()) {
            definitions.add(TypeScriptEnumStubs.enumType(type, environment));
            definitions.add(TypeScriptMappingStubs.enumMappingType(type));
            definitions.add(TypeScriptEnumStubs.converterType(type));
            return;
        }
        // An interface that is data by its shape is written as a data class is. An abstract class the configuration
        // is bound to, whose methods the framework provides, is written as an interface is.
        if (environment.isData(type)) {
            definitions.add(dataStubs.dataType(element));
        } else if (type.kind() == TypeKind.INTERFACE || environment.isConfigurationInterface(type)) {
            definitions.add(interfaceType(element));
        } else {
            definitions.add(classStubs.classType(element));
        }
        if (environment.isData(type)) {
            definitions.add(mappingStubs.mappingType(element));
        } else if (isHandedOver(element) && type.exportName() != null && !type.packageName().isEmpty() && !TypeScriptTestFiles.isConfiguration(type, environment)) {
            definitions.add(mappingStubs.objectMappingType(element));
        }
    }

    private InterfaceDef interfaceType(TypeScriptClassElement element) {
        InterfaceDef.InterfaceDefBuilder builder = InterfaceDef.builder(element.getName()).addModifiers(Modifier.PUBLIC);
        for (GenericPlaceholderElement placeholder : element.getDeclaredGenericPlaceholders()) {
            builder.addTypeVariable(TypeScriptStubCalls.typeVariable(placeholder));
        }
        for (ClassElement extended : element.getInterfaces()) {
            builder.addSuperinterface(JavaSignatures.parameterizedType(extended));
        }
        // What a framework reads by reflection has the annotations of the source (@AllowsReflection). Its bean
        // definition is the one written for the TypeScript class, so the Java processor leaves this type alone.
        boolean reflected = environment.isReflectedInterface(element.getNativeType());
        if (reflected) {
            builder.addAnnotation(AnnotationDef.builder(ClassTypeDef.of(TypeScriptAnnotationStubs.VETOED)).build());
            annotations.reflected(element.getNativeType().annotations(), ElementType.TYPE).forEach(builder::addAnnotation);
        }
        for (MethodElement method : declaredMethods(element)) {
            if (!method.isStatic() || reflected) {
                MethodDef.MethodDefBuilder signature = TypeScriptStubCalls.signature(method, reflected, annotations, Modifier.PUBLIC, method.isStatic() ? Modifier.STATIC : Modifier.ABSTRACT);
                if (reflected && method.getNativeType() instanceof Method declared) {
                    annotations.reflected(declared.annotations(), ElementType.METHOD).forEach(signature::addAnnotation);
                }
                builder.addMethod(method.isStatic() ? classStubs.staticMethod(element, method, signature) : signature.build());
            }
        }
        return builder.build();
    }

    /**
     * Whether an object of a class that JavaScript created reaches Java as an object of the generated type that
     * stands for it: a class that is not data, which would be copied. A test is created by JUnit alone. An object of
     * a class that extends a Java class has its Java object from the moment it is created, by whoever creates it.
     */
    private boolean isHandedOver(ClassElement type) {
        // an interface the configuration is bound to is implemented by the framework, and no JavaScript object of it exists
        return type instanceof TypeScriptClassElement declared && type.getArrayDimensions() == 0 && declared.getNativeType().isClass() && !declared.isData()
            && !environment.isTest(declared.getNativeType()) && !environment.isConfigurationInterface(declared.getNativeType());
    }
}
