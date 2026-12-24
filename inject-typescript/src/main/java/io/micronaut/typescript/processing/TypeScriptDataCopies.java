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
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Writes the function of JavaScript that makes the Java copy of an object of a data class (D39): it reads the
 * properties where reading them costs nothing and calls the constructor of the Java type once, where Java reading
 * them enters the JavaScript context for each. The run time evaluates it once on each event loop
 * ({@code JsDataCopy}), and the generated {@code fromPolyglotValue} asks it first.
 *
 * <p>An object whose properties are numbers, booleans, strings, lists of strings and objects of data classes that
 * have nothing but the first three is handed to Java in one call, with what it holds among the arguments: a call
 * into Java costs the same whatever it does, and such an object took three. The generated type has two methods for
 * it, one that makes the object and one that adds it to a list as well, for the elements of a list.</p>
 *
 * <p>The function converts what it can tell at once: a number to a primitive number or its box, a boolean, a
 * string, and an array of strings to a list; an object of a data class that JavaScript copies too, and an array of
 * them, by the function of that class, which it reads from the public field of the class's Java type when it first
 * needs it. Any other property is converted by the converter the generated type already has, which the function
 * calls, and so is an object the function of its class returns nothing for. A value of another type than the declared
 * one, or an object of a class that extends the class, makes the function return {@code null}, and Java converts the
 * object as it would without it, failing where it fails.</p>
 */
@Internal
final class TypeScriptDataCopies {

    private static final String BOOLEAN = "boolean";
    private static final String NUMBER = "number";
    private static final String STRING_TYPE_NAME = "java.lang.String";
    private static final String JS_CONST = "const ";
    private static final String JS_THEN_IF = "; if (";
    private static final String JS_NOT_NULL_AND_TYPEOF = " != null && typeof ";
    private static final String JS_NOT_TYPE = " !== '";
    private static final String JS_RETURN_FALLBACK = "return FALLBACK;";
    private static final String JS_INDENTED_IF = "    if (";
    private static final String JS_NULL_THEN_LET = " = null; let ";
    private static final String JS_ASSIGN_E_END = " = e; } }";
    private static final String JS_END_BLOCK = "    }\n";
    private static final String JS_RETURN_LIST = "    return list;\n";
    private static final String JS_END_FUNCTION = "  };\n";
    private static final ClassTypeDef JS_DATA_COPY = ClassTypeDef.of("io.micronaut.context.typescript.JsDataCopy");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    private static final String FIELD = "micronautDataCopy";
    private static final String FLAT = "micronautFlat";
    private static final String INTO = "micronautInto";
    private static final ClassTypeDef ARRAY_LIST = ClassTypeDef.of(ArrayList.class);
    private static final ClassTypeDef STRING = ClassTypeDef.of(String.class);
    // how many strings of a list are arguments of the call that makes the object; a longer list is made before it
    private static final int STRINGS_IN_CALL = 4;
    private static final Map<String, String> NUMBERS = Map.of("int", "0", "long", "0", "double", "0", BOOLEAN, "false");
    private static final Map<String, String> BOXES = Map.of(STRING_TYPE_NAME, "string", "java.lang.Integer", NUMBER,
        "java.lang.Long", NUMBER, "java.lang.Double", NUMBER, "java.lang.Boolean", BOOLEAN);

    private TypeScriptDataCopies() {
    }

    /**
     * Whether the function can read each parameter.
     *
     * @param parameters The parameters of the constructor that every property is given to
     * @return Whether the function can read each: a primitive that is a char, a byte, a short or a float is copied by
     *     Java
     */
    static boolean supports(ParameterElement[] parameters) {
        for (ParameterElement parameter : parameters) {
            ClassElement type = parameter.getType();
            if (type.isPrimitive() && type.getArrayDimensions() == 0 && !NUMBERS.containsKey(type.getName())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds the field that holds the function.
     *
     * @param builder The generated type
     * @param thisType The generated type
     * @param modulePath The absolute path of the module of the class
     * @param exportName The name the class is exported with
     * @param parameters The parameters of the constructor that every property is given to, in order
     * @param converter The converter the generated type has for a declared type
     * @param copiedByJs Whether JavaScript copies an object of a declared type too
     * @return What writes, for the value {@code fromPolyglotValue} is given, the statement that returns the copy the
     *     function made
     */
    static Function<ExpressionDef, StatementDef> add(ClassDef.ClassDefBuilder builder, ClassTypeDef thisType, String modulePath, String exportName,
                                                     ParameterElement[] parameters, Function<ClassElement, ExpressionDef> converter,
                                                     Predicate<ClassElement> copiedByJs) {
        List<ExpressionDef> converters = new ArrayList<>();
        List<ExpressionDef> nested = new ArrayList<>();
        List<String> reads = new ArrayList<>();
        List<String> arguments = new ArrayList<>();
        Map<Integer, Integer> nestedOf = new HashMap<>();
        for (int i = 0; i < parameters.length; i++) {
            ClassElement type = parameters[i].getType();
            String local = "p" + i;
            String member = "v[" + quoted(parameters[i].getName()) + "]";
            if (type.isPrimitive() && type.getArrayDimensions() == 0) {
                String kind = BOOLEAN.equals(type.getName()) ? BOOLEAN : NUMBER;
                reads.add(JS_CONST + local + " = " + member + JS_THEN_IF + local + JS_NOT_NULL_AND_TYPEOF + local + JS_NOT_TYPE + kind + "') return null;");
                arguments.add("(" + local + " ?? " + NUMBERS.get(type.getName()) + ")");
                continue;
            }
            String box = type.getArrayDimensions() == 0 ? BOXES.get(type.getName()) : null;
            if (box != null) {
                reads.add(JS_CONST + local + " = " + member + JS_THEN_IF + local + JS_NOT_NULL_AND_TYPEOF + local + JS_NOT_TYPE + box + "') return null;");
                arguments.add("(" + local + " ?? null)");
                continue;
            }
            String slot = "c[" + converters.size() + "]";
            converters.add(converter.apply(type));
            ClassElement element = TypeScriptStubConversions.isList(type) ? type.getFirstTypeArgument().orElse(null) : null;
            if (copiedByJs.test(type)) {
                // an object of a data class that JavaScript copies too: by its function
                reads.add(JS_CONST + local + " = one(" + nested.size() + ", " + member + ", " + slot + ");");
                nestedOf.put(i, nested.size());
                nested.add(new ExpressionDef.Constant(CLASS, JavaTypeNames.of(type.getName())));
            } else if (element != null && copiedByJs.test(element)) {
                // a list of them: an ArrayList filled by that function
                String elementSlot = "c[" + converters.size() + "]";
                converters.add(converter.apply(element));
                reads.add(JS_CONST + local + " = many(" + nested.size() + ", " + member + ", " + slot + ", " + elementSlot + ");");
                nested.add(new ExpressionDef.Constant(CLASS, JavaTypeNames.of(element.getName())));
            } else if (element != null && element.getArrayDimensions() == 0 && STRING_TYPE_NAME.equals(element.getName())) {
                reads.add(JS_CONST + local + " = strings(" + member + "); if (" + local + " === FALLBACK) return null;");
            } else {
                reads.add(JS_CONST + local + " = " + slot + ".convert(" + member + ");");
            }
            arguments.add(local);
        }
        Flat flat = Flat.of(parameters, copiedByJs, nestedOf);
        if (flat != null) {
            flat.addMethods(builder, thisType);
        }
        StringBuilder source = new StringBuilder()
            .append("(function (Type, javaType, nested, ...c) {\n")
            .append("  const Copy = javaType.static;\n")
            // the lists are made and filled by methods of the run time, and not by ArrayList.add: that takes an
            // Object, about which the engine asks a mapping for every value of JavaScript, and it has two forms,
            // between which the engine chooses by asking again
            .append("  const lists = Copy.micronautDataCopy;\n")
            .append("  const FALLBACK = {};\n")
            .append("  const copies = [];\n")
            // read when first needed: a class whose property is of the class itself is still being initialised
            .append("  const copyOf = (i) => copies[i] ?? (copies[i] = nested[i].static.micronautDataCopy.function());\n")
            .append("  const one = (i, x, convert) => x == null ? null : (copyOf(i)(x) ?? convert.convert(x));\n")
            .append("  const many = (i, a, convert, each) => {\n")
            .append("    if (a === null || a === undefined) return null;\n")
            .append("    if (!Array.isArray(a)) return convert.convert(a);\n")
            .append("    const copy = copyOf(i);\n")
            .append("    const batch = copy.many;\n")
            .append("    if (batch !== undefined) return batch(a, each);\n")
            // where the class of the elements has it, the function that makes the Java object and adds it to the
            // list in one call
            .append("    const into = copy.into;\n")
            .append("    const list = lists.copies(a.length);\n")
            .append("    for (let k = 0; k < a.length; k++) {\n")
            .append("      const e = a[k];\n")
            .append("      if (e == null) list.put(null);\n")
            .append("      else if (into === undefined || !into(list, e)) list.put(copy(e) ?? each.convert(e));\n")
            .append(JS_END_BLOCK)
            .append(JS_RETURN_LIST)
            .append(JS_END_FUNCTION)
            .append("  const strings = (a) => {\n")
            .append("    if (a === null || a === undefined) return null;\n")
            .append("    if (!Array.isArray(a)) return FALLBACK;\n")
            .append("    const n = a.length;\n")
            .append("    for (let k = 0; k < n; k++) {\n")
            .append("      const e = a[k];\n")
            .append("      if (e != null && typeof e !== 'string') return FALLBACK;\n")
            .append(JS_END_BLOCK)
            .append("    switch (n) {\n")
            .append("      case 1: return lists.strings1(a[0] ?? null);\n")
            .append("      case 2: return lists.strings2(a[0] ?? null, a[1] ?? null);\n")
            .append("      case 3: return lists.strings3(a[0] ?? null, a[1] ?? null, a[2] ?? null);\n")
            .append("      case 4: return lists.strings4(a[0] ?? null, a[1] ?? null, a[2] ?? null, a[3] ?? null);\n")
            .append(JS_END_BLOCK)
            .append("    const list = lists.strings(n);\n")
            .append("    for (let k = 0; k < n; k++) {\n")
            .append("      list.put(a[k] ?? null);\n")
            .append(JS_END_BLOCK)
            .append(JS_RETURN_LIST)
            .append(JS_END_FUNCTION)
            .append("  const own = Type.prototype;\n")
            .append("  const held = [];\n")
            .append("  const heldBy = (i) => held[i] ?? (held[i] = nested[i].static.micronautDataCopy.type().prototype);\n");
        if (flat != null) {
            // One call into Java for the object and what it holds: a call costs the same whatever it does, and an
            // object with a list of strings and an object of another data class took three. With a list, the call
            // adds the object to it as well. Anything the function cannot hand over as arguments, as an object of a
            // class that extends the declared one, has it answer FALLBACK, and the object is copied as before.
            // written twice, for an object by itself and for one of a list, so that neither asks which it is
            String given = String.join(", ", flat.arguments);
            source.append("  const flatOne = (v) => {\n")
                .append("    if (v === null || typeof v !== 'object' || Object.getPrototypeOf(v) !== own) return FALLBACK;\n");
            for (String read : flat.reads) {
                source.append("    ").append(read).append('\n');
            }
            source.append("    return Copy.").append(FLAT).append('(').append(given).append(");\n")
                .append(JS_END_FUNCTION)
                .append("  const flatInto = (list, v) => {\n")
                .append("    if (typeof v !== 'object' || Object.getPrototypeOf(v) !== own) return false;\n");
            for (String read : flat.reads) {
                source.append("    ").append(read.replace(JS_RETURN_FALLBACK, "return false;")).append('\n');
            }
            source.append("    Copy.").append(INTO).append("(list").append(given.isEmpty() ? "" : ", ").append(given).append(");\n")
                .append("    return true;\n")
                .append(JS_END_FUNCTION);
        }
        if (flat != null) {
            // Specialized batch loop for copying an array of this data class: hoists nested prototypes once outside
            // the loop and calls Copy.micronautInto directly without per-element closure dispatch.
            String given = String.join(", ", flat.arguments);
            source.append("  const flatMany = (a, each) => {\n")
                .append("    const len = a.length;\n")
                .append("    const list = lists.copies(len);\n");
            for (Integer nestedIndex : flat.hoistedNested) {
                source.append("    const held").append(nestedIndex).append(" = heldBy(").append(nestedIndex).append(");\n");
            }
            source.append("    outer: for (let k = 0; k < len; k++) {\n")
                .append("      const v = a[k];\n")
                .append("      if (v == null) { list.put(null); continue; }\n")
                .append("      if (typeof v !== 'object' || Object.getPrototypeOf(v) !== own) { list.put(copy(v) ?? each.convert(v)); continue; }\n");
            for (String read : flat.batchReads) {
                source.append("      ").append(read).append('\n');
            }
            source.append("      Copy.").append(INTO).append("(list").append(given.isEmpty() ? "" : ", ").append(given).append(");\n")
                .append(JS_END_BLOCK)
                .append(JS_RETURN_LIST)
                .append(JS_END_FUNCTION);
        }
        source.append("  const copy = function (v) {\n");
        if (flat != null) {
            source.append("    const made = flatOne(v);\n")
                .append("    if (made !== FALLBACK) return made;\n");
        }
        source.append("    if (v === null || typeof v !== 'object' || Object.getPrototypeOf(v) !== own) return null;\n");
        for (String read : reads) {
            source.append("    ").append(read).append('\n');
        }
        source.append("    return new Copy(").append(String.join(", ", arguments)).append(");\n")
            .append(JS_END_FUNCTION);
        if (flat != null) {
            source.append("  copy.into = flatInto;\n");
            source.append("  copy.many = flatMany;\n");
        }
        source.append("  return copy;\n")
            .append("})");
        List<ExpressionDef> created = new ArrayList<>();
        created.add(ExpressionDef.constant(modulePath));
        created.add(ExpressionDef.constant(exportName));
        created.add(new ExpressionDef.Constant(CLASS, thisType));
        created.add(ExpressionDef.constant(source.toString()));
        created.add(CLASS.array().instantiate(nested));
        created.addAll(converters);
        // public: the function of a class whose property is of this one reads it
        builder.addField(FieldDef.builder(FIELD, JS_DATA_COPY).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(JS_DATA_COPY.instantiate(created)).build());
        return value -> thisType.getStaticField(FIELD, JS_DATA_COPY).invoke("copy", TypeDef.OBJECT, value)
            .newLocal("copied", copied -> copied.isNonNull().doIf(copied.cast(thisType).returning()));
    }

    // What a property is to the one call: a number, a boolean or a string, null where it may be
    private static String @Nullable [] simple(ClassElement type, String local, String member) {
        if (type.getArrayDimensions() != 0) {
            return null;
        }
        if (type.isPrimitive()) {
            String kind = BOOLEAN.equals(type.getName()) ? BOOLEAN : NUMBER;
            return new String[] {JS_CONST + local + " = " + member + JS_THEN_IF + local + JS_NOT_NULL_AND_TYPEOF + local + JS_NOT_TYPE + kind + "') return FALLBACK;",
                "(" + local + " ?? " + NUMBERS.get(type.getName()) + ")"};
        }
        String box = BOXES.get(type.getName());
        return box == null ? null : new String[] {
            JS_CONST + local + " = " + member + JS_THEN_IF + local + JS_NOT_NULL_AND_TYPEOF + local + JS_NOT_TYPE + box + "') return FALLBACK;", "(" + local + " ?? null)"};
    }

    private static ParameterElement[] widest(ClassElement type) {
        ParameterElement[] widest = ParameterElement.ZERO_PARAMETER_ELEMENTS;
        for (ConstructorElement constructor : type.getEnclosedElements(ElementQuery.of(ConstructorElement.class))) {
            widest = constructor.getParameters().length >= widest.length ? constructor.getParameters() : widest;
        }
        return widest;
    }

    private static String quoted(String name) {
        StringBuilder quoted = new StringBuilder("'");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\'' || c == '\\') {
                quoted.append('\\');
            }
            quoted.append(c);
        }
        return quoted.append('\'').toString();
    }

    /**
     * How an object and what it holds are handed to Java in one call: the statements of JavaScript that read the
     * arguments, the arguments, and what the Java method does with its parameters.
     */
    private static final class Flat {
        final List<String> reads = new ArrayList<>();
        final List<String> batchReads = new ArrayList<>();
        final List<Integer> hoistedNested = new ArrayList<>();
        final List<String> arguments = new ArrayList<>();
        private final List<TypeDef> parameterTypes = new ArrayList<>();
        // for each parameter of the constructor, what makes its argument of the parameters of the method from an index on
        private final List<BiFunction<List<? extends ExpressionDef>, Integer, ExpressionDef>> made = new ArrayList<>();
        private final List<Integer> taken = new ArrayList<>();

        /**
         * @return The plan, or null where a property is none the call can take: every property is a number, a
         *     boolean, a string, a list of strings, or an object of a data class of which every property is one of
         *     the first three
         */
        static @Nullable Flat of(ParameterElement[] parameters, Predicate<ClassElement> copiedByJs, Map<Integer, Integer> nestedOf) {
            Flat flat = new Flat();
            String batchFallback = "{ list.put(copy(v) ?? each.convert(v)); continue outer; }";
            for (int i = 0; i < parameters.length; i++) {
                ClassElement type = parameters[i].getType();
                String local = "f" + i;
                String member = "v[" + quoted(parameters[i].getName()) + "]";
                String[] simple = simple(type, local, member);
                ClassElement element = TypeScriptStubConversions.isList(type) ? type.getFirstTypeArgument().orElse(null) : null;
                if (simple != null) {
                    flat.reads.add(simple[0]);
                    flat.batchReads.add(simple[0].replace(JS_RETURN_FALLBACK, batchFallback));
                    flat.arguments.add(simple[1]);
                    flat.parameterTypes.add(JavaSignatures.sourceSignatureType(parameters[i].getGenericType()));
                    flat.made.add((given, from) -> given.get(from));
                    flat.taken.add(1);
                } else if (element != null && element.getArrayDimensions() == 0 && STRING_TYPE_NAME.equals(element.getName())) {
                    String count = "n" + i;
                    String rest = "r" + i;
                    String s0 = "s" + i + "_0";
                    String s1 = "s" + i + "_1";
                    String s2 = "s" + i + "_2";
                    String s3 = "s" + i + "_3";
                    List<String> lines = List.of(
                        JS_CONST + local + " = " + member + "; let " + count + " = -1; let " + s0 + JS_NULL_THEN_LET + s1 + JS_NULL_THEN_LET + s2 + JS_NULL_THEN_LET + s3 + JS_NULL_THEN_LET + rest + " = null;",
                        "if (" + local + " != null) {",
                        "  if (!Array.isArray(" + local + ")) return FALLBACK;",
                        "  " + count + " = " + local + ".length;",
                        "  if (" + count + " <= " + STRINGS_IN_CALL + ") {",
                        JS_INDENTED_IF + count + " > 0) { const e = " + local + "[0]; if (e != null) { if (typeof e !== 'string') return FALLBACK; " + s0 + JS_ASSIGN_E_END,
                        JS_INDENTED_IF + count + " > 1) { const e = " + local + "[1]; if (e != null) { if (typeof e !== 'string') return FALLBACK; " + s1 + JS_ASSIGN_E_END,
                        JS_INDENTED_IF + count + " > 2) { const e = " + local + "[2]; if (e != null) { if (typeof e !== 'string') return FALLBACK; " + s2 + JS_ASSIGN_E_END,
                        JS_INDENTED_IF + count + " > 3) { const e = " + local + "[3]; if (e != null) { if (typeof e !== 'string') return FALLBACK; " + s3 + JS_ASSIGN_E_END,
                        "  } else {",
                        "    for (let j = 0; j < " + count + "; j++) { const e = " + local + "[j]; if (e != null && typeof e !== 'string') return FALLBACK; }",
                        "    " + rest + " = strings(" + local + ");",
                        "  }",
                        "}"
                    );
                    for (String line : lines) {
                        flat.reads.add(line);
                        flat.batchReads.add(line.replace(JS_RETURN_FALLBACK, batchFallback));
                    }
                    flat.arguments.add(count);
                    flat.parameterTypes.add(TypeDef.primitive("int"));
                    for (String s : List.of(s0, s1, s2, s3)) {
                        flat.arguments.add(s);
                        flat.parameterTypes.add(STRING);
                    }
                    flat.arguments.add(rest);
                    flat.parameterTypes.add(ARRAY_LIST);
                    flat.made.add((given, from) -> JS_DATA_COPY.invokeStatic("stringList", ClassTypeDef.of(List.class),
                        new ArrayList<ExpressionDef>(given.subList(from, from + STRINGS_IN_CALL + 2))));
                    flat.taken.add(STRINGS_IN_CALL + 2);
                } else if (nestedOf.containsKey(i) && copiedByJs.test(type)) {
                    int nestedIndex = nestedOf.get(i);
                    if (!flat.hoistedNested.contains(nestedIndex)) {
                        flat.hoistedNested.add(nestedIndex);
                    }
                    ParameterElement[] held = widest(type);
                    flat.reads.add(JS_CONST + local + " = " + member + JS_THEN_IF + local + " == null || typeof " + local + " !== 'object' || Object.getPrototypeOf("
                        + local + ") !== heldBy(" + nestedIndex + ")) return FALLBACK;");
                    flat.batchReads.add(JS_CONST + local + " = " + member + JS_THEN_IF + local + " == null || typeof " + local + " !== 'object' || Object.getPrototypeOf("
                        + local + ") !== held" + nestedIndex + ") " + batchFallback);
                    for (int j = 0; j < held.length; j++) {
                        String[] inner = simple(held[j].getType(), local + "_" + j, local + "[" + quoted(held[j].getName()) + "]");
                        if (inner == null) {
                            return null;
                        }
                        flat.reads.add(inner[0]);
                        flat.batchReads.add(inner[0].replace(JS_RETURN_FALLBACK, batchFallback));
                        flat.arguments.add(inner[1]);
                        flat.parameterTypes.add(JavaSignatures.sourceSignatureType(held[j].getGenericType()));
                    }
                    ClassTypeDef heldType = JavaTypeNames.of(type.getName());
                    int count = held.length;
                    flat.made.add((given, from) -> heldType.instantiate(new ArrayList<ExpressionDef>(given.subList(from, from + count))));
                    flat.taken.add(count);
                } else {
                    return null;
                }
            }
            // the Java method has a limit of parameters, and a call with very many is no gain
            return flat.parameterTypes.size() > 60 ? null : flat;
        }

        // The two methods of the generated type: one that makes the object, and one that adds it to a list as well
        void addMethods(ClassDef.ClassDefBuilder builder, ClassTypeDef thisType) {
            MethodDef.MethodDefBuilder one = MethodDef.builder(FLAT).addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(thisType);
            MethodDef.MethodDefBuilder into = MethodDef.builder(INTO).addModifiers(Modifier.PUBLIC, Modifier.STATIC).returns(TypeDef.VOID)
                .addParameter("into", ARRAY_LIST);
            for (int i = 0; i < parameterTypes.size(); i++) {
                one.addParameter("a" + i, parameterTypes.get(i));
                into.addParameter("a" + i, parameterTypes.get(i));
            }
            builder.addMethod(one.buildStatic(parameters -> thisType.instantiate(constructed(parameters, 0)).returning()));
            builder.addMethod(into.buildStatic(parameters ->
                parameters.get(0).invoke("add", TypeDef.primitive(BOOLEAN), thisType.instantiate(constructed(parameters, 1)))));
        }

        private List<ExpressionDef> constructed(List<? extends ExpressionDef> parameters, int from) {
            List<ExpressionDef> values = new ArrayList<>();
            int next = from;
            for (int i = 0; i < made.size(); i++) {
                values.add(made.get(i).apply(parameters, next));
                next += taken.get(i);
            }
            return values;
        }
    }
}
