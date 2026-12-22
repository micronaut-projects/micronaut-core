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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads the {@link TypeScriptModel} of source files from the compiler.
 *
 * <p>The structure comes from the syntax tree. What a name refers to comes from the checker, asked for every name
 * of the application at once: a decorator resolves to the Java annotation its {@code java:} module declares, a type
 * name to a Java type, to another type of the application or to a type variable.</p>
 */
@Internal
final class TypeScriptModelExtractor {

    private static final String STATEMENTS = "statements";
    private static final String EXPRESSION = "expression";
    private static final String IDENTIFIER = "Identifier";
    private static final String METHOD_DECLARATION = "MethodDeclaration";
    private static final String CLASS_DECLARATION = "ClassDeclaration";
    private static final String ENUM_DECLARATION = "EnumDeclaration";

    // the annotations of a method Micronaut calls on an object it creates, or is done with
    private static final Set<String> CALLED_AT_CREATION = Set.of("jakarta.inject.Inject", "jakarta.annotation.PostConstruct", "jakarta.annotation.PreDestroy");

    private final String sourceRoot;
    // The annotations the sources declare, by the name of their Java type
    private final Set<String> declaredAnnotations = new HashSet<>();
    private final TscSymbolResolver symbols;
    private final TscTypeReader types;
    private final TscDecoratorReader decorators;
    private final TscMemberReader memberReader;

    /**
     * @param client The compiler
     * @param snapshot The snapshot the files belong to
     * @param project The project the files belong to
     * @param sourceRoot The directory Java packages start in
     * @param sources The files of the application, those compiled before included, as the compiler names them
     */
    TypeScriptModelExtractor(TscApiClient client, long snapshot, long project, String sourceRoot, Collection<String> sources) {
        String root = TypeScriptCompiler.slashed(sourceRoot, File.separatorChar);
        this.sourceRoot = root.endsWith("/") ? root : root + "/";
        this.symbols = new TscSymbolResolver(client, snapshot, project, this.sourceRoot, sources);
        this.types = new TscTypeReader(symbols, declaredAnnotations);
        this.decorators = new TscDecoratorReader(symbols, types, declaredAnnotations);
        this.memberReader = new TscMemberReader(symbols, types, decorators);
    }

    /**
     * Says that a file declares a type, where the file may not be read: the declarations of a source compiled before do
     * not say what its model does, that a name is an annotation among it.
     *
     * @param file The file, as the compiler names it
     * @param type The type
     */
    void declare(String file, Type type) {
        types.declare(file, type.qualifiedName());
        if (type.isAnnotation()) {
            declaredAnnotations.add(type.qualifiedName());
        }
    }

    List<Module> extract(List<TscSourceFile> files) {
        for (TscSourceFile file : files) {
            symbols.scan(file);
        }
        symbols.resolve();
        List<FileReader> readers = new ArrayList<>();
        for (TscSourceFile file : files) {
            FileReader reader = new FileReader(file);
            // a decorator may name an annotation that another file declares, and a signature an alias
            reader.findAnnotationDeclarations();
            reader.findTypes();
            readers.add(reader);
        }
        List<Module> modules = new ArrayList<>();
        for (FileReader reader : readers) {
            modules.add(reader.read());
        }
        return modules;
    }

    /**
     * @param value The value of a member of a union of string literals
     * @return The name of the constant of a Java enum that stands for it, or null if it has none
     */
    static @Nullable String constantName(String value) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isLetterOrDigit(character) && character < 128) {
                // a word that starts inside a name, as in looseFit, starts a word of the constant
                if (Character.isUpperCase(character) && i > 0 && Character.isLowerCase(value.charAt(i - 1))) {
                    name.append('_');
                }
                name.append(Character.toUpperCase(character));
            } else if (!name.isEmpty() && name.charAt(name.length() - 1) != '_') {
                name.append('_');
            }
        }
        while (!name.isEmpty() && name.charAt(name.length() - 1) == '_') {
            name.setLength(name.length() - 1);
        }
        if (name.isEmpty()) {
            return null;
        }
        return Character.isDigit(name.charAt(0)) ? "_" + name : name.toString();
    }

    /**
     * @param fileName The path of a source, as the compiler names it
     * @param sourceRoot The directory Java packages start in, with a slash between names and at its end
     * @return The Java package of the types of the source: its directory below the source directory
     */
    static String packageOf(String fileName, String sourceRoot) {
        // the compiler names a file with slashes, also where the system separates names otherwise
        String name = fileName.replace('\\', '/');
        String lower = name.toLowerCase(Locale.ROOT);
        String root = sourceRoot.toLowerCase(Locale.ROOT);
        if (!lower.startsWith(root)) {
            return "";
        }
        String relative = name.substring(sourceRoot.length());
        int directory = relative.lastIndexOf('/');
        return directory < 0 ? "" : relative.substring(0, directory).replace('/', '.');
    }

    // Notes the line a declaration starts on
    static void mark(TscSourceFile file, Map<String, Integer> lines, String key, int node) {
        if (node != 0) {
            lines.putIfAbsent(key, line(file, node));
        }
    }

    /**
     * @param file The source
     * @param node What of it cannot be read
     * @param message What is wrong with it
     * @return The failure of the build, whose message names the source and the line
     */
    static TypeScriptCompilationException failure(TscSourceFile file, int node, String message) {
        return new TypeScriptCompilationException(List.of(file.fileName() + ":" + line(file, node) + ": " + message));
    }

    /**
     * @param file The source
     * @param node A node of it
     * @return What is written there, without the blanks and the comments before it
     */
    static String written(TscSourceFile file, int node) {
        return file.text().substring(start(file, node), file.end(node));
    }

    private static int line(TscSourceFile file, int node) {
        String text = file.text();
        int start = start(file, node);
        int line = 1;
        for (int i = text.indexOf('\n'); i >= 0 && i < start; i = text.indexOf('\n', i + 1)) {
            line++;
        }
        return line;
    }

    // Where a node starts, after the blanks and the comments that the compiler counts to it
    private static int start(TscSourceFile file, int node) {
        String text = file.text();
        int end = file.end(node);
        int start = file.pos(node);
        while (start < end) {
            int after;
            if (Character.isWhitespace(text.charAt(start))) {
                after = start + 1;
            } else if (text.startsWith("//", start)) {
                after = text.indexOf('\n', start) + 1;
            } else if (text.startsWith("/*", start)) {
                after = text.indexOf("*/", start + 2) + 2;
            } else {
                break;
            }
            // a comment that nothing ends is at the end of the file
            start = after > start ? Math.min(after, end) : end;
        }
        return start;
    }

    /** Reads the types one file declares. */
    private final class FileReader {
        private final TscSourceFile file;
        private final String packageName;
        private final TscTypeReader.FileScope scope;
        // the calls that declare an annotation, by the name of the constant they are assigned to
        private final Map<String, Integer> annotationDeclarations = new LinkedHashMap<>();
        // the Java interfaces the module declares as constants, javaInterface(Default), with the call
        private final Map<String, Integer> interfaceDeclarations = new LinkedHashMap<>();
        // the classes whose properties are the members of an annotation, by the name of the annotation
        private final Map<String, Integer> memberClasses = new HashMap<>();
        private final Map<String, List<SuperArgument>> superArguments = new LinkedHashMap<>();
        // the qualified names of the types the file imports from Java, by the name it gives them, once asked for
        private @Nullable Map<String, String> javaNames;

        FileReader(TscSourceFile file) {
            this.file = file;
            this.packageName = packageOf(file.fileName(), sourceRoot);
            this.scope = new TscTypeReader.FileScope(file, packageName, new HashSet<>(), new ArrayList<>(), new HashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        }

        void findTypes() {
            types.findAliases(scope);
            for (int declaration : declarations()) {
                String name = file.text(file.child(declaration, "name"));
                if (name != null) {
                    types.declare(file.fileName(), scope.qualify(name));
                }
            }
            annotationDeclarations.keySet().forEach(name -> types.declare(file.fileName(), scope.qualify(name)));
            interfaceDeclarations.keySet().forEach(name -> types.declare(file.fileName(), scope.qualify(name)));
        }

        void findAnnotationDeclarations() {
            decorators.findAnnotationDeclarations(file, packageName, annotationDeclarations, interfaceDeclarations, memberClasses);
        }

        // The statements of the module that declare a type the build reads
        private List<Integer> declarations() {
            List<Integer> declarations = new ArrayList<>();
            for (int statement : file.list(file.root(), STATEMENTS)) {
                if (memberClasses.containsValue(statement)) {
                    // the declaration of an annotation, not a type of the application
                    continue;
                }
                // an alias of a union of string literals is an enum
                if (file.is(statement, CLASS_DECLARATION) || file.is(statement, "InterfaceDeclaration") || file.is(statement, ENUM_DECLARATION) || types.isShapeAlias(file, statement)
                    || types.stringUnion(file, statement) != null) {
                    declarations.add(statement);
                }
            }
            return declarations;
        }

        // An annotation on a class that is not read, or on a member of one, would say nothing to the build: a class
        // without a name, which only a default export can be, and one that is not a statement of the module
        private void refuseUnreadClasses() {
            for (int node = file.root(); node < file.nodeCount(); node++) {
                if (!file.is(node, "Decorator")) {
                    continue;
                }
                int declaring = file.parent(node);
                while (declaring != 0 && !file.is(declaring, CLASS_DECLARATION)) {
                    declaring = file.parent(declaring);
                }
                String name = declaring == 0 ? null : file.text(file.child(declaring, "name"));
                boolean ofModule = declaring == 0 || file.parent(file.parent(declaring)) == file.root();
                if (declaring == 0 || ofModule && name != null) {
                    continue;
                }
                int expression = file.child(node, EXPRESSION);
                int applied = file.is(expression, "CallExpression") ? file.child(expression, EXPRESSION) : expression;
                if (TscDecoratorReader.annotationName(symbols.resolved(file, applied), declaredAnnotations) == null) {
                    continue;
                }
                throw failure(file, declaring, (name == null ? "a class without a name" : "the class " + name + (isInNamespace(declaring) ? " of a namespace"
                    : " that is declared inside a function or a block")) + " has the annotation @" + written(file, applied) + ", and Java has no type for it. "
                    + (ofModule ? "Give the class a name" : "Declare the class at the top of the module, and export it"));
            }
        }

        private boolean isInNamespace(int declaration) {
            int block = file.parent(file.parent(declaration));
            return file.is(block, "ModuleBlock");
        }

        Module read() {
            refuseUnreadClasses();
            List<Integer> declarations = declarations();
            for (int declaration : declarations) {
                String name = file.text(file.child(declaration, "name"));
                if (name != null) {
                    scope.localTypes().add(name);
                }
            }
            decorators.findShapeAnnotations(scope);
            List<Type> declared = new ArrayList<>();
            annotationDeclarations.forEach((name, call) -> declared.add(decorators.annotationType(scope, name, call, memberClasses)));
            interfaceDeclarations.forEach((name, call) -> declared.add(javaInterfaceType(name, call)));
            // the enums read, each with the members of every part it is declared in
            Set<String> enums = new HashSet<>();
            for (int declaration : declarations) {
                String name = file.text(file.child(declaration, "name"));
                if (name != null && (!file.is(declaration, ENUM_DECLARATION) || enums.add(name))) {
                    mark(file, scope.lines(), name, file.child(declaration, "name"));
                    TscDecoratorReader.document(file, scope.documentation(), name, declaration);
                    Map<String, Object> union = types.stringUnion(file, declaration);
                    if (union != null) {
                        declared.add(new Type(packageName, name, TypeKind.UNION, List.of(), null, List.of(), List.of(), null, List.of(), List.copyOf(union.keySet()), union,
                            exportName(declaration, name), List.of()));
                    } else if (file.is(declaration, "TypeAliasDeclaration")) {
                        declared.add(new Type(packageName, name, TypeKind.INTERFACE, types.typeParameters(scope, declaration), null, List.of(),
                            TscDecoratorReader.shapeAnnotations(scope, name, List.of()), null, List.of(), List.of(), Map.of(), exportName(declaration, name),
                            types.properties(scope, file.child(declaration, "type"), name)));
                    } else {
                        declared.add(file.is(declaration, ENUM_DECLARATION) ? enumType(declaration, name) : type(declaration, name));
                    }
                }
            }
            // the object types that signatures write in place, which the declarations above came across
            declared.addAll(scope.inlineShapes());
            return new Module(file.fileName(), packageName, merged(declared), reassignedVariables(), javaImports(), scope.lines(), superArguments, scope.documentation());
        }

        /**
         * Reads the declaration of a Java interface that is a value, as a validation group is: an interface without
         * methods that extends the interfaces it is given, and which the constant is where Java takes a class.
         */
        private Type javaInterfaceType(String name, int call) {
            List<TypeReference> extended = new ArrayList<>();
            for (int argument : file.list(call, "arguments")) {
                TypeReference reference = file.is(argument, IDENTIFIER) || file.is(argument, "PropertyAccessExpression")
                    ? types.named(scope, argument, List.of()) : null;
                if (reference == null) {
                    throw failure(file, argument, "the interface " + name + " extends interfaces, which are named: " + written(file, argument));
                }
                extended.add(reference);
            }
            mark(file, scope.lines(), name, file.child(file.parent(call), "name"));
            return new Type(packageName, name, TypeKind.INTERFACE, List.of(), null, extended, List.of(), null, List.of(), List.of(), Map.of(), name, List.of());
        }

        /**
         * Merges the parts an interface is declared in, and an interface into the class of the same name, as the
         * compiler does. The second is how a class says that it has the members of an interface without writing
         * them: what the interface extends, the class implements.
         * A method the interface declares itself, and the class does not write, is one an abstract class leaves to
         * the framework. A class that is not abstract stays as it is: the method is declared and nothing more, as it
         * is to the compiler.
         */
        private static List<Type> merged(List<Type> declared) {
            Map<String, Type> interfaces = new HashMap<>();
            Set<String> classes = new HashSet<>();
            for (Type type : declared) {
                if (type.kind() == TypeKind.INTERFACE) {
                    interfaces.merge(type.name(), type, FileReader::mergedInterface);
                } else if (type.isClass()) {
                    classes.add(type.name());
                }
            }
            List<Type> result = new ArrayList<>(declared.size());
            for (Type type : declared) {
                if (type.kind() != TypeKind.INTERFACE) {
                    Type part = type.isClass() ? interfaces.get(type.name()) : null;
                    result.add(part == null ? type : mergedClass(type, part));
                } else if (!classes.contains(type.name())) {
                    // all of an interface is where the first part of it is
                    Type whole = interfaces.remove(type.name());
                    if (whole != null) {
                        result.add(whole);
                    }
                }
            }
            return result;
        }

        // Both parts declare the same type parameters, and a property that both declare has one type. What annotated()
        // puts on the interface is read with each
        private static Type mergedInterface(Type first, Type second) {
            List<Method> methods = new ArrayList<>(first.methods());
            second.methods().stream().filter(method -> !methods.contains(method)).forEach(methods::add);
            Map<String, Field> properties = new LinkedHashMap<>();
            first.fields().forEach(property -> properties.put(property.name(), property));
            second.fields().forEach(property -> properties.putIfAbsent(property.name(), property));
            return new Type(first.packageName(), first.name(), first.kind(), first.typeParameters(), first.superclass(), both(first.interfaces(), second.interfaces()),
                first.annotations(), first.constructor(), methods, first.enumConstants(), first.memberDefaults(), first.exportName(), List.copyOf(properties.values()));
        }

        private static Type mergedClass(Type declared, Type part) {
            List<Method> methods = new ArrayList<>(declared.methods());
            for (Method method : part.methods()) {
                if (declared.kind() == TypeKind.ABSTRACT_CLASS && methods.stream().noneMatch(existing -> existing.name().equals(method.name()))) {
                    methods.add(method);
                }
            }
            return new Type(declared.packageName(), declared.name(), declared.kind(), declared.typeParameters(), declared.superclass(),
                both(declared.interfaces(), part.interfaces()), declared.annotations(), declared.constructor(), methods, declared.enumConstants(),
                declared.memberDefaults(), declared.exportName(), declared.fields(), declared.otherConstructors());
        }

        private static List<TypeReference> both(List<TypeReference> first, List<TypeReference> second) {
            Set<TypeReference> both = new LinkedHashSet<>(first);
            both.addAll(second);
            return List.copyOf(both);
        }

        private Type enumType(int declaration, String name) {
            List<Integer> members = new ArrayList<>();
            List<String> written = new ArrayList<>();
            for (int part : declarations()) {
                if (!file.is(part, ENUM_DECLARATION) || !name.equals(file.text(file.child(part, "name")))) {
                    continue;
                }
                for (int member : file.list(part, "members")) {
                    String memberName = file.text(file.child(member, "name"));
                    if (memberName != null) {
                        members.add(member);
                        written.add(memberName);
                    }
                }
            }
            // A member is written as a name of TypeScript is, Plain or ExtraLarge, and a constant of Java as PLAIN
            // and EXTRA_LARGE. Where two members would be one constant, each keeps the name it has.
            List<String> constants = new ArrayList<>();
            for (String memberName : written) {
                String constant = constantName(memberName);
                if (constant == null || constants.contains(constant)) {
                    constants = written;
                    break;
                }
                constants.add(constant);
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < members.size(); i++) {
                String constant = constants.get(i);
                Object value = symbols.literal(file.handle(file.child(members.get(i), "name")));
                if (value instanceof String || value instanceof Number) {
                    values.put(constant, value);
                }
                TscDecoratorReader.document(file, scope.documentation(), name + "." + constant, members.get(i));
            }
            return new Type(packageName, name, TypeKind.ENUM, List.of(), null, List.of(), List.of(), null, List.of(), List.copyOf(constants), values,
                exportName(declaration, name), List.of());
        }

        private Type type(int declaration, String name) {
            boolean isInterface = file.is(declaration, "InterfaceDeclaration");
            TypeReference superclass = null;
            List<TypeReference> interfaces = new ArrayList<>();
            for (int clause : file.list(declaration, "heritageClauses")) {
                boolean implementsClause = (file.bits(clause) & 1) != 0;
                for (int heritage : file.list(clause, "types")) {
                    // the class a class extends is an expression, every other supertype is a type reference
                    int supertype = file.is(heritage, "TypeReference") ? file.child(heritage, "typeName") : file.child(heritage, EXPRESSION);
                    TypeReference reference = types.named(scope, supertype, file.list(heritage, "typeArguments"));
                    if (reference == null) {
                        continue;
                    }
                    if (isInterface || implementsClause) {
                        interfaces.add(reference);
                    } else {
                        // a class that extends Error is an exception to Java, which has a base class for them
                        superclass = reference.name().equals(TscTypeReader.THROWABLE) ? TypeReference.of(TscTypeReader.JS_ERROR) : reference;
                    }
                }
            }
            Method constructor = null;
            List<Method> methods = new ArrayList<>();
            List<Method> accessors = new ArrayList<>();
            List<Integer> constructorSignatures = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                // A protected method is kept for the case that it overrides a method of a Java class, which Java
                // then calls, and a private or protected method or accessor that has annotations for the build to
                // refuse one that asks to be called. Nothing else that is private or protected is of interest to Java,
                // but for the constructor: it says what an object of the class is created with, whoever may write new,
                // and the object JavaScript has is created with that whether Micronaut or a static method asks for it.
                // A method Micronaut calls as it creates the object is called whoever else may, and Java has it public.
                boolean isMethod = file.is(member, METHOD_DECLARATION);
                boolean isAccessor = file.is(member, "GetAccessor") || file.is(member, "SetAccessor");
                List<Annotation> annotations = isMethod || isAccessor ? decorators.annotations(scope, member) : List.of();
                boolean calledAtCreation = isMethod && annotations.stream().anyMatch(annotation -> CALLED_AT_CREATION.contains(annotation.name()));
                boolean isPrivate = has(member, "PrivateKeyword");
                boolean isHidden = !calledAtCreation && (isPrivate || has(member, "ProtectedKeyword"));
                if (!file.is(member, "Constructor") && isHidden && annotations.isEmpty() && (isPrivate || !isMethod)) {
                    continue;
                }
                if (!annotations.isEmpty() && !isNameOfJava(file.child(member, "name"))) {
                    throw failure(file, file.child(member, "name"), "the method " + written(file, file.child(member, "name")) + " of the class [" + scope.qualify(name)
                        + "] has annotations, and Java has no method of that name. Give it a name of letters and digits");
                }
                if (!isInterface && file.is(member, METHOD_DECLARATION) && file.child(member, "body") == 0 && !has(member, "AbstractKeyword")) {
                    // an overload signature: what callers see of the method that follows it, which is the one the
                    // class writes, and which stands for every Java method of its name the class implements
                    continue;
                }
                if (file.is(member, "Constructor")) {
                    if (file.child(member, "body") == 0) {
                        // an overload signature, which is another constructor to Java where it leaves out parameters of the body
                        constructorSignatures.add(member);
                        continue;
                    }
                    Map<String, Object> defaults = new LinkedHashMap<>();
                    file.list(member, "parameters").forEach(parameter -> memberReader.initialValue(scope, defaults, parameter));
                    constructor = TypeScriptConstructors.withDefaults(memberReader.method(scope, member, "constructor", false, this::javaNames),
                        decorators.annotations(scope, declaration), defaults);
                    mark(file, scope.lines(), name + ".constructor", member);
                    TscDecoratorReader.documentCallable(file, scope.documentation(), name + ".constructor", member);
                    for (int statement : file.list(file.child(member, "body"), STATEMENTS)) {
                        int call = file.is(statement, "ExpressionStatement") ? file.child(statement, EXPRESSION) : 0;
                        if (file.is(call, "CallExpression") && file.is(file.child(call, EXPRESSION), "SuperKeyword")) {
                            List<SuperArgument> passed = new ArrayList<>();
                            for (int argument : file.list(call, "arguments")) {
                                passed.add(TscMemberReader.superArgument(file, argument, constructor));
                            }
                            superArguments.put(name, passed);
                        }
                    }
                } else if (file.is(member, METHOD_DECLARATION) || file.is(member, "MethodSignature")) {
                    int methodName = file.child(member, "name");
                    String text = isNameOfJava(methodName) ? file.text(methodName) : null;
                    if (text != null) {
                        Method parsed = memberReader.method(scope, member, text, !isHidden && isInterface, this::javaNames);
                        methods.add(isHidden ? TscMemberReader.asProtected(parsed) : parsed);
                        mark(file, scope.lines(), name + "." + text, methodName);
                        TscDecoratorReader.documentCallable(file, scope.documentation(), name + "." + text, member);
                    }
                } else if (isAccessor) {
                    // A property written as an accessor is a method to Java, named as Java names the getter or the
                    // setter of the property, which reads or writes the property of the JavaScript object
                    int accessorName = file.child(member, "name");
                    String text = isNameOfJava(accessorName) ? file.text(accessorName) : null;
                    if (text != null) {
                        boolean getter = file.is(member, "GetAccessor");
                        Method written = memberReader.method(scope, member, text, isInterface, this::javaNames);
                        TypeReference read = written.returnType();
                        String javaName = getter ? NameUtils.getterNameFor(text, read.name().equals("boolean") && !read.nullable()) : NameUtils.setterNameFor(text);
                        accessors.add(new Method(javaName, written.isStatic(), written.isAbstract(), List.of(), written.parameters(),
                            getter ? read : TypeReference.VOID, written.annotations(), isHidden, text));
                        mark(file, scope.lines(), name + "." + javaName, accessorName);
                        TscDecoratorReader.documentCallable(file, scope.documentation(), name + "." + javaName, member);
                    }
                }
            }
            for (Method accessor : accessors) {
                // a method the class writes under the name Java gives the accessor is the method of that name
                if (methods.stream().noneMatch(method -> method.name().equals(accessor.name()) && method.parameters().size() == accessor.parameters().size())) {
                    methods.add(accessor);
                }
            }
            List<Method> otherConstructors = new ArrayList<>();
            if (constructor != null && !isInterface) {
                Set<Integer> counts = new HashSet<>();
                constructorSignatures.forEach(signature -> counts.add(file.list(signature, "parameters").size()));
                constructor = TypeScriptConstructors.withOthers(constructor, counts, otherConstructors);
            }
            // a class with a method the framework provides is not complete without the framework
            boolean isAbstractClass = has(declaration, "AbstractKeyword") || methods.stream().anyMatch(method -> method.isAbstract() && !method.isStatic());
            TypeKind kind = isInterface ? TypeKind.INTERFACE : isAbstractClass ? TypeKind.ABSTRACT_CLASS : TypeKind.CLASS;
            return new Type(packageName, name, kind, types.typeParameters(scope, declaration), superclass, interfaces,
                isInterface ? TscDecoratorReader.shapeAnnotations(scope, name, decorators.annotations(scope, declaration)) : decorators.annotations(scope, declaration),
                constructor, methods, List.of(), isInterface ? Map.of() : memberReader.initialValues(scope, declaration),
                exportName(declaration, name), isInterface ? types.properties(scope, declaration, name) : memberReader.fields(scope, declaration), List.copyOf(otherConstructors));
        }

        /** The name a declaration is exported with: by its own modifiers, or by an export statement of the file. */
        private @Nullable String exportName(int declaration, String name) {
            if (has(declaration, "ExportKeyword")) {
                return has(declaration, "DefaultKeyword") ? "default" : name;
            }
            for (int statement : file.list(file.root(), STATEMENTS)) {
                if (file.is(statement, "ExportAssignment")) {
                    int expression = file.child(statement, EXPRESSION);
                    if (file.is(expression, IDENTIFIER) && name.equals(file.text(expression))) {
                        return "default";
                    }
                } else if (file.is(statement, "ExportDeclaration") && file.child(statement, "moduleSpecifier") == 0) {
                    for (int specifier : file.list(file.child(statement, "exportClause"), "elements")) {
                        int local = file.child(specifier, "propertyName");
                        int exported = file.child(specifier, "name");
                        if (name.equals(file.text(local != 0 ? local : exported))) {
                            return file.text(exported);
                        }
                    }
                }
            }
            return null;
        }

        /**
         * The names the file imports from Java. An import that says it is of a type only is left out, as the compiler
         * leaves it out of the JavaScript; one that is only used as a type is kept, since only the checker can tell.
         */
        private List<JavaImport> javaImports() {
            List<JavaImport> imports = new ArrayList<>();
            for (int statement : file.list(file.root(), STATEMENTS)) {
                String specifier = file.is(statement, "ImportDeclaration") ? file.text(file.child(statement, "moduleSpecifier")) : null;
                int clause = file.child(statement, "importClause");
                if (specifier == null || !specifier.startsWith(TscSymbolResolver.JAVA_SCHEME) || clause == 0 || ModuleMocks.isTypeOnly(file, clause)) {
                    continue;
                }
                for (int element : file.list(file.child(clause, "namedBindings"), "elements")) {
                    int imported = file.child(element, "propertyName");
                    String name = file.text(imported != 0 ? imported : file.child(element, "name"));
                    if (name != null && !ModuleMocks.isTypeOnly(file, element)) {
                        imports.add(new JavaImport(specifier.substring(TscSymbolResolver.JAVA_SCHEME.length()), name));
                    }
                }
            }
            return imports;
        }

        /** The variables of the module that a function assigns, other than the ones a function declares again. */
        private List<String> reassignedVariables() {
            Map<String, Integer> declared = new LinkedHashMap<>();
            for (int statement : file.list(file.root(), STATEMENTS)) {
                if (file.is(statement, "VariableStatement") && !TscDecoratorReader.isLoopLocal(file, statement)) {
                    // a variable whose documentation is tagged @LoopLocal is meant to have a value for each loop, as a
                    // field marked so is: a variable takes no decorator
                    for (int declaration : file.list(file.child(statement, "declarationList"), "declarations")) {
                        String name = file.is(file.child(declaration, "name"), IDENTIFIER) ? file.text(file.child(declaration, "name")) : null;
                        if (name != null && !annotationDeclarations.containsKey(name)) {
                            declared.put(name, declaration);
                        }
                    }
                }
            }
            if (declared.isEmpty()) {
                return List.of();
            }
            TypeScriptAssignments assignments = new TypeScriptAssignments(file, null);
            assignments.ofModule();
            List<String> reassigned = new ArrayList<>();
            declared.forEach((variable, declaration) -> {
                if (assignments.isReassigned(variable, declaration)) {
                    reassigned.add(variable);
                    // where it is declared, for the message about it
                    mark(file, scope.lines(), Module.VARIABLE + variable, declaration);
                }
            });
            return reassigned;
        }

        private Map<String, String> javaNames() {
            Map<String, String> names = javaNames;
            if (names == null) {
                names = TscDecoratorReader.javaNames(file);
                javaNames = names;
            }
            return names;
        }

        // Whether Java may have a method of the name of a member: not of one written as a text or computed, nor of one with a
        // character Java ignores, as the zero width non-joiner, which is another name to it
        private boolean isNameOfJava(int name) {
            String text = file.is(name, IDENTIFIER) ? file.text(name) : null;
            return text != null && text.codePoints().noneMatch(Character::isIdentifierIgnorable);
        }

        private boolean has(int declaration, String modifierKind) {
            return TscTypeReader.hasModifier(file, declaration, modifierKind);
        }
    }
}
