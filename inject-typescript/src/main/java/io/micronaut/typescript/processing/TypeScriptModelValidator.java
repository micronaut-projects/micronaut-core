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

import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.typescript.compiler.JavaNames;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.lang.annotation.Repeatable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates TypeScript class models against Micronaut and Java compilation rules: data-class copyability, Java base
 * classes, repeatable annotations, creation hooks, visibility, and per-event-loop mutable state warnings.
 */
@Internal
final class TypeScriptModelValidator {

    private static final String THE_CLASS = "The class [";
    private static final String THE_OBJECTS_OF = "The objects of [";
    private static final String THE_METHOD = "The method [";
    private static final String THE_FIELD = "The field [";
    private static final String OF_NAME = "] of [";
    private static final String OF_THE_CLASS = "] of the class [";
    private static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    private static final String CONFIGURATION_BUILDER = "io.micronaut.context.annotation.ConfigurationBuilder";
    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    private static final String LOOP_LOCAL = "io.micronaut.context.typescript.LoopLocal";
    private static final String ONE_OBJECT = "io.micronaut.context.typescript.OneObject";
    private static final String REPEATABLE = "java.lang.annotation.Repeatable";
    // what makes Micronaut call a method, or put advice around it
    private static final Set<String> ADVISING = Set.of("io.micronaut.context.annotation.Executable", "io.micronaut.aop.InterceptorBinding",
        "io.micronaut.aop.InterceptorBindingDefinitions", "io.micronaut.aop.Around", "io.micronaut.aop.Introduction", "io.micronaut.aop.Adapter",
        AnnotationUtil.INJECT);
    // and what makes it call a method of a factory
    private static final Set<String> PRODUCING = Set.of("io.micronaut.context.annotation.Bean", AnnotationUtil.SCOPE);
    private static final String FACTORY = "io.micronaut.context.annotation.Factory";
    private static final String SINGLETON = "jakarta.inject.Singleton";
    private static final String DEFAULT_SCOPE = "io.micronaut.context.annotation.DefaultScope";
    private static final String ADVICE = "Keep state that every request must see in a Java bean. The option "
        + TypeScriptBeanDefinitionProcessor.LOOP_STATE_MESSAGES + "=false stops these messages";

    private TypeScriptModelValidator() {
    }

    // A data class is created by Java too, which gives a property the value its parameter starts as where a constructor of an
    // overload signature leaves the parameter out: Java can only write that value where it is a literal
    static void checkOtherConstructors(TypeScriptProcessingEnvironment current) {
        for (TypeScriptClassElement element : current.classElements()) {
            Type type = element.getNativeType();
            Method constructor = type.constructor();
            if (!element.isData() || constructor == null || type.otherConstructors().isEmpty()) {
                continue;
            }
            int fewest = type.otherConstructors().get(0).parameters().size();
            for (Parameter parameter : constructor.parameters().subList(fewest, constructor.parameters().size())) {
                // the property says whether it may be null: the parameter of one with a default may always be left out
                boolean property = type.fields().stream().anyMatch(field -> field.parameter() && field.name().equals(parameter.name()) && !field.type().nullable());
                if (property && !type.memberDefaults().containsKey(parameter.name())) {
                    current.visitorContext().fail(THE_CLASS + element.getName() + "] has a constructor without [" + parameter.name()
                        + "], which Java cannot write: the parameter starts as what an expression computes, and Java knows only a literal. Give it a literal "
                        + "default, or make it optional", element);
                }
            }
        }
    }

    // The Java type that stands for a type has its name, in the package its directory is. What writes a reference to it
    // takes the first part of a name that starts with a capital letter for the type, and what comes before that for the
    // package. The type of an interface that nothing names is written without one.
    static boolean checkTypeNames(TypeScriptProcessingEnvironment current) {
        boolean valid = true;
        Set<String> named = namedTypes(current);
        Set<String> directories = new HashSet<>();
        for (TypeScriptClassElement element : current.classElements()) {
            Type type = element.getNativeType();
            String directory = type.packageName();
            boolean referred = type.kind() != TypeKind.INTERFACE || element.isData() || named.contains(type.qualifiedName());
            String problem = null;
            if (referred && !Character.isUpperCase(type.name().codePointAt(0))) {
                problem = "The type [" + type.name() + "] needs a name that starts with a capital letter, as the Java type that stands for it has the same. Rename it";
            } else if (referred && !JavaNames.isIdentifier(type.name())) {
                problem = "The type [" + type.name() + "] needs a name that has only letters, digits and underscores, as the Java type that stands for it has the same. Rename it";
            } else if (!isPackage(directory, referred) && directories.add(directory)) {
                problem = "The directory [" + directory.replace('.', '/') + "] is the package of the Java types that stand for what it declares, as [" + type.name()
                    + "], so each part of it needs a name that starts with a small letter, has only letters, digits and underscores, and is no word of Java. Rename it";
            }
            if (problem != null) {
                valid = false;
                current.visitorContext().fail(current.position(type.qualifiedName(), null) + ": " + problem, null);
            }
            if (referred) {
                valid &= checkVariableNames(current, type, null, type.typeParameters());
                for (Method method : type.methods()) {
                    valid &= checkVariableNames(current, type, method.name(), method.typeParameters());
                }
            }
        }
        return valid;
    }

    // A type parameter of a type, or of the method of it that is named, is one of Java under the same name
    private static boolean checkVariableNames(TypeScriptProcessingEnvironment current, Type type, @Nullable String method, List<TypeParameter> parameters) {
        boolean valid = true;
        for (TypeParameter parameter : parameters) {
            if (!JavaNames.isIdentifier(parameter.name()) || SourceVersion.isKeyword(parameter.name())) {
                valid = false;
                current.visitorContext().fail(current.position(type.qualifiedName(), method) + ": The type parameter [" + parameter.name() + OF_NAME
                    + type.qualifiedName() + (method == null ? "" : "." + method) + "] needs a name that has only letters, digits and underscores, and is no word of Java, "
                    + "as the type parameter of Java that stands for it has the same. Rename it", null);
            }
        }
        return valid;
    }

    private static boolean isPackage(String name, boolean referred) {
        if (name.isEmpty()) {
            return true;
        }
        if (!SourceVersion.isName(name) || !Arrays.stream(name.split("\\.")).allMatch(JavaNames::isIdentifier)) {
            return false;
        }
        // one directory alone is told from the type where it starts with a capital letter too
        return !referred || name.indexOf('.') < 0 && Character.isUpperCase(name.codePointAt(0))
            || Arrays.stream(name.split("\\.")).allMatch(part -> Character.isLowerCase(part.codePointAt(0)));
    }

    // The types that a declaration of the sources names
    private static Set<String> namedTypes(TypeScriptProcessingEnvironment current) {
        Set<String> named = new HashSet<>();
        for (Type type : current.types().values()) {
            if (type.superclass() != null) {
                addNamed(type.superclass(), named);
            }
            type.interfaces().forEach(extended -> addNamed(extended, named));
            type.typeParameters().forEach(parameter -> addBound(parameter, named));
            type.fields().forEach(field -> addNamed(field.type(), named));
            List<Method> methods = new ArrayList<>(type.methods());
            methods.addAll(type.otherConstructors());
            if (type.constructor() != null) {
                methods.add(type.constructor());
            }
            for (Method method : methods) {
                addNamed(method.returnType(), named);
                method.parameters().forEach(parameter -> addNamed(parameter.type(), named));
                method.typeParameters().forEach(parameter -> addBound(parameter, named));
            }
        }
        return named;
    }

    private static void addBound(TypeParameter parameter, Set<String> named) {
        if (parameter.bound() != null) {
            addNamed(parameter.bound(), named);
        }
    }

    private static void addNamed(TypeReference type, Set<String> named) {
        named.add(type.name());
        type.arguments().forEach(argument -> addNamed(argument, named));
    }

    // The Java type of data has a field and a getter for each property, named after it: name and Name are both read with
    // getName(). Asked of the fields as they are declared, before there is a Java type.
    static boolean checkPropertyNames(TypeScriptProcessingEnvironment current) {
        boolean valid = true;
        for (TypeScriptClassElement element : current.classElements()) {
            if (!element.isData()) {
                continue;
            }
            Type type = element.getNativeType();
            // a class has the properties of the data classes it extends, which are checked with those among themselves
            List<Type> chain = new ArrayList<>();
            for (Type declaring = type; declaring != null && current.isData(declaring) && chain.size() < 64;) {
                chain.add(0, declaring);
                TypeReference superclass = declaring.superclass();
                declaring = superclass == null ? null : current.types().get(superclass.name());
            }
            Map<String, String> getters = new HashMap<>();
            Map<String, String> fields = new HashMap<>();
            for (Type declaring : chain) {
                for (Field field : declaring.fields()) {
                    if (field.isStatic() || field.name().startsWith("#")) {
                        continue;
                    }
                    String getter = TypeScriptPropertyElement.getter(field).name();
                    String javaField = TypeScriptStubs.javaFieldName(field);
                    String read = TypeScriptStubs.isProperty(field) ? getters.putIfAbsent(getter, field.name()) : null;
                    String kept = fields.putIfAbsent(javaField, field.name());
                    String other = read != null && !read.equals(field.name()) ? read : kept;
                    if (declaring.equals(type) && other != null && !other.equals(field.name())) {
                        valid = false;
                        String position = current.position(type.qualifiedName(), field.name());
                        current.visitorContext().fail((position == null ? "" : position + ": ") + "The property [" + field.name() + OF_NAME + type.qualifiedName()
                            + "] is the property [" + other + "] to Java, which " + (other.equals(read) ? "reads both with " + getter + "()" : "has the field " + javaField + " for both")
                            + ". Give one of them another name", null);
                    }
                }
            }
        }
        return valid;
    }

    // A class that extends a Java class: whether the Java type the build writes for it can extend that class
    static void checkJavaBases(TypeScriptProcessingEnvironment current) {
        for (TypeScriptClassElement element : current.classElements()) {
            ClassElement base = element.directJavaBase();
            String problem = base == null ? null : javaBaseProblem(element, base, current);
            if (problem != null) {
                current.refuseJavaBase(element.getName());
                current.visitorContext().fail(THE_CLASS + element.getName() + "] cannot extend " + problem, element);
            }
        }
        // and a class that extends such a class: whether it hands on what the constructor of the Java class takes
        for (TypeScriptClassElement element : current.classElements()) {
            if (element.directJavaBase() == null && element.javaBase() != null) {
                JavaSuperConstructor.Resolution resolution = JavaSuperConstructor.of(element, current);
                if (resolution != null && resolution.problem() != null) {
                    current.visitorContext().fail(THE_CLASS + element.getName() + "] cannot extend " + resolution.problem(), element);
                }
            }
        }
    }

    private static @Nullable String javaBaseProblem(TypeScriptClassElement element, ClassElement base, TypeScriptProcessingEnvironment current) {
        String name = "[" + base.getName() + "]";
        if (base.isInterface()) {
            return "the Java interface " + name + ": a class implements an interface, with implements";
        }
        if (base.isAssignable(Throwable.class)) {
            return "the Java exception " + name + ": an exception of TypeScript extends Error, and the build writes a Java exception for it";
        }
        if (base.isFinal() || base.isEnum() || base.isRecord()) {
            return "the Java class " + name + ", which is final";
        }
        if (base.isInner() && !base.isStatic()) {
            return "the Java class " + name + ", which is an inner class: only a class that needs no enclosing object can be extended";
        }
        JavaSuperConstructor.Resolution resolution = JavaSuperConstructor.of(element, current);
        return resolution == null ? null : resolution.problem();
    }

    // Checks that an object of a data class can be created from the Java type that stands for it: by a class the
    // module exports, whose constructor takes nothing but properties
    static void checkData(TypeScriptClassElement classElement, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        Type type = classElement.getNativeType();
        if (!type.isClass()) {
            // A shape cannot carry a decorator. It is introspected because it is data, and written and read as JSON
            // where the application has Micronaut Serialization, which asks every type to say so.
            classElement.annotate(visitorContext.getClassElement(SERDEABLE).isPresent() ? SERDEABLE : INTROSPECTED);
        } else if (type.exportName() == null) {
            visitorContext.fail(THE_OBJECTS_OF + classElement.getName() + "] are data, which is copied into a new object of the class as it is handed to TypeScript, "
                + "but its module does not export the class. Declare it with export", classElement);
            return;
        }
        TypeReference extended = type.superclass();
        if (type.isClass() && extended != null && !current.types().containsKey(extended.name()) && !current.isException(type)) {
            visitorContext.fail(THE_OBJECTS_OF + classElement.getName() + "] are data, which is copied as it passes between Java and TypeScript, so the class cannot extend the Java class ["
                + extended.name() + "]: an object of that class has no copy", classElement);
            return;
        }
        Set<String> properties = new LinkedHashSet<>();
        for (PropertyElement property : classElement.getBeanProperties()) {
            properties.add(property.getName());
            if (holdsObject(property.getGenericType(), 0)) {
                visitorContext.fail(THE_OBJECTS_OF + classElement.getName() + "] are data, which is copied as it passes between Java and TypeScript, but the property ["
                    + property.getName() + "] holds an object of a class that is not data, which cannot be copied. Mark that class @Introspected, or keep the object out of the data", classElement);
            }
        }
        TypeScriptStubGenerator.lostFields(current, classElement).forEach((field, why) -> visitorContext.warn(THE_OBJECTS_OF + classElement.getName()
            + "] are data, which is copied as it passes between Java and TypeScript, but the field [" + field + "] is not copied: " + why
            + ". An object that comes back from Java has the field as the class starts it. Declare the field readonly if the class sets it once, "
            + "or keep what changes in a property or in a field of a type that can be copied", classElement));
        // what a parameter declares private is kept by the copy too, where it is of a type a copy can hold
        properties.addAll(TypeScriptStubGenerator.keptFields(current, classElement));
        Method constructor = TypeScriptModel.constructor(type, current.types());
        // the constructor of an error is given what it passes on to Error, which no property keeps
        if (constructor != null && !current.isException(type)) {
            for (Parameter parameter : constructor.parameters()) {
                if (!properties.contains(parameter.name())) {
                    visitorContext.fail(THE_OBJECTS_OF + classElement.getName() + "] are data, which is copied into a new object of the class as it is handed to TypeScript, "
                        + "but the parameter [" + parameter.name() + "] of its constructor is not a property of the class, so there is nothing to give it. "
                        + "Declare the parameter as a property, or name it after the property it sets", classElement);
                }
            }
        }
    }

    // Whether a type is, or holds, an object of a TypeScript class that stays on its event loop: a data class of
    // TypeScript holds one through its type arguments as a Java type does
    private static boolean holdsObject(ClassElement type, int depth) {
        if (type instanceof TypeScriptClassElement declared && (declared.getNativeType().isClass() && !declared.isData())) {
            return true;
        }
        if (depth < 8 && !type.isPrimitive() && !(type instanceof GenericPlaceholderElement)) {
            for (ClassElement argument : type.getTypeArguments().values()) {
                if (holdsObject(argument, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    // A class named in an implements clause gives only its shape: the Java type of this class is not one of it, so
    // Micronaut does not find the bean by that class, nor replace it. TypeScript accepts the clause, and Java has
    // no form for it.
    static void reportShapeOnly(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        for (TypeReference reference : type.interfaces()) {
            Type declared = current.types().get(reference.name());
            if (declared != null && declared.isClass() && !current.isData(declared)) {
                visitorContext.warn("[" + classElement.getName() + "] implements the class [" + declared.qualifiedName() + "], which gives it the shape of that class and nothing more: "
                    + "to Micronaut it is not a [" + declared.name() + "]. Write extends to make it one", classElement);
            }
        }
    }

    // An annotation that is written twice on one declaration has to be repeatable, as Java requires. TypeScript
    // accepts any decorator any number of times, and only the first would be read.
    static void checkRepeated(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        checkRepeated(classElement, "the class", type.annotations(), current, visitorContext);
        // the constructors are declarations of their own, which decorate their parameters
        List<Method> constructors = new ArrayList<>(type.otherConstructors());
        if (type.constructor() != null) {
            constructors.add(0, type.constructor());
        }
        for (Method constructor : constructors) {
            checkRepeated(classElement, "the constructor", constructor.annotations(), current, visitorContext);
            for (Parameter parameter : constructor.parameters()) {
                checkRepeated(classElement, "the parameter [" + parameter.name() + "] of the constructor", parameter.annotations(), current, visitorContext);
            }
        }
        for (Method method : type.methods()) {
            checkRepeated(classElement, "the method [" + method.name() + "]", method.annotations(), current, visitorContext);
            for (Parameter parameter : method.parameters()) {
                checkRepeated(classElement, "the parameter [" + parameter.name() + OF_NAME + method.name() + "]", parameter.annotations(), current, visitorContext);
            }
        }
        for (Field field : type.fields()) {
            checkRepeated(classElement, "the field [" + field.name() + "]", field.annotations(), current, visitorContext);
        }
    }

    private static void checkRepeated(TypeScriptClassElement classElement, String where, List<Annotation> annotations, TypeScriptProcessingEnvironment current,
                                      TypeScriptVisitorContext visitorContext) {
        Set<String> seen = new HashSet<>();
        for (Annotation annotation : annotations) {
            if (seen.add(annotation.name())) {
                continue;
            }
            Type declared = current.types().get(annotation.name());
            boolean repeatable = declared != null ? declared.annotations().stream().anyMatch(carried -> carried.name().equals(REPEATABLE))
                : isRepeatable(current.java().getElements().getTypeElement(annotation.name()));
            if (!repeatable) {
                visitorContext.fail("The annotation [" + annotation.name() + "] is written more than once on " + where + " of [" + classElement.getName()
                    + "], and is not repeatable: only one of them could be read", classElement);
            }
        }
    }

    // Whether a Java annotation type may be written more than once. One the compilation does not know is left to
    // whoever reads it.
    private static boolean isRepeatable(@Nullable TypeElement annotationType) {
        return annotationType == null || annotationType.getAnnotation(Repeatable.class) != null;
    }

    static void checkKeywordMethods(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        for (Method method : type.methods()) {
            if (SourceVersion.isKeyword(method.name()) && !method.annotations().isEmpty()) {
                visitorContext.fail(THE_METHOD + method.name() + OF_THE_CLASS + classElement.getName() + "] has annotations, and Java has no method of that name: "
                    + "it is a word of the language. Give it another name", classElement);
            }
        }
    }

    // A readonly field of a class the configuration is bound to has no setter, so nothing is bound to it, and it
    // is not validated: it is what the class wrote and stays that. A property of the constructor is bound.
    static void reportUnbound(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        if (!current.isConfiguration(type)) {
            return;
        }
        for (Field field : type.fields()) {
            if (field.readonly() && !field.parameter() && field.isPublic() && !field.isStatic()) {
                visitorContext.warn(THE_FIELD + field.name() + OF_NAME + classElement.getName() + "] is readonly, so the configuration is not bound to it. "
                    + "Declare it as a parameter of the constructor, which is given the configuration, or leave out readonly", classElement);
            }
            if (!field.isPublic() && field.annotations().stream().anyMatch(annotation -> annotation.name().equals(CONFIGURATION_BUILDER))) {
                visitorContext.fail(THE_FIELD + field.name() + OF_NAME + classElement.getName() + "] is a builder the configuration is bound to, but it is private or protected, "
                    + "so Java cannot reach it. Declare it public", classElement);
            }
        }
    }

    // A field that a method assigns is state, and each event loop has its own: said once for every such field of a
    // class that lives as long as the application, and for every such static field
    static void reportLoopState(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        boolean singleton = classElement.hasStereotype(SINGLETON) || classElement.stringValue(DEFAULT_SCOPE).filter(SINGLETON::equals).isPresent();
        // a bean that has one object, which a class asks for or has by extending a Java class, keeps one value
        boolean oneObject = classElement.javaBase() != null || type.annotations().stream().anyMatch(annotation -> annotation.name().equals(ONE_OBJECT));
        for (Field field : type.fields()) {
            if (!field.reassigned() || !field.isStatic() && (!singleton || oneObject) || field.annotations().stream().anyMatch(annotation -> annotation.name().equals(LOOP_LOCAL))) {
                continue;
            }
            visitorContext.warn("The " + (field.isStatic() ? "static field [" : "field [") + field.name() + OF_NAME + classElement.getName() + "] is assigned after "
                + (field.isStatic() ? "the class is loaded, and every event loop loads the class for itself: " : "the bean is created, and every event loop has its own object of the bean: ")
                + "what one loop assigns, the others do not see. Mark the field @LoopLocal if a value for each event loop is what is meant"
                + (field.isStatic() ? ". " : ", or the class @OneObject if the bean is to have one object, which other loops wait for. ") + ADVICE, classElement);
        }
    }

    static void reportModuleLoopState(List<Module> modules, TypeScriptVisitorContext visitorContext) {
        for (Module module : modules) {
            if (TypeScriptTestFiles.isTestFile(module.fileName())) {
                // A test file is loaded once, by the loop that runs its tests: a variable that a hook assigns
                // for the tests to read, as the address of the server, is how a test file is written.
                continue;
            }
            for (String variable : module.reassignedVariables()) {
                Integer line = module.lines().get(Module.VARIABLE + variable);
                visitorContext.warn(TypeScriptProcessingEnvironment.source(module) + (line == null ? "" : ":" + line) + ": The variable [" + variable
                    + "] is assigned by a function, and every event loop has its own copy of the module: "
                    + "what one loop assigns, the others do not see. Tag its documentation comment @LoopLocal if a value for each event loop is what is meant. " + ADVICE, null);
            }
        }
    }

    // Micronaut calls an injected method, and one that runs after injection, before the bean has event loops: every loop
    // makes the call later, so there is nothing to return
    static void checkCalledAtCreation(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        for (Method method : type.methods()) {
            boolean afterInjection = TypeScriptProcessingEnvironment.isAfterInjection(method);
            boolean injected = method.annotations().stream().anyMatch(annotation -> annotation.name().equals(AnnotationUtil.INJECT));
            String returned = method.returnType().name();
            if (method.isStatic() || method.isAbstract() || !injected && !afterInjection || returned.equals("void")
                || !injected && isPromiseOfNothing(method.returnType())) {
                continue;
            }
            classElement.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named(method.name())).ifPresent(declared ->
                visitorContext.fail(THE_METHOD + method.name() + OF_THE_CLASS + classElement.getName() + "] is called by Micronaut as it creates the bean, when no event loop has "
                    + "an object of the class that could return something. Declare it to return void" + (injected ? "" : " or Promise<void>"), declared));
        }
    }

    // What a bean is given is found by its type. One Java has no type for, as a union or a type of a namespace, is any
    // object to it, which every bean is: an annotation has to say which one is meant.
    static void checkInjected(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        Method constructor = TypeScriptModel.constructor(type, current.types());
        if (constructor != null) {
            checkInjected(classElement, constructor, "the constructor", current, visitorContext);
        }
        for (Method method : type.methods()) {
            if (!method.isStatic() && method.annotations().stream().anyMatch(annotation -> annotation.name().equals(AnnotationUtil.INJECT))) {
                checkInjected(classElement, method, "the method [" + method.name() + "]", current, visitorContext);
            }
        }
        for (Field field : type.fields()) {
            if (!field.isStatic() && isAnyObject(field.type()) && field.annotations().size() == 1 && field.annotations().get(0).name().equals(AnnotationUtil.INJECT)) {
                failInjected(THE_FIELD + field.name() + OF_NAME + classElement.getName() + "]", current.position(type.qualifiedName(), field.name()), visitorContext);
            }
        }
    }

    private static void checkInjected(TypeScriptClassElement classElement, Method method, String called, TypeScriptProcessingEnvironment current,
                                      TypeScriptVisitorContext visitorContext) {
        for (Parameter parameter : method.parameters()) {
            if (isAnyObject(parameter.type()) && !parameter.defaulted() && parameter.annotations().isEmpty()) {
                failInjected("The parameter [" + parameter.name() + "] of " + called + " of [" + classElement.getName() + "]",
                    current.position(classElement.getName(), method.name()), visitorContext);
            }
        }
    }

    private static void failInjected(String injected, @Nullable String position, TypeScriptVisitorContext visitorContext) {
        visitorContext.fail((position == null ? "" : position + ": ") + injected + " is declared with a type that Java does not have, so Micronaut cannot tell the bean it is given. "
            + "Declare a class or an interface at the top of a module for it, or name the bean with a qualifier", null);
    }

    private static boolean isAnyObject(TypeReference type) {
        return !type.typeVariable() && !type.nullable() && type.name().equals(TypeReference.OBJECT.name());
    }

    // A method that is private or protected is no method of the Java type, unless it overrides one of a Java class: what
    // its decorators ask of Micronaut, advice around it, a route or a listener, would not happen, where Java has a
    // protected method and Micronaut proxies it. A class says so with public.
    static void checkProtected(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        boolean factory = classElement.hasStereotype(FACTORY);
        for (Method method : type.methods()) {
            if (!method.isProtected() || method.isStatic() || method.annotations().isEmpty()
                || classElement.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named(method.name())).isPresent()) {
                continue;
            }
            for (Annotation annotation : method.annotations()) {
                if (asksMicronaut(annotation.name(), ADVISING, visitorContext) || factory && asksMicronaut(annotation.name(), PRODUCING, visitorContext)) {
                    // the message is said where the method is written, which has no element of Java
                    boolean accessor = method.property() != null;
                    visitorContext.fail((accessor ? "The accessor [" + method.property() : THE_METHOD + method.name()) + OF_THE_CLASS + classElement.getName()
                        + "] is private or protected, and Java has no method for it, so what @" + annotation.name() + " asks of Micronaut would not happen. Declare the "
                        + (accessor ? "accessor" : "method") + " public", new TypeScriptMethodElement(current, new Member(type, method, false), classElement, classElement));
                    break;
                }
            }
        }
    }

    // Whether an annotation is one of those that ask Micronaut to call a method or to put advice around it, or carries
    // one: an executable method, a route, a listener, an interceptor binding
    private static boolean asksMicronaut(String annotationName, Set<String> asking, TypeScriptVisitorContext visitorContext) {
        return asking.contains(annotationName)
            || visitorContext.getClassElement(annotationName).map(annotationType -> asking.stream().anyMatch(annotationType::hasStereotype)).orElse(false);
    }

    // A promise that is fulfilled with nothing, which a method that runs after injection may return: Micronaut waits
    // for it, and there is nothing it would be given
    private static boolean isPromiseOfNothing(TypeReference type) {
        if (!type.name().equals(TypeScriptStubGenerator.COMPLETION_STAGE) && !type.name().equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE)) {
            return false;
        }
        String fulfilled = type.arguments().isEmpty() ? "void" : type.arguments().get(0).name();
        return fulfilled.equals("void") || fulfilled.equals(Void.class.getName());
    }
}
