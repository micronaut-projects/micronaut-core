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
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * The Java types that stand for the TypeScript types in the compilation. A TypeScript class is a Java class of the
 * same shape that carries no annotation, so that the Java compiler can refer to it, write classes that originate from
 * it and relate it to the Java types it extends; what the decorators say is kept here, by the Java element of the
 * class, method or parameter they were written on.
 */
@Internal
final class TypeScriptStubs {

    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String SCHEMA = "io.swagger.v3.oas.annotations.media.Schema";

    private final Elements elements;
    private final Map<String, Type> types;
    private final Predicate<Type> data;
    private final Predicate<Field> injected;
    private final Predicate<Annotation> injection;
    private final Predicate<Type> configuration;
    private final BiPredicate<Type, Method> dataMethod;
    private final Predicate<Type> hasJavaType;
    private final Map<Element, List<Annotation>> decorators = new HashMap<>();
    private final Set<Element> nullable = new HashSet<>();
    // the Java constructor of each constructor of TypeScript, by the name of the class
    private final Map<String, Map<Method, ExecutableElement>> constructors = new HashMap<>();

    private boolean indexed;

    TypeScriptStubs(Elements elements, Map<String, Type> types, Predicate<Type> data, Predicate<Field> injected, Predicate<Annotation> injection,
                    Predicate<Type> configuration, BiPredicate<Type, Method> dataMethod, Predicate<Type> hasJavaType) {
        this.dataMethod = dataMethod;
        this.hasJavaType = hasJavaType;
        this.injection = injection;
        this.configuration = configuration;
        this.elements = elements;
        this.types = types;
        this.data = data;
        this.injected = injected;
    }

    // The Java types are written in the first round of the compilation and exist from the second one on
    private void index() {
        if (!indexed) {
            indexed = true;
            for (Type type : types.values()) {
                if (hasJavaType.test(type)) {
                    index(type);
                }
            }
        }
    }

    private void index(Type type) {
        TypeElement stub = type(type);
        if (type.isAnnotation()) {
            // an annotation is read from its Java type, which carries the annotations of the declaration
            return;
        }
        decorators.put(stub, type.annotations());
        if (stub.getKind() == javax.lang.model.element.ElementKind.ENUM && elements.getTypeElement(JSON_PROPERTY) != null) {
            // An enum, or a union of constants that has a name. What a member is outside the application is its
            // value, "kg" for KILOGRAM, which the Java enum answers from a method when it is written as JSON. A
            // visitor that describes the application to its callers, as the one of OpenAPI, cannot call a method:
            // it reads the value of each constant from this annotation, as it does for a Java enum.
            for (Element constant : stub.getEnclosedElements()) {
                if (constant.getKind() == javax.lang.model.element.ElementKind.ENUM_CONSTANT) {
                    Object value = TypeScriptEnumStubs.value(type, constant.getSimpleName().toString());
                    decorators.put(constant, List.of(new Annotation(JSON_PROPERTY, Map.of("value", String.valueOf(value)))));
                }
            }
        }
        // a class written as an interface, as one the configuration is bound to, has no constructor
        if ((type.isClass() || data.test(type)) && stub.getKind() != javax.lang.model.element.ElementKind.INTERFACE) {
            Method constructor = TypeScriptModel.constructor(type, types);
            List<Parameter> parameters = constructor == null ? List.of() : constructor.parameters();
            // each declaration of TypeScript has a Java constructor of its own, overloads of as many parameters too
            Set<ExecutableElement> claimed = new HashSet<>();
            ExecutableElement primary = constructor(type, parameters, claimed);
            primary = primary != null ? primary : constructor(type);
            Map<Method, ExecutableElement> ofType = constructors.computeIfAbsent(type.qualifiedName(), ignored -> new HashMap<>());
            if (constructor != null) {
                ofType.put(constructor, primary);
            }
            index(primary, parameters, constructor == null ? List.of() : constructor.annotations());
            if (type.constructor() != null) {
                for (Method other : type.otherConstructors()) {
                    // an overload that Java has no other constructor for, as one with the parameters of the body, has
                    // the decorators of the constructor that stands for both
                    ExecutableElement overload = constructor(type, other.parameters(), claimed);
                    if (overload != null) {
                        ofType.putIfAbsent(other, overload);
                        index(overload, other.parameters(), other.annotations());
                    }
                }
            }
        }
        if (data.test(type)) {
            // the object is data: its Java type has the properties, and the methods Java can declare
            for (Field field : type.fields()) {
                if (isProperty(field)) {
                    VariableElement variable = field(type, field);
                    // A decorator of a constructor parameter that declares a property is one of the property too,
                    // as one that names it in JSON is. In a class the configuration is bound to, which is a bean,
                    // one that says how the parameter is injected is not: the constructor is given the value, and
                    // Micronaut would take the field for one it has to inject as well.
                    decorators.put(variable, described(type, field, field.parameter() && configuration.test(type)
                        ? field.annotations().stream().filter(injection.negate()).toList() : field.annotations()));
                    if (field.type().nullable()) {
                        nullable.add(variable);
                    }
                }
            }
            for (Method method : type.methods()) {
                // the method the build adds to a class the configuration is bound to
                ExecutableElement hook = TypeScriptProcessingEnvironment.isInjectionHook(method) ? method(type, method) : null;
                if (hook != null) {
                    decorators.put(hook, method.annotations());
                }
                ExecutableElement executable = dataMethod.test(type, method) ? method(type, method) : null;
                if (executable != null) {
                    index(executable, method.parameters(), method.annotations());
                    if (method.returnType().nullable()) {
                        nullable.add(executable);
                    }
                }
            }
            return;
        }
        if (type.isClass()) {
            // a class with methods keeps its fields in JavaScript, but for those Micronaut injects
            for (Field field : type.fields()) {
                if (injected.test(field)) {
                    VariableElement variable = field(type, field);
                    decorators.put(variable, field.annotations());
                    if (field.type().nullable()) {
                        nullable.add(variable);
                    }
                }
            }
        }
        for (Method method : type.methods()) {
            ExecutableElement executable = method(type, method);
            if (executable != null) {
                index(executable, method.parameters(), method.annotations());
                if (method.returnType().nullable()) {
                    nullable.add(executable);
                }
            }
        }
    }

    // A property that starts as a value may be left out by who sends the object: the constructor is given nothing for
    // it, and the default applies. The type says none of that, since the property is never without a value. A
    // visitor that describes the application to its callers, as the one of OpenAPI, reads it from this annotation,
    // as it would for a Java class: the property is not required, and its default is the literal where it is one.
    // Where the source describes a property itself, the annotation says what the type does: a property that cannot
    // be null is required, which the visitor would otherwise take from an annotation Java has for it.
    private List<Annotation> described(Type type, Field field, List<Annotation> annotations) {
        if (elements.getTypeElement(SCHEMA) == null) {
            return annotations;
        }
        Object literal = type.memberDefaults().get(field.name());
        boolean known = literal instanceof String || literal instanceof Number || literal instanceof Boolean;
        Method constructor = type.constructor();
        boolean defaulted = known || field.parameter() && constructor != null
            && constructor.parameters().stream().anyMatch(parameter -> parameter.defaulted() && parameter.name().equals(field.name()));
        Annotation written = annotations.stream().filter(annotation -> annotation.name().equals(SCHEMA)).findFirst().orElse(null);
        if (!defaulted && (written == null || field.type().nullable())) {
            return annotations;
        }
        Map<String, Object> members = new LinkedHashMap<>();
        if (written == null || !written.members().containsKey("required")) {
            members.put("requiredMode", defaulted ? "NOT_REQUIRED" : "REQUIRED");
        }
        if (known) {
            members.put("defaultValue", literal instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue()) && !Double.isInfinite(number.doubleValue())
                ? String.valueOf(number.longValue()) : String.valueOf(literal));
        }
        List<Annotation> all = new ArrayList<>();
        for (Annotation annotation : annotations) {
            if (annotation.name().equals(SCHEMA)) {
                // what the source says of the property itself stands
                members.putAll(annotation.members());
            } else {
                all.add(annotation);
            }
        }
        all.add(new Annotation(SCHEMA, members));
        return all;
    }

    // What a visitor that describes the application needs of a parameter that a schema checks. Java declares it as an
    // Object, since the schema is handed the value as it arrived: the type of what a caller sends is named by the
    // annotation of the check, and is said as the schema of the parameter where the source says none.
    private List<Annotation> checked(List<Annotation> annotations) {
        Annotation check = annotations.stream().filter(annotation -> annotation.name().equals(io.micronaut.typescript.compiler.TypeScriptModel.CHECKED)).findFirst().orElse(null);
        Object input = check == null ? null : check.members().get("input");
        if (input == null || elements.getTypeElement(SCHEMA) == null || annotations.stream().anyMatch(annotation -> annotation.name().equals(SCHEMA))) {
            return annotations;
        }
        List<Annotation> all = new ArrayList<>(annotations);
        all.add(new Annotation(SCHEMA, Map.of("implementation", input)));
        return all;
    }

    private void index(ExecutableElement executable, List<Parameter> parameters, List<Annotation> annotations) {
        decorators.put(executable, annotations);
        List<? extends VariableElement> variables = executable.getParameters();
        // a constructor of another number of parameters, as the one of a test that takes the run time as well, has
        // the decorators of those it has
        for (int i = 0; i < parameters.size() && i < variables.size(); i++) {
            Parameter parameter = parameters.get(i);
            decorators.put(variables.get(i), checked(parameter.annotations()));
            if (parameter.type().nullable()) {
                nullable.add(variables.get(i));
            }
        }
    }

    /**
     * @param element A Java element
     * @return The decorators written on the TypeScript declaration the element stands for, or null if the element
     *     stands for none
     */
    @Nullable List<Annotation> decorators(Element element) {
        index();
        return decorators.get(element);
    }

    /**
     * @return The decorators of the TypeScript declarations, by the Java elements that stand for those
     */
    Map<Element, List<Annotation>> decorators() {
        index();
        return decorators;
    }

    /**
     * @param element A Java element
     * @return Whether the TypeScript declaration the element stands for has a type that includes null
     */
    boolean isNullable(Element element) {
        index();
        return nullable.contains(element);
    }

    TypeElement type(Type type) {
        TypeElement element = elements.getTypeElement(type.qualifiedName());
        if (element == null) {
            throw new IllegalStateException("The Java type of the TypeScript type " + type.qualifiedName() + " is not part of the compilation");
        }
        return element;
    }

    /**
     * @param type A class of the sources
     * @param declared One of its constructors, as TypeScript declares it
     * @return The Java constructor that stands for it: an overload that Java has no constructor of its own for is
     *     the one of the same parameters
     */
    ExecutableElement constructor(Type type, Method declared) {
        index();
        ExecutableElement indexed = constructors.getOrDefault(type.qualifiedName(), Map.of()).get(declared);
        if (indexed != null) {
            return indexed;
        }
        ExecutableElement same = constructor(type, declared.parameters(), new HashSet<>());
        return same != null ? same : constructor(type);
    }

    // The public constructor that stands for a constructor of TypeScript: one of that number of parameters that no
    // other declaration has, the one whose parameters have the names first, or none. The Java constructors are
    // written in the order TypeScript declares them.
    private @Nullable ExecutableElement constructor(Type type, List<Parameter> parameters, Set<ExecutableElement> claimed) {
        List<String> names = parameters.stream().map(Parameter::name).toList();
        ExecutableElement found = null;
        for (ExecutableElement constructor : ElementFilter.constructorsIn(type(type).getEnclosedElements())) {
            if (!constructor.getModifiers().contains(Modifier.PUBLIC) || constructor.getParameters().size() != parameters.size() || claimed.contains(constructor)) {
                continue;
            }
            if (constructor.getParameters().stream().map(parameter -> parameter.getSimpleName().toString()).toList().equals(names)) {
                found = constructor;
                break;
            }
            found = found == null ? constructor : found;
        }
        if (found != null) {
            claimed.add(found);
        }
        return found;
    }

    ExecutableElement constructor(Type type) {
        for (ExecutableElement constructor : ElementFilter.constructorsIn(type(type).getEnclosedElements())) {
            if (constructor.getModifiers().contains(Modifier.PUBLIC)) {
                return constructor;
            }
        }
        throw new IllegalStateException("The Java type of the TypeScript class " + type.qualifiedName() + " has no public constructor");
    }

    /**
     * @param field A field of a class
     * @return Whether it is a property of the objects of the class: neither private nor static
     */
    static boolean isProperty(Field field) {
        return field.isPublic() && !field.isStatic();
    }

    /**
     * @param field A field
     * @return The name of the Java field that keeps its value
     */
    static String javaFieldName(Field field) {
        return javaName(field.name());
    }

    /**
     * A property may have any name in TypeScript, as in {@code "event-type": string}, and a variable one that is a word of
     * Java. The dollar sign, which Java has too, is left out with the characters Java does not have: the generator of the
     * sources reads it in the name of a variable as the start of a placeholder. So are those Java allows in a name and
     * then ignores, as the zero width non-joiner is.
     *
     * <p>Two names are never the same in Java, or a method with a parameter of each would not compile: an underscore that
     * starts what reads as such a code is written as its code itself, and a name that is a word of Java but for the
     * underscores it ends with has one more of them, as the word has.</p>
     *
     * @param name The name of a property or a parameter
     * @return The name of the Java field or parameter that stands for it, with the code of each character it cannot have:
     *     {@code _x2d_} for a hyphen
     */
    static String javaName(String name) {
        int[] characters = name.codePoints().toArray();
        if (characters.length == 0) {
            return "_x_";
        }
        StringBuilder java = new StringBuilder(name.length() + 1);
        for (int i = 0; i < characters.length; i++) {
            if (isWritten(characters[i], i == 0) && (characters[i] != '_' || !isCode(characters, i + 1))) {
                java.appendCodePoint(characters[i]);
            } else {
                java.append("_x").append(Integer.toHexString(characters[i])).append('_');
            }
        }
        int end = java.length();
        while (end > 0 && java.charAt(end - 1) == '_') {
            end--;
        }
        return end == 0 || SourceVersion.isKeyword(java.substring(0, end)) ? java.append('_').toString() : java.toString();
    }

    // Whether a character is written into the name of a Java field or parameter as it is
    private static boolean isWritten(int character, boolean first) {
        return character != '$' && !Character.isIdentifierIgnorable(character)
            && (first ? Character.isJavaIdentifierStart(character) : Character.isJavaIdentifierPart(character));
    }

    // Whether what follows an underscore in a name would read, with it, as the code of a character
    private static boolean isCode(int[] characters, int start) {
        if (start == characters.length || characters[start] != 'x') {
            return false;
        }
        int end = start + 1;
        while (end < characters.length && (characters[end] >= '0' && characters[end] <= '9' || characters[end] >= 'a' && characters[end] <= 'f')) {
            end++;
        }
        // the code of the character that comes next starts with the underscore this one would end with
        return end < characters.length && (characters[end] == '_' || !isWritten(characters[end], false));
    }

    /**
     * @param field A property
     * @return What the names of its accessors are made of: its name, or for {@code "event-type"}, which is no name of
     *     Java, the words of it, {@code eventType}. A name without a letter or a digit is as {@link #javaName} has it
     */
    static String accessorName(Field field) {
        StringBuilder accessor = new StringBuilder(field.name().length());
        boolean word = false;
        for (int character : field.name().codePoints().toArray()) {
            if (Character.isJavaIdentifierPart(character) && !Character.isIdentifierIgnorable(character)) {
                accessor.appendCodePoint(word ? Character.toUpperCase(character) : character);
                word = false;
            } else {
                word = !accessor.isEmpty();
            }
        }
        return accessor.isEmpty() ? javaName(field.name()) : accessor.toString();
    }

    VariableElement field(Type type, Field field) {
        String name = javaFieldName(field);
        for (VariableElement candidate : ElementFilter.fieldsIn(type(type).getEnclosedElements())) {
            if (candidate.getSimpleName().contentEquals(name)) {
                return candidate;
            }
        }
        throw new IllegalStateException("The Java type of the TypeScript class " + type.qualifiedName() + " has no field " + name);
    }

    @Nullable ExecutableElement method(Type type, Method method) {
        // a TypeScript class has one implementation of a name, however many signatures it declares for it
        ExecutableElement handedRuntime = null;
        for (ExecutableElement candidate : ElementFilter.methodsIn(type(type).getEnclosedElements())) {
            if (candidate.getSimpleName().contentEquals(method.name())) {
                int parameters = candidate.getParameters().size();
                if (parameters == method.parameters().size()) {
                    return candidate;
                }
                // a static method JUnit calls on a test is handed the run time after its own parameters
                if (method.isStatic() && parameters == method.parameters().size() + 1) {
                    handedRuntime = candidate;
                }
            }
        }
        return handedRuntime;
    }
}
