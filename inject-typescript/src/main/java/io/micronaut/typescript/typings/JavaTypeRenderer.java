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

import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Renders Java types, type parameters, method parameters, and functional interface signatures into TypeScript
 * expressions for one ambient module, tracking the module's helper and cross-package imports.
 */
@Internal
final class JavaTypeRenderer {

    private final JavaApiModel model;
    private final String packageName;
    private final Set<String> helperImports = new TreeSet<>();
    /** Imported top-level types by qualified name, with the local name of each. */
    private final Map<String, String> imports = new TreeMap<>();
    private final Set<String> localNames = new TreeSet<>();
    // the simple names of every type of the package, nested ones among them: ClassTypeDef.JavaClass of
    // sourcegen hides the helper type JavaClass inside its namespace, so the helper is imported by another name
    private final Set<String> declaredNames = new TreeSet<>();
    private int functionDepth;

    JavaTypeRenderer(JavaApiModel model, String packageName) {
        this.model = model;
        this.packageName = packageName;
        for (String name : model.classes().keySet()) {
            if (JavaApiModel.packageOf(name).equals(packageName)) {
                String simpleName = packageName.isEmpty() ? name : name.substring(packageName.length() + 1);
                if (simpleName.indexOf('$') < 0) {
                    localNames.add(simpleName);
                }
                declaredNames.addAll(List.of(simpleName.split("\\$")));
            }
        }
    }

    void appendImports(StringBuilder file) {
        if (!helperImports.isEmpty()) {
            List<String> names = helperImports.stream()
                .map(name -> declaredNames.contains(name) ? name + " as " + JavaApiModel.HELPER_ALIAS + name : name)
                .toList();
            file.append("    import type { ").append(String.join(", ", names)).append(" } from \"").append(JavaApiTypings.HELPER_MODULE).append("\";\n");
        }
        Map<String, List<String>> byPackage = new TreeMap<>();
        imports.forEach((qualified, local) -> {
            String simple = qualified.substring(qualified.lastIndexOf('.') + 1);
            byPackage.computeIfAbsent(JavaApiModel.packageOf(qualified), ignored -> new ArrayList<>())
                .add(simple.equals(local) ? simple : simple + " as " + local);
        });
        byPackage.forEach((from, names) -> file.append("    import type { ").append(String.join(", ", names)).append(" } from \"java:").append(from).append("\";\n"));
    }

    String helper(String name) {
        helperImports.add(name);
        return declaredNames.contains(name) ? JavaApiModel.HELPER_ALIAS + name : name;
    }

    JavaApiModel.Member single(JavaApiModel.Member member) {
        helperImports.add(JavaApiModel.SINGLE_PUBLISHER_OF.substring(0, JavaApiModel.SINGLE_PUBLISHER_OF.length() - 1));
        return member.single();
    }

    String annotationMemberType(Signature type) {
        if (type instanceof Signature.ClassTypeSig classType) {
            String name = JavaApiModel.binaryName(classType);
            if (name.equals("java.lang.Class")) {
                // a class of the application is given as it is, a Java class as its declaration
                return helper("JavaClassLiteral");
            }
            ClassModel referenced = model.classModel(name);
            if (referenced != null && JavaApiModel.isAnnotation(referenced)) {
                return JavaApiModel.ANY;
            }
        }
        return type(type, JavaApiModel.Scope.EMPTY);
    }

    // What a class that implements a method may return beside what Java declares: what implements the Required type
    // of the interface it returns, a class of TypeScript or a Java type it imports where it returns a class, and a
    // function where that interface is functional, which an abstract method only is given, since a class writes no other
    @Nullable String alsoReturned(MethodModel method, Signature result, String returns, JavaApiModel.Scope scope) {
        if (result instanceof Signature.ClassTypeSig type && JavaApiModel.CLASS_TYPE.equals(JavaApiModel.binaryName(type))
            && returns.startsWith(JavaApiModel.CLASS_OF) && method.flags().has(AccessFlag.ABSTRACT)) {
            return helper("JavaClassOf") + returns.substring(JavaApiModel.CLASS_OF.length() - 1, returns.lastIndexOf('>') + 1);
        }
        JavaNullability.Inside nullable = JavaNullability.inside(method, TypeAnnotation.TargetType.METHOD_RETURN, -1);
        String required = requiredReturn(result, scope, nullable);
        JavaApiModel.ParameterKind resultKind = model.kind(result);
        boolean functional = resultKind == JavaApiModel.ParameterKind.FUNCTIONAL || resultKind == JavaApiModel.ParameterKind.FUNCTION;
        if (!functional || !(result instanceof Signature.ClassTypeSig returned) || !method.flags().has(AccessFlag.ABSTRACT) || method.flags().has(AccessFlag.STATIC) || returns.equals(JavaApiModel.ANY)) {
            return required;
        }
        String function = functionType(returned, scope, nullable);
        if (function == null) {
            return required;
        }
        return (required == null ? "" : required + " | ") + "(" + function + ")";
    }

    // The parameters, or null if the method is only reachable with a function GraalJS gives to another overload
    @Nullable String parameters(MethodModel method, MethodSignature signature, JavaApiModel.Scope scope, boolean @Nullable [] functionRefused) {
        List<Signature> arguments = signature.arguments();
        List<String> names = method.findAttribute(Attributes.methodParameters())
            .map(attribute -> attribute.parameters().stream()
                // the parameters the compiler adds, such as the enclosing instance, are not in the signature
                .filter(parameter -> !parameter.has(AccessFlag.SYNTHETIC) && !parameter.has(AccessFlag.MANDATED))
                .map(MethodParameterInfo::name)
                .map(parameterName -> parameterName.map(utf8 -> utf8.stringValue()).orElse(""))
                .toList())
            .orElse(List.of());
        boolean varargs = method.flags().has(AccessFlag.VARARGS);
        List<String> parameters = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            String parameterName = names.size() == arguments.size() && JavaApiModel.isIdentifier(names.get(i)) ? JavaApiModel.parameterName(names.get(i)) : "arg" + i;
            JavaNullability.Inside nullable = JavaNullability.inside(method, TypeAnnotation.TargetType.METHOD_FORMAL_PARAMETER, i);
            String parameterType = type(arguments.get(i), scope, nullable);
            boolean rest = varargs && i == arguments.size() - 1 && arguments.get(i) instanceof Signature.ArrayTypeSig;
            JavaApiModel.ParameterKind kind = model.kind(arguments.get(i));
            if ((kind == JavaApiModel.ParameterKind.FUNCTION || kind == JavaApiModel.ParameterKind.FUNCTIONAL)
                && arguments.get(i) instanceof Signature.ClassTypeSig functional) {
                boolean refused = functionRefused != null && functionRefused[i];
                String function = refused ? null : functionType(functional, scope, nullable);
                if (parameterType.equals(JavaApiModel.ANY)) {
                    // a functional interface of the JDK has no declaration of its own: it is a function or nothing
                    if (refused) {
                        return null;
                    }
                    if (function != null) {
                        parameterType = function;
                    }
                } else if (function != null) {
                    parameterType = parameterType + " | (" + function + ")";
                }
            }
            if (!rest && functionDepth == 0 && arguments.get(i) instanceof Signature.ClassTypeSig collection) {
                // where Java takes a collection, TypeScript hands over its own, which the run time copies; a function
                // is handed one by Java, which is always Java's
                String own = ownCollection(collection, scope, nullable);
                if (own != null) {
                    parameterType = parameterType + " | " + own;
                }
            }
            String required = rest || functionDepth > 0 || parameterType.equals(JavaApiModel.ANY) ? null : requiredReturn(arguments.get(i), scope, nullable);
            if (required != null) {
                // what implements the Required type of an interface is one, with the default methods, to Java, where
                // TypeScript calls the method; a method Java calls, of a function or one TypeScript writes, is given one
                parameterType = parameterType + " | " + required;
            }
            if (JavaApiModel.THROWN.contains(parameterType) && functionDepth == 0) {
                // an error of JavaScript is an exception where Java takes one
                parameterType = parameterType + " | " + helper("ThrownError");
            }
            if (parameterType.startsWith(JavaApiModel.CLASS_OF)) {
                // where Java takes a class, TypeScript may hand over one of its own, or a Java type it imports
                parameterType = helper("JavaClassOf") + parameterType.substring(JavaApiModel.CLASS_OF.length() - 1);
            }
            if (!rest && JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_FORMAL_PARAMETER, i) && !parameterType.equals(JavaApiModel.ANY)) {
                parameterType = union(parameterType) + " | null";
            }
            if (rest && parameterType.equals("bytes")) {
                // byte... is given byte by byte, each a number
                parameterType = arrayOf(helper("int"));
            }
            parameters.add((rest ? "..." : "") + parameterName + ": " + parameterType);
        }
        return String.join(", ", parameters);
    }

    /**
     * @param declaring The class or the method that declares the type parameters
     * @param parameters The type parameters
     * @param scope What the type variables stand for
     * @return The type parameters in TypeScript, or nothing where there are none
     */
    String typeParameters(AttributedElement declaring, List<Signature.TypeParam> parameters, JavaApiModel.Scope scope) {
        if (parameters.isEmpty()) {
            return "";
        }
        List<String> rendered = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            Signature.TypeParam parameter = parameters.get(i);
            Optional<? extends Signature> declared = parameter.classBound().or(() -> parameter.interfaceBounds().stream().findFirst());
            // the bounds are counted from the class, where there is none too
            JavaNullability.Inside nullable = JavaNullability.insideBound(declaring, i, parameter.classBound().isPresent() ? 0 : 1);
            String bound = declared
                .filter(type -> !(type instanceof Signature.ClassTypeSig classType) || !model.helperSupertypes().contains(JavaApiModel.binaryName(classType)))
                .map(type -> type(type, scope, nullable))
                .orElse(JavaApiModel.ANY);
            // A bound that maps to a primitive or to anything says nothing TypeScript can use
            boolean useful = !bound.equals(JavaApiModel.ANY) && isClassBound(bound);
            // an error class of TypeScript is an exception to Java, so it may stand where one is asked for
            String extended = JavaApiModel.THROWN.contains(bound) ? bound + " | " + helper("ThrownError") : bound;
            if (declared.isPresent() && isNull(declared.get(), nullable)) {
                extended += JavaApiModel.OR_NULL;
            }
            rendered.add(parameter.identifier() + (useful ? " extends " + extended : "") + " = any");
        }
        return "<" + String.join(", ", rendered) + ">";
    }

    String type(Signature signature, JavaApiModel.Scope scope) {
        return type(signature, scope, JavaNullability.Inside.NOTHING);
    }

    /**
     * @param signature A type
     * @param scope What its type variables stand for
     * @param nullable What may be null inside the type; whether the type itself may be is for the caller to add
     * @return The type in TypeScript
     */
    String type(Signature signature, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        return switch (signature) {
            case Signature.BaseTypeSig base -> switch (base.baseType()) {
                case 'B', 'S', 'I' -> helper("int");
                case 'J' -> helper("long");
                case 'F', 'D' -> "number";
                case 'Z' -> "boolean";
                case 'C' -> "string";
                default -> "void";
            };
            case Signature.TypeVarSig variable -> scope.variables().getOrDefault(variable.identifier(), JavaApiModel.ANY);
            case Signature.ArrayTypeSig array -> array.componentSignature() instanceof Signature.BaseTypeSig component && component.baseType() == 'B'
                ? helper("bytes") : arrayOf(part(array.componentSignature(), scope, nullable.component()));
            case Signature.ClassTypeSig classType -> classType(classType, scope, nullable);
        };
    }

    // Of how many classes, one inside the other, a class is an inner one: a nested class that is static is of none
    private int innerDepth(Signature.ClassTypeSig type) {
        int depth = 0;
        String name = JavaApiModel.binaryName(type);
        while (name.indexOf('$') > 0) {
            String current = name;
            ClassModel classModel = model.classModel(current);
            InnerClassInfo inner = classModel == null ? null : classModel.findAttribute(Attributes.innerClasses())
                .flatMap(attribute -> attribute.classes().stream().filter(entry -> entry.innerClass().asInternalName().replace('/', '.').equals(current)).findFirst())
                .orElse(null);
            if (inner == null || inner.has(AccessFlag.STATIC) || inner.outerClass().isEmpty()) {
                break;
            }
            depth++;
            name = inner.outerClass().get().asInternalName().replace('/', '.');
        }
        return depth;
    }

    // Whether a type may be null itself
    private boolean isNull(Signature signature, JavaNullability.Inside nullable) {
        return signature instanceof Signature.ClassTypeSig classType ? nullable.ofInner(innerDepth(classType)).itself() : nullable.itself();
    }

    // A type inside another, which may be null there
    private String part(Signature signature, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        String type = type(signature, scope, nullable);
        return !isNull(signature, nullable) || type.equals(JavaApiModel.ANY) || type.endsWith(JavaApiModel.OR_NULL) ? type : type + JavaApiModel.OR_NULL;
    }

    String classType(Signature.ClassTypeSig type, JavaApiModel.Scope scope) {
        return classType(type, scope, JavaNullability.Inside.NOTHING);
    }

    private String classType(Signature.ClassTypeSig type, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        String name = JavaApiModel.binaryName(type);
        String simple = JavaApiModel.SIMPLE_TYPES.get(name);
        if (simple != null) {
            return simple.equals("int") || simple.equals("long") ? helper(simple) : simple;
        }
        JavaApiModel.HelperType helperType = JavaApiModel.HELPER_TYPES.get(name);
        if (helperType != null) {
            return helper(helperType.name()) + typeArguments(type.typeArgs(), helperType.typeArguments(), scope, nullable);
        }
        ClassModel classModel = model.classModel(name);
        if (classModel == null || JavaApiModel.isAnnotation(classModel)) {
            return JavaApiModel.ANY;
        }
        return reference(name) + typeArguments(type.typeArgs(), JavaApiModel.typeParametersOf(classModel).size(), scope, nullable.ofInner(innerDepth(type)));
    }

    String typeArgument(Signature.TypeArg argument, JavaApiModel.Scope scope) {
        return typeArgument(argument, scope, JavaNullability.Inside.NOTHING);
    }

    private String typeArgument(Signature.TypeArg argument, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        return switch (argument) {
            case Signature.TypeArg.Unbounded ignored -> JavaApiModel.ANY;
            case Signature.TypeArg.Bounded bounded -> part(bounded.boundType(), scope, inBound(bounded, nullable));
        };
    }

    private static JavaNullability.Inside inBound(Signature.TypeArg.Bounded argument, JavaNullability.Inside nullable) {
        return argument.wildcardIndicator() == Signature.TypeArg.Bounded.WildcardIndicator.NONE ? nullable : nullable.bound();
    }

    static String arrayOf(String component) {
        return union(component) + "[]";
    }

    static String union(String type) {
        return type.contains(" | ") || type.contains("=>") ? "(" + type + ")" : type;
    }

    // The Required type of the interface a method returns or takes, which what implements it may stand in for
    private @Nullable String requiredReturn(Signature result, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        if (!(result instanceof Signature.ClassTypeSig type)) {
            return null;
        }
        String name = JavaApiModel.binaryName(type);
        ClassModel classModel = model.classModel(name);
        if (classModel == null || !model.hasRequiredType(name)) {
            return null;
        }
        return reference(name) + "." + model.requiredName(name) + typeArguments(type.typeArgs(), JavaApiModel.typeParametersOf(classModel).size(), scope, nullable);
    }

    /** The function a functional interface stands for, or null if it cannot be written as one. */
    private @Nullable String functionType(Signature.ClassTypeSig type, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        String name = JavaApiModel.binaryName(type);
        List<Signature.TypeArg> arguments = type.typeArgs();
        String shape = JavaApiModel.JDK_FUNCTIONS.get(name);
        if (shape != null) {
            int arrow = shape.indexOf('>');
            List<String> parameters = new ArrayList<>();
            for (int i = 0; i < arrow; i += 2) {
                parameters.add("arg" + parameters.size() + ": " + functionTypeArgument(arguments, shape.charAt(i) - '0', scope, nullable));
            }
            String result = shape.substring(arrow + 1);
            String returns = switch (result) {
                case "void", "boolean" -> result;
                case "int" -> helper("int");
                default -> later(functionTypeArgument(arguments, result.charAt(0) - '0', scope, nullable));
            };
            return "(" + String.join(", ", parameters) + ") => " + returns;
        }
        ClassModel classModel = model.classModel(name);
        FunctionalInterfaces.Single single = classModel == null ? null : FunctionalInterfaces.single(classModel, model.classes());
        MethodModel method = single == null ? null : single.method();
        if (classModel == null || single == null || method == null || functionDepth > 0 || JavaApiModel.hasAnnotation(classModel, JavaApiModel.DEPRECATED)) {
            // a deprecated interface is offered no function: the run time would name it, which a build warns of
            return null;
        }
        MethodSignature signature = JavaApiModel.signature(method);
        if (!signature.typeParameters().isEmpty()) {
            return null;
        }
        Map<String, String> variables = new LinkedHashMap<>();
        List<Signature.TypeParam> parameters = JavaApiModel.typeParametersOf(classModel);
        for (int i = 0; i < parameters.size(); i++) {
            variables.put(parameters.get(i).identifier(), i < arguments.size() ? typeArgument(arguments.get(i), scope, nullable.argument(i)) : JavaApiModel.ANY);
        }
        // an interface it extends declares the method in the type variables of its own
        for (Signature.ClassTypeSig extended : single.path()) {
            JavaApiModel.Scope extending = new JavaApiModel.Scope(variables);
            ClassModel owner = model.classModel(JavaApiModel.binaryName(extended));
            List<Signature.TypeParam> declared = owner == null ? List.of() : JavaApiModel.typeParametersOf(owner);
            variables = new LinkedHashMap<>();
            for (int i = 0; i < declared.size(); i++) {
                variables.put(declared.get(i).identifier(), i < extended.typeArgs().size() ? typeArgument(extended.typeArgs().get(i), extending) : JavaApiModel.ANY);
            }
        }
        JavaApiModel.Scope functionScope = new JavaApiModel.Scope(variables);
        functionDepth++;
        try {
            String rendered = parameters(method, signature, functionScope, null);
            if (rendered == null) {
                return null;
            }
            if (model.isPublic(name)) {
                model.putFunction(name, new JavaApiTypings.FunctionType(method.methodTypeSymbol().parameterCount()));
            }
            String returned = later(type(signature.result(), functionScope, JavaNullability.inside(method, TypeAnnotation.TargetType.METHOD_RETURN, -1)));
            if (JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_RETURN, -1) && !returned.equals("void") && !returned.equals(JavaApiModel.ANY)) {
                returned = returned + JavaApiModel.OR_NULL;
            }
            return "(" + rendered + ") => " + returned;
        } finally {
            functionDepth--;
        }
    }

    // A function that gives its result later may be an async one: Java is handed a stage for its promise
    private String later(String returned) {
        String future = "JavaFuture<";
        return returned.startsWith(future) ? "PromiseLike<" + returned.substring(future.length()) : returned;
    }

    private String functionTypeArgument(List<Signature.TypeArg> arguments, int index, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        return index < arguments.size() ? typeArgument(arguments.get(index), scope, nullable.argument(index)) : JavaApiModel.ANY;
    }

    private String typeArguments(List<Signature.TypeArg> arguments, int expected, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        if (expected == 0) {
            return "";
        }
        List<String> rendered = new ArrayList<>();
        for (int i = 0; i < expected; i++) {
            rendered.add(i < arguments.size() ? typeArgument(arguments.get(i), scope, nullable.argument(i)) : JavaApiModel.ANY);
        }
        return "<" + String.join(", ", rendered) + ">";
    }

    /** The name a type is referred to by in this module, importing its top-level type if it is in another. */
    private String reference(String name) {
        String typePackage = JavaApiModel.packageOf(name);
        String path = typePackage.isEmpty() ? name : name.substring(typePackage.length() + 1);
        int nested = path.indexOf('$');
        String topLevel = nested < 0 ? path : path.substring(0, nested);
        String rest = nested < 0 ? "" : path.substring(nested).replace('$', '.');
        if (typePackage.equals(packageName)) {
            return topLevel + rest;
        }
        String qualified = typePackage + "." + topLevel;
        String local = imports.get(qualified);
        if (local == null) {
            local = topLevel;
            if (localNames.contains(local) || imports.containsValue(local)) {
                local = typePackage.replace('.', '_') + "_" + topLevel;
            }
            imports.put(qualified, local);
        }
        return local + rest;
    }

    // The collection of JavaScript that a parameter of a collection of Java also takes, or null for another type
    private @Nullable String ownCollection(Signature.ClassTypeSig collection, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        List<Signature.TypeArg> arguments = collection.typeArgs();
        return switch (JavaApiModel.binaryName(collection)) {
            case "java.util.List", "java.util.Collection" -> "readonly " + arrayOf(ownElement(arguments, 0, scope, nullable.argument(0)));
            case "java.util.Set" -> "ReadonlySet<" + ownElement(arguments, 0, scope, nullable.argument(0)) + ">";
            case "java.util.Map" -> {
                String keys = ownElement(arguments, 0, scope, nullable.argument(0));
                String values = ownElement(arguments, 1, scope, nullable.argument(1));
                // an object of string keys is a map too
                boolean named = !arguments.isEmpty() && typeArgument(arguments.get(0), scope).equals("string");
                yield "ReadonlyMap<" + keys + ", " + values + ">" + (named ? " | { readonly [key: string]: " + values + " }" : "");
            }
            default -> null;
        };
    }

    // What a collection of JavaScript holds where Java takes it: the run time copies what is in it too, so that a
    // collection in it may be one of JavaScript as well
    private String ownElement(List<Signature.TypeArg> arguments, int index, JavaApiModel.Scope scope, JavaNullability.Inside nullable) {
        if (index >= arguments.size()) {
            return JavaApiModel.ANY;
        }
        String element = typeArgument(arguments.get(index), scope, nullable);
        String own = arguments.get(index) instanceof Signature.TypeArg.Bounded bounded && bounded.boundType() instanceof Signature.ClassTypeSig collection
            ? ownCollection(collection, scope, inBound(bounded, nullable)) : null;
        return own == null ? element : element + " | " + own;
    }

    // A bound TypeScript can use names a class or an interface: by its name, or by the name it is imported by where
    // another type has the name, pkg_Type, as a helper type is imported as micronaut_Type. A primitive is none.
    private static boolean isClassBound(String bound) {
        int end = 0;
        while (end < bound.length() && Character.isJavaIdentifierPart(bound.charAt(end))) {
            end++;
        }
        String name = bound.substring(0, end);
        String simpleName = name.substring(name.lastIndexOf('_') + 1);
        return !name.isEmpty() && (Character.isUpperCase(name.charAt(0)) || !simpleName.isEmpty() && Character.isUpperCase(simpleName.charAt(0)));
    }
}
