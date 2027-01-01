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
package io.micronaut.typescript.typings;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.TypeAnnotation;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Writes the ambient TypeScript declaration module ({@code .d.ts}) for each Java package in a {@link JavaApiModel}.
 */
@Internal
final class JavaModuleWriter {

    // names Java can give a constant and JavaScript cannot
    private static final Set<String> NOT_A_CONSTANT = Set.of("arguments", "await", "debugger", "delete", "eval", "export", "function", "in", "let", "typeof", "var",
        "with", "yield");

    private static final String EXPORT_FUNCTION = "export function ";
    private static final String EXPORT_INTERFACE = "export interface ";
    private static final String STATIC_PREFIX = "static ";
    private static final String METHOD = "METHOD";
    private static final String FIELD = "FIELD";
    private static final String PARAMETER = "PARAMETER";

    private final JavaApiModel model;
    private final String packageName;
    private final JavaTypeRenderer types;
    private final StringBuilder body = new StringBuilder();

    private JavaModuleWriter(JavaApiModel model, String packageName) {
        this.model = model;
        this.packageName = packageName;
        this.types = new JavaTypeRenderer(model, packageName);
    }

    static JavaApiTypings.Result writeAll(JavaApiModel model) {
        Map<String, List<String>> byPackage = new TreeMap<>();
        for (String name : model.classes().keySet()) {
            if (name.indexOf('$') < 0) {
                byPackage.computeIfAbsent(JavaApiModel.packageOf(name), ignored -> new ArrayList<>()).add(name);
            }
        }
        Map<String, String> files = new TreeMap<>();
        for (Map.Entry<String, List<String>> entry : byPackage.entrySet()) {
            JavaModuleWriter module = new JavaModuleWriter(model, entry.getKey());
            for (String name : entry.getValue()) {
                module.writeType(name, 1);
            }
            files.put("java/" + entry.getKey() + ".d.ts", module.finish());
        }
        return model.toResult(files, byPackage.size());
    }

    private void writeConstant(FieldModel field, String indent) {
        body.append(indent).append("export const ").append(field.fieldName().stringValue()).append(": ").append(fieldType(field, JavaApiModel.Scope.EMPTY)).append(";\n");
        model.incrementMembers();
    }

    private String fieldType(FieldModel field, JavaApiModel.Scope scope) {
        Signature signature = field.findAttribute(Attributes.signature())
            .map(attribute -> attribute.asTypeSignature())
            .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
        return types.type(signature, scope, JavaNullability.inside(field)) + (JavaNullability.isNullable(field) ? JavaApiModel.OR_NULL : "");
    }

    private String finish() {
        StringBuilder file = new StringBuilder();
        file.append("// Generated from the Java API on the class path. Do not edit.\n");
        file.append("declare module \"java:").append(packageName).append("\" {\n");
        types.appendImports(file);
        file.append(JavadocReader.overloads(body)).append("}\n");
        return file.toString();
    }

    private void writeType(String name, int depth) {
        ClassModel classModel = model.classModel(name);
        if (classModel == null) {
            return;
        }
        String simpleName = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
        String indent = "    ".repeat(depth);
        line(indent, model.documentation(name, ""));
        if (JavaApiModel.isAnnotation(classModel)) {
            writeAnnotation(classModel, simpleName, indent);
        } else {
            writeClass(classModel, name, simpleName, indent);
        }
        String value = JavaApiModel.SIMPLE_TYPES.get(name);
        // a class that is a value has no namespace to hold nested types
        List<String> nested = value != null && !value.equals(JavaApiModel.ANY) && !value.equals("void") ? List.of() : model.classes().keySet().stream()
            .filter(candidate -> candidate.startsWith(name + "$") && candidate.indexOf('$', name.length() + 1) < 0)
            .toList();
        // an annotation is a function, which has the constants it declares by the namespace too
        List<FieldModel> constants = JavaApiModel.isAnnotation(classModel) ? classModel.fields().stream()
            .filter(field -> field.flags().has(AccessFlag.PUBLIC) && !field.flags().has(AccessFlag.SYNTHETIC))
            .filter(field -> !NOT_A_CONSTANT.contains(field.fieldName().stringValue()) && JavaApiModel.isIdentifier(field.fieldName().stringValue()) && !model.hasClass(name + "$" + field.fieldName().stringValue()))
            .toList() : List.of();
        if (!nested.isEmpty() || !constants.isEmpty()) {
            body.append(indent).append("export namespace ").append(simpleName).append(" {\n");
            constants.forEach(field -> writeConstant(field, indent + "    "));
            nested.forEach(candidate -> writeType(candidate, depth + 1));
            body.append(indent).append("}\n");
        }
    }

    private void writeAnnotation(ClassModel classModel, String simpleName, String indent) {
        List<String> properties = new ArrayList<>();
        String value = null;
        for (MethodModel member : classModel.methods()) {
            if (!member.flags().has(AccessFlag.ABSTRACT)) {
                continue;
            }
            Signature type = MethodSignature.of(member.methodTypeSymbol()).result();
            String mapped = type instanceof Signature.ArrayTypeSig array
                ? JavaTypeRenderer.union(types.annotationMemberType(array.componentSignature())) + " | " + JavaTypeRenderer.arrayOf(types.annotationMemberType(array.componentSignature()))
                : types.annotationMemberType(type);
            boolean optional = member.findAttribute(Attributes.annotationDefault()).isPresent();
            String memberName = member.methodName().stringValue();
            properties.add(JavaApiModel.memberName(memberName) + (optional ? "?" : "") + ": " + mapped);
            if (memberName.equals("value")) {
                value = mapped;
            }
            model.incrementMembers();
        }
        Set<String> targets = targets(classModel);
        String decorator = decoratorType(targets);
        boolean bare = properties.stream().allMatch(property -> property.substring(0, property.indexOf(':')).endsWith("?"));
        if (bare) {
            // Applied as it is. A class cannot be told from a class given as the value, so an annotation whose
            // value is a class has to be called to be applied to one.
            String name = EXPORT_FUNCTION + simpleName;
            if (targets.contains("TYPE") && (value == null || !value.contains("JavaClass"))) {
                body.append(indent).append(name).append("<T extends ").append(types.helper("JavaDecoratorTarget")).append(">(target: T): void;\n");
            }
            if (targets.contains(METHOD)) {
                body.append(indent).append(name).append("(target: object, propertyKey: string | symbol, descriptor: ").append(types.helper("JavaPropertyDescriptor")).append("): void;\n");
            }
            if (targets.contains(FIELD)) {
                body.append(indent).append(name).append("(target: object, propertyKey: string | symbol): void;\n");
            }
            if (targets.contains(PARAMETER) || targets.contains(FIELD)) {
                body.append(indent).append(name).append("(target: object, propertyKey: ").append(targets.contains(PARAMETER) ? "string | symbol | undefined" : "undefined").append(", parameterIndex: number): void;\n");
            }
        }
        if (value != null) {
            body.append(indent).append(EXPORT_FUNCTION).append(simpleName).append("(value: ").append(value).append("): ").append(decorator).append(";\n");
        }
        boolean allOptional = properties.stream().allMatch(property -> property.substring(0, property.indexOf(':')).endsWith("?"));
        String argument = properties.isEmpty() ? "" : "members" + (allOptional ? "?" : "") + ": { " + String.join("; ", properties) + " }";
        body.append(indent).append(EXPORT_FUNCTION).append(simpleName).append("(").append(argument).append("): ").append(decorator).append(";\n");
    }

    private String decoratorType(Set<String> targets) {
        List<String> decorators = new ArrayList<>();
        for (String target : targets) {
            decorators.add(types.helper(switch (target) {
                case "TYPE" -> "JavaClassDecorator";
                case METHOD -> "JavaMethodDecorator";
                case FIELD -> targets.contains(PARAMETER) ? "JavaPropertyDecorator" : "JavaFieldDecorator";
                default -> "JavaParameterDecorator";
            }));
        }
        return String.join(" & ", decorators);
    }

    /** What the annotation may be applied to, of the places a decorator can sit on. */
    private Set<String> targets(ClassModel classModel) {
        Set<String> targets = new LinkedHashSet<>();
        for (Annotation annotation : classModel.findAttribute(Attributes.runtimeVisibleAnnotations()).map(a -> a.annotations()).orElse(List.of())) {
            if (annotation.className().stringValue().equals(JavaApiModel.TARGET)) {
                for (AnnotationElement element : annotation.elements()) {
                    if (element.value() instanceof AnnotationValue.OfArray array) {
                        for (AnnotationValue target : array.values()) {
                            if (target instanceof AnnotationValue.OfEnum constant) {
                                String elementType = constant.constantName().stringValue();
                                // not a constructor or a type use: no decorator can sit there
                                if (Set.of("TYPE", METHOD, FIELD, PARAMETER).contains(elementType)) {
                                    targets.add(elementType);
                                } else if (elementType.equals("ANNOTATION_TYPE")) {
                                    // an annotation is declared by a class of its members, which carries what
                                    // Java writes on the annotation type
                                    targets.add("TYPE");
                                }
                            }
                        }
                    }
                }
            }
        }
        if (targets.isEmpty()) {
            targets.addAll(List.of("TYPE", METHOD, FIELD, PARAMETER));
        }
        if (JavaApiModel.MEMBER_ANNOTATIONS.contains(classModel.thisClass().asInternalName())) {
            // a member of an annotation is a method in Java, and a property of the class that declares it in TypeScript
            targets.add(FIELD);
        }
        return targets;
    }

    // A class whose objects are values to TypeScript, a string or a number: java.lang.String, Long. Its name is
    // the type of the value, and the class itself is a java.lang.Class of that value with the static members of
    // the Java class. So find("name", String) gives an optional of string, and Long.TYPE and Long.max are there.
    private void writeValueClass(ClassModel classModel, String name, String simpleName, String value, String indent) {
        String valueType = value.equals("int") || value.equals("long") ? types.helper(value) : value;
        body.append(indent).append("export type ").append(simpleName).append(" = ").append(valueType).append(";\n");
        body.append(indent).append("export const ").append(simpleName).append(": ").append(types.helper("JavaClass")).append('<').append(valueType).append("> & {\n");
        writeStatics(classModel, name, "", indent + "    ");
        body.append(indent).append("};\n");
    }

    // A type of the JDK that has a helper type, java.util.Set, is the helper type where a source imports it by
    // its name, since that is what the Java API returns: Set.of() is a JavaSet, and so is a Set. The
    // class has the static members of the Java type and no members of its own, and its objects are the helper
    // type, so value instanceof Set narrows to it, and a namespace of the name holds what the type nests: Map.Entry.
    private void writeHelperClass(ClassModel classModel, String name, String simpleName, JavaApiModel.HelperType helperType, String indent) {
        List<Signature.TypeParam> parameters = JavaApiModel.typeParametersOf(classModel);
        String typeParameters = types.typeParameters(classModel, parameters, JavaApiModel.Scope.EMPTY.with(parameters));
        List<String> names = parameters.stream().map(Signature.TypeParam::identifier).toList();
        String arguments = names.isEmpty() ? "" : "<" + String.join(", ", names) + ">";
        body.append(indent).append("export abstract class ").append(simpleName).append(typeParameters).append(" {\n");
        body.append(indent).append("    private constructor();\n");
        writeStatics(classModel, name, STATIC_PREFIX, indent + "    ");
        body.append(indent).append("}\n");
        body.append(indent).append(EXPORT_INTERFACE).append(simpleName).append(typeParameters).append(" extends ")
            .append(types.helper(helperType.name())).append(arguments).append(" {}\n");
    }

    // The public static fields and methods of a class, each prefixed as given
    private void writeStatics(ClassModel classModel, String name, String prefix, String inner) {
        Set<String> methodNames = new TreeSet<>();
        List<JavaApiModel.Member> methods = new ArrayList<>();
        Set<String> keys = new TreeSet<>();
        for (JavaApiModel.Member member : membersOf(classModel, name, JavaApiModel.Scope.EMPTY)) {
            if (member.isStatic() && !member.isProtected() && keys.add(member.key())) {
                methods.add(member);
                methodNames.add(member.name());
            }
        }
        for (FieldModel field : classModel.fields()) {
            String fieldName = field.fieldName().stringValue();
            if (!field.flags().has(AccessFlag.PUBLIC) || !field.flags().has(AccessFlag.STATIC) || field.flags().has(AccessFlag.SYNTHETIC)
                || methodNames.contains(fieldName)) {
                continue;
            }
            body.append(inner).append(prefix).append("readonly ").append(JavaApiModel.memberName(fieldName)).append(": ").append(fieldType(field, JavaApiModel.Scope.EMPTY)).append(";\n");
            model.incrementMembers();
        }
        for (JavaApiModel.Member member : model.mostSpecificFirst(methods)) {
            line(inner, member.documentation());
            body.append(inner).append(prefix).append(member.render().substring(STATIC_PREFIX.length())).append('\n');
            model.incrementMembers();
        }
    }

    private void writeClass(ClassModel classModel, String name, String simpleName, String indent) {
        String value = JavaApiModel.SIMPLE_TYPES.get(name);
        if (value != null && !value.equals(JavaApiModel.ANY) && !value.equals("void")) {
            writeValueClass(classModel, name, simpleName, value, indent);
            return;
        }
        JavaApiModel.HelperType helperType = JavaApiModel.HELPER_TYPES.get(name);
        // a class that can be created, CompletableFuture, stays a class, which has its constructors
        if (helperType != null && helperType.typeArguments() == JavaApiModel.typeParametersOf(classModel).size()
            && (classModel.flags().has(AccessFlag.INTERFACE) || classModel.flags().has(AccessFlag.ABSTRACT) || !JavaApiModel.canBeCreated(classModel))) {
            writeHelperClass(classModel, name, simpleName, helperType, indent);
            return;
        }
        JavaApiModel.Scope scope = JavaApiModel.Scope.EMPTY.with(JavaApiModel.typeParametersOf(classModel));
        String typeParameters = types.typeParameters(classModel, JavaApiModel.typeParametersOf(classModel), scope);
        boolean isInterface = classModel.flags().has(AccessFlag.INTERFACE);
        boolean isEnum = classModel.flags().has(AccessFlag.ENUM);
        String inner = indent + "    ";

        // The methods this type declares, then the overloads it inherits for the same names: TypeScript replaces
        // the inherited overloads of a name the subtype declares, where Java adds to them
        Map<String, JavaApiModel.Member> declared = new LinkedHashMap<>();
        Set<String> declaredMethodNames = new TreeSet<>();
        for (JavaApiModel.Member member : membersOf(classModel, name, scope)) {
            declared.putIfAbsent(member.key(), member);
            if (!member.isStatic()) {
                declaredMethodNames.add(member.name());
            }
        }
        // and those of the classes it extends that are not declared, which are its own to TypeScript
        Above above = above(classModel, scope);
        for (JavaApiModel.Member member : above.members()) {
            declared.putIfAbsent(member.key(), member);
            declaredMethodNames.add(member.name());
        }
        Map<String, Set<Integer>> origins = new TreeMap<>();
        List<JavaApiModel.Member> inherited = new ArrayList<>();
        List<Supertype> supertypes = above.supertypes();
        for (int i = 0; i < supertypes.size(); i++) {
            List<JavaApiModel.Member> fromSupertype = new ArrayList<>();
            collectInherited(supertypes.get(i).type(), supertypes.get(i).scope(), fromSupertype, new TreeSet<>());
            for (JavaApiModel.Member member : fromSupertype) {
                origins.computeIfAbsent(member.name(), ignored -> new TreeSet<>()).add(i);
                inherited.add(member);
            }
        }
        for (JavaApiModel.Member member : inherited) {
            // also where two supertypes declare the name, which TypeScript only accepts if the subtype settles it
            if (declaredMethodNames.contains(member.name()) || origins.getOrDefault(member.name(), Set.of()).size() > 1) {
                JavaApiModel.Member existing = declared.get(member.key());
                if (existing == null || (!existing.declaringType().equals(name) && model.isMoreSpecific(member, existing))) {
                    declared.put(member.key(), member);
                }
            }
        }
        // A method that overrides one with type parameters of its own may leave them out in Java, which TypeScript refuses
        // where the other returns one of them. It compares methods that way only where both have one signature, and
        // takes the type parameters for any where one has more: such a method is declared twice.
        Set<String> generic = new HashSet<>();
        for (JavaApiModel.Member member : inherited) {
            if (member.returnsTypeParameter()) {
                generic.add(member.key());
            }
        }
        // A method that overrides one that does not block keeps the return type it overrides, as TypeScript requires
        Set<String> plain = new TreeSet<>();
        for (JavaApiModel.Member member : inherited) {
            if (!member.blocking()) {
                plain.add(member.key());
            }
        }
        declared.replaceAll((key, member) -> member.blocking() && plain.contains(key) ? member.notBlocking() : member);
        // and one that may return null where the method it overrides does not returns what that one does, since
        // TypeScript refuses the wider type: getMessage() of an exception, which Throwable declares without the mark
        Set<String> notNull = new TreeSet<>();
        for (JavaApiModel.Member member : inherited) {
            if (!member.returns().endsWith(JavaApiModel.OR_NULL)) {
                notNull.add(member.key());
            }
        }
        declared.replaceAll((key, member) -> member.returns().endsWith(JavaApiModel.OR_NULL) && notNull.contains(key) ? member.notNull() : member);
        // and one that overrides a method marked as giving one result gives one result too
        Set<String> single = new TreeSet<>();
        for (JavaApiModel.Member member : inherited) {
            if (member.returns().startsWith(JavaApiModel.SINGLE_PUBLISHER_OF)) {
                single.add(member.key());
            }
        }
        declared.replaceAll((key, member) -> member.returns().startsWith(JavaApiModel.PUBLISHER_OF) && single.contains(key) ? types.single(member) : member);
        // The overloads of a name are all public or all protected to TypeScript. Where Java has both, or a subtype
        // makes public what it inherits as protected, the name is public.
        Set<String> publicNames = new TreeSet<>();
        for (JavaApiModel.Member member : declared.values()) {
            if (!member.isProtected()) {
                publicNames.add((member.isStatic() ? STATIC_PREFIX : "") + member.name());
            }
        }
        declared.replaceAll((key, member) -> member.isProtected() && publicNames.contains((member.isStatic() ? STATIC_PREFIX : "") + member.name()) ? member.asPublic() : member);

        body.append(indent).append("export ").append(isInterface || classModel.flags().has(AccessFlag.ABSTRACT) ? "abstract " : "")
            .append("class ").append(simpleName).append(typeParameters).append(" {\n");
        Set<String> methodNames = new TreeSet<>();
        declared.values().forEach(member -> methodNames.add((member.isStatic() ? STATIC_PREFIX : "") + member.name()));
        for (FieldModel field : classModel.fields()) {
            if (!field.flags().has(AccessFlag.PUBLIC) || field.flags().has(AccessFlag.SYNTHETIC)) {
                continue;
            }
            boolean isStatic = field.flags().has(AccessFlag.STATIC);
            String fieldName = field.fieldName().stringValue();
            if (methodNames.contains((isStatic ? STATIC_PREFIX : "") + fieldName) || model.hasClass(name + "$" + fieldName)) {
                continue;
            }
            String fieldType = fieldType(field, isStatic ? JavaApiModel.Scope.EMPTY : scope);
            body.append(inner).append(isStatic ? STATIC_PREFIX : "").append(field.flags().has(AccessFlag.FINAL) ? "readonly " : "")
                .append(JavaApiModel.memberName(fieldName)).append(": ").append(fieldType).append(";\n");
            model.incrementMembers();
        }
        boolean constructible = false;
        if (!isInterface && !isEnum && !classModel.flags().has(AccessFlag.ABSTRACT)) {
            Set<String> constructors = new LinkedHashSet<>();
            for (MethodModel method : classModel.methods()) {
                if (method.methodName().equalsString("<init>") && method.flags().has(AccessFlag.PUBLIC)) {
                    String constructor = types.parameters(method, JavaApiModel.signature(method), scope, null);
                    if (constructor != null) {
                        constructors.add(constructor);
                    }
                }
            }
            for (String constructor : constructors) {
                body.append(inner).append("constructor(").append(constructor).append(");\n");
                model.incrementMembers();
                constructible = true;
            }
        }
        if (!constructible) {
            // A class that cannot be created with new can still be extended: it has the constructors a subclass
            // may call, which are protected to TypeScript whatever they are to Java
            Set<String> forSubclasses = new LinkedHashSet<>();
            if (!isInterface && !isEnum && !classModel.flags().has(AccessFlag.FINAL)) {
                for (MethodModel method : classModel.methods()) {
                    if (method.methodName().equalsString("<init>") && (method.flags().has(AccessFlag.PUBLIC) || method.flags().has(AccessFlag.PROTECTED))) {
                        String constructor = types.parameters(method, JavaApiModel.signature(method), scope, null);
                        if (constructor != null) {
                            forSubclasses.add(constructor);
                        }
                    }
                }
            }
            if (forSubclasses.isEmpty()) {
                body.append(inner).append("private constructor();\n");
            }
            for (String constructor : forSubclasses) {
                body.append(inner).append("protected constructor(").append(constructor).append(");\n");
            }
        }
        if (isEnum) {
            body.append(inner).append("name(): string;\n").append(inner).append("ordinal(): ").append(types.helper("int")).append(";\n");
        }
        for (JavaApiModel.Member member : model.mostSpecificFirst(declared.values())) {
            line(inner, member.documentation());
            body.append(inner).append(member.render()).append('\n');
            model.incrementMembers();
            if (member.typeParameters().isEmpty() && generic.contains(member.key())) {
                body.append(inner).append(member.render()).append('\n');
            }
        }
        body.append(indent).append("}\n");

        List<String> heritage = new ArrayList<>();
        for (Supertype extended : supertypes) {
            Signature.ClassTypeSig supertype = extended.type();
            String supertypeName = JavaApiModel.binaryName(supertype);
            ClassModel referenced = model.classModel(supertypeName);
            if (JavaApiModel.SIMPLE_TYPES.containsKey(supertypeName)) {
                // a value of TypeScript, which nothing extends
                continue;
            }
            if (referenced != null && !JavaApiModel.isAnnotation(referenced) && !supertypeName.equals(name)) {
                heritage.add(types.classType(supertype, extended.scope()));
            } else if (supertypeName.equals("org.reactivestreams.Publisher") || JavaApiModel.COLLECTIONS.contains(supertypeName)) {
                // a type that is a publisher is iterated as one, and a collection of the JDK is the helper type of
                // its kind: an ArrayList is a JavaList, indexed and iterated as an array, where a method takes one
                heritage.add(types.type(supertype, extended.scope()));
            }
        }
        if (name.equals("java.lang.Throwable")) {
            // a Java exception that TypeScript catches is an Error of JavaScript too, with its message, the name
            // of its class and a stack: so the compiler knows of e.message where e is narrowed to a Java class
            heritage.add("globalThis.Error");
        }
        if (!heritage.isEmpty()) {
            // Heritage goes on an interface that merges with the class, which lets a class extend several types
            body.append(indent).append(EXPORT_INTERFACE).append(simpleName).append(typeParameters)
                .append(" extends ").append(String.join(", ", heritage)).append(" {}\n");
        }
        if (isInterface) {
            writeRequired(classModel, name, simpleName, typeParameters, membersOf(classModel, name, scope), inherited, indent);
        }
    }

    /** Collects the instance methods of a supertype and of its supertypes, written for the subtype's scope. */
    private void collectInherited(Signature.ClassTypeSig supertype, JavaApiModel.Scope scope, List<JavaApiModel.Member> into, Set<String> visited) {
        String name = JavaApiModel.binaryName(supertype);
        // A collection of the JDK is its helper type, which is not declared, but a method a subtype declares
        // replaces the methods of its name: Queue.remove() would hide remove(Object) of Collection
        ClassModel classModel = model.hasClass(name) ? model.classModel(name) : JavaApiModel.HELPER_TYPES.containsKey(name) ? model.jdkModel(name) : null;
        // the methods of Object are not those of an interface, which names it as its superclass in its class file: a
        // class that implements it would have to write them where a source imports Object
        if (classModel == null || JavaApiModel.isAnnotation(classModel) || name.equals(JavaApiModel.OBJECT) || !visited.add(name)) {
            return;
        }
        JavaApiModel.Scope supertypeScope = scopeOf(classModel, supertype, scope);
        for (JavaApiModel.Member member : membersOf(classModel, name, supertypeScope)) {
            if (!member.isStatic()) {
                into.add(member);
            }
        }
        Above above = above(classModel, supertypeScope);
        into.addAll(above.members());
        for (Supertype next : above.supertypes()) {
            collectInherited(next.type(), next.scope(), into, visited);
        }
    }

    // The type variables of a supertype stand for the arguments the subtype gives them
    private JavaApiModel.Scope scopeOf(ClassModel classModel, Signature.ClassTypeSig supertype, JavaApiModel.Scope scope) {
        Map<String, String> variables = new LinkedHashMap<>();
        List<Signature.TypeParam> parameters = JavaApiModel.typeParametersOf(classModel);
        List<Signature.TypeArg> arguments = supertype.typeArgs();
        for (int i = 0; i < parameters.size(); i++) {
            variables.put(parameters.get(i).identifier(), i < arguments.size() ? types.typeArgument(arguments.get(i), scope) : JavaApiModel.ANY);
        }
        return new JavaApiModel.Scope(variables);
    }

    // The supertypes of a type that are not hidden, with the instance methods of the hidden ones on the way to them
    private Above above(ClassModel classModel, JavaApiModel.Scope scope) {
        Above above = new Above(new ArrayList<>(), new ArrayList<>());
        collectAbove(classModel, scope, new HashSet<>(), above, new HashSet<>());
        return above;
    }

    private void collectAbove(ClassModel classModel, JavaApiModel.Scope scope, Set<String> bridged, Above into, Set<String> visited) {
        // A public class has a bridge for each method of a class that is not public, for reflection to call it by. One
        // without a bridge, as a final one is, cannot be called from TypeScript
        for (MethodModel method : classModel.methods()) {
            if (method.flags().has(AccessFlag.BRIDGE)) {
                bridged.add(JavaApiModel.overrideKey(method));
            }
        }
        for (Signature.ClassTypeSig supertype : JavaApiModel.supertypes(classModel)) {
            String name = JavaApiModel.binaryName(supertype);
            ClassModel hidden = model.hiddenModel(name);
            if (hidden == null) {
                into.supertypes().add(new Supertype(supertype, scope));
            } else if (visited.add(name)) {
                JavaApiModel.Scope hiddenScope = scopeOf(hidden, supertype, scope);
                for (JavaApiModel.Member member : membersOf(hidden, name, hiddenScope)) {
                    if (!member.isStatic() && (hidden.flags().has(AccessFlag.PUBLIC) || bridged.contains(member.overrideKey()))) {
                        into.members().add(member);
                    }
                }
                collectAbove(hidden, hiddenScope, bridged, into, visited);
            }
        }
    }

    /**
     * Writes the type a TypeScript class implements in place of a Java interface that has default methods: the
     * methods the class has to write, and none of those the interface or one it extends gives a body. It is
     * declared beside the interface as {@code Interface.Required}, or {@code Interface.Required$} where the
     * interface has a nested type named {@code Required}. An interface without default methods has
     * none, since a class implements it as it is, unless a method returns a collection, a class, a future, a publisher of
     * one result or an interface that has the type: what implements it may return the collection or a class of TypeScript, be
     * {@code async}, or return what implements the type of the interface it returns, which only the type it
     * implements in place of the interface says.
     */
    private void writeRequired(ClassModel classModel, String name, String simpleName, String typeParameters,
                               List<JavaApiModel.Member> own, List<JavaApiModel.Member> inherited, String indent) {
        if (!model.hasRequired(name)) {
            return;
        }
        Set<String> implemented = new TreeSet<>();
        model.implementedBy(classModel, new TreeSet<>(), implemented);
        // what every object has, which an interface may declare again without a body
        implemented.addAll(JavaApiModel.OBJECT_METHODS);
        // a method that overrides one marked as giving one result gives one result too
        Set<String> single = new TreeSet<>();
        for (JavaApiModel.Member member : inherited) {
            if (member.returns().startsWith(JavaApiModel.SINGLE_PUBLISHER_OF)) {
                single.add(member.key());
            }
        }
        Map<String, JavaApiModel.Member> required = new LinkedHashMap<>();
        for (List<JavaApiModel.Member> members : List.of(own, inherited)) {
            for (JavaApiModel.Member member : members) {
                if (!member.isStatic() && member.isAbstract() && !implemented.contains(member.overrideKey())) {
                    required.putIfAbsent(member.overrideKey(), member.returns().startsWith(JavaApiModel.PUBLISHER_OF) && single.contains(member.key())
                        ? types.single(member) : member);
                }
            }
        }
        String inner = indent + "    ";
        body.append(indent).append("export namespace ").append(simpleName).append(" {\n");
        body.append(inner).append("/** What a class that implements ").append(simpleName).append(" has to write: the methods without a default. */\n");
        body.append(inner).append(EXPORT_INTERFACE).append(model.requiredName(name)).append(typeParameters).append(" {\n");
        for (JavaApiModel.Member member : required.values()) {
            body.append(inner).append("    ").append(member.implementable().render()).append('\n');
        }
        body.append(inner).append("}\n").append(indent).append("}\n");
    }

    private List<JavaApiModel.Member> membersOf(ClassModel classModel, String name, JavaApiModel.Scope scope) {
        List<MethodModel> methods = new ArrayList<>();
        // a class that can be extended also has its protected methods, for the class that extends it
        boolean extensible = !classModel.flags().has(AccessFlag.INTERFACE) && !classModel.flags().has(AccessFlag.FINAL);
        for (MethodModel method : classModel.methods()) {
            String methodName = method.methodName().stringValue();
            if (!methodName.startsWith("<") && (method.flags().has(AccessFlag.PUBLIC) || extensible && method.flags().has(AccessFlag.PROTECTED))
                && !method.flags().has(AccessFlag.SYNTHETIC) && !method.flags().has(AccessFlag.BRIDGE)) {
                methods.add(method);
            }
        }
        Map<MethodModel, boolean[]> refused = functionsRefused(methods);
        boolean blockingType = JavaApiModel.hasAnnotation(classModel, JavaApiModel.BLOCKING);
        List<JavaApiModel.Member> result = new ArrayList<>();
        for (MethodModel method : methods) {
            String methodName = method.methodName().stringValue();
            boolean isStatic = method.flags().has(AccessFlag.STATIC);
            MethodSignature signature = JavaApiModel.signature(method);
            JavaApiModel.Scope methodScope = (isStatic ? JavaApiModel.Scope.EMPTY : scope).with(signature.typeParameters());
            String returns = types.type(signature.result(), methodScope, JavaNullability.inside(method, TypeAnnotation.TargetType.METHOD_RETURN, -1));
            if (JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_RETURN, -1) && !returns.equals("void") && !returns.equals(JavaApiModel.ANY)) {
                returns = returns + JavaApiModel.OR_NULL;
            }
            String returnClass = signature.result() instanceof Signature.ClassTypeSig classType ? JavaApiModel.binaryName(classType) : null;
            String parameters = types.parameters(method, signature, methodScope, refused.get(method));
            String overload = name + "." + methodName + method.methodTypeSymbol().displayDescriptor();
            if (parameters == null) {
                model.addLeftOut(overload);
                continue;
            }
            if (refused.containsKey(method)) {
                model.addNarrowed(overload);
            }
            JavaApiModel.Member member = new JavaApiModel.Member(name, methodName, isStatic, types.typeParameters(method, signature.typeParameters(), methodScope),
                parameters, returns, returnClass, model.documentation(name, method), !isStatic && (blockingType || JavaApiModel.isBlocking(method)),
                method.flags().has(AccessFlag.ABSTRACT), JavaApiModel.overrideKey(method), method.flags().has(AccessFlag.PROTECTED),
                types.alsoReturned(method, signature.result(), returns, methodScope));
            result.add(!isStatic && returns.startsWith(JavaApiModel.PUBLISHER_OF) && JavaApiModel.isMarked(method, JavaApiModel.SINGLE_RESULT) ? types.single(member) : member);
        }
        return result;
    }

    // Finds the parameters that must not be offered a function: those of an overload that differs from another
    // in that one parameter only, where GraalJS would give the function to the other overload or to neither.
    private Map<MethodModel, boolean[]> functionsRefused(List<MethodModel> methods) {
        Map<MethodModel, boolean[]> refused = new IdentityHashMap<>();
        List<MethodModel[]> firstOfTwo = new ArrayList<>();
        for (int i = 0; i < methods.size(); i++) {
            for (int j = i + 1; j < methods.size(); j++) {
                MethodModel first = methods.get(i);
                MethodModel second = methods.get(j);
                MethodTypeDesc firstType = first.methodTypeSymbol();
                MethodTypeDesc secondType = second.methodTypeSymbol();
                int count = firstType.parameterCount();
                if (count == 0 || count != secondType.parameterCount() || !first.methodName().equalsString(second.methodName().stringValue())
                    || first.flags().has(AccessFlag.STATIC) != second.flags().has(AccessFlag.STATIC)
                    || JavaApiModel.signature(first).arguments().size() != count || JavaApiModel.signature(second).arguments().size() != count) {
                    continue;
                }
                int position = -1;
                int differences = 0;
                for (int parameter = 0; parameter < count; parameter++) {
                    if (!firstType.parameterType(parameter).equals(secondType.parameterType(parameter))) {
                        position = parameter;
                        differences++;
                    }
                }
                if (differences != 1) {
                    // the same parameters, or another parameter that tells the two apart
                    continue;
                }
                JavaApiModel.ParameterKind firstKind = model.kind(JavaApiModel.signature(first).arguments().get(position));
                JavaApiModel.ParameterKind secondKind = model.kind(JavaApiModel.signature(second).arguments().get(position));
                boolean firstTakesFunction = firstKind == JavaApiModel.ParameterKind.FUNCTION || firstKind == JavaApiModel.ParameterKind.FUNCTIONAL;
                boolean secondTakesFunction = secondKind == JavaApiModel.ParameterKind.FUNCTION || secondKind == JavaApiModel.ParameterKind.FUNCTIONAL;
                if (firstKind == JavaApiModel.ParameterKind.FUNCTIONAL && secondKind == JavaApiModel.ParameterKind.FUNCTIONAL) {
                    int firstArity = model.arity(JavaApiModel.signature(first).arguments().get(position));
                    int secondArity = model.arity(JavaApiModel.signature(second).arguments().get(position));
                    if (firstArity >= 0 && secondArity >= 0 && firstArity != secondArity) {
                        // the run time gives a function to the interface whose method takes as many parameters
                        // as the function declares: both overloads take one, the one of fewer parameters first,
                        // as the compiler takes the first that fits
                        if (firstArity > secondArity) {
                            firstOfTwo.add(new MethodModel[] {second, first});
                        }
                        continue;
                    }
                }
                // java.util.function.Function wins a function from another functional interface, and two other
                // functional interfaces are an ambiguity GraalJS reports as an error. A map takes no function: the
                // run time copies an object or a Map of JavaScript where Java takes one, and the function goes to
                // the overload that takes a function
                if (firstKind == JavaApiModel.ParameterKind.MAP && secondTakesFunction || secondKind == JavaApiModel.ParameterKind.MAP && firstTakesFunction) {
                    // the compiler gives a function its parameter types from the first overload that fits, which
                    // a map would be: the overload that takes a function comes first
                    firstOfTwo.add(firstKind == JavaApiModel.ParameterKind.MAP ? new MethodModel[] {second, first} : new MethodModel[] {first, second});
                    continue;
                }
                if (secondTakesFunction && firstKind.compareTo(secondKind) <= 0 && firstTakesFunction) {
                    refused.computeIfAbsent(second, ignored -> new boolean[count])[position] = true;
                }
                if (firstTakesFunction && secondKind.compareTo(firstKind) <= 0 && secondTakesFunction) {
                    refused.computeIfAbsent(first, ignored -> new boolean[count])[position] = true;
                }
            }
        }
        for (MethodModel[] pair : firstOfTwo) {
            // the overload the compiler should try first, then the other
            int earlier = methods.indexOf(pair[0]);
            int later = methods.indexOf(pair[1]);
            if (earlier > later) {
                methods.add(later, methods.remove(earlier));
            }
        }
        return refused;
    }

    private void line(String indent, @Nullable String documentation) {
        JavadocReader.comment(body, indent, documentation);
    }

    // A supertype as the type that extends it names it, with what the type variables in its name stand for
    private record Supertype(Signature.ClassTypeSig type, JavaApiModel.Scope scope) {
    }

    private record Above(List<Supertype> supertypes, List<JavaApiModel.Member> members) {
    }
}
