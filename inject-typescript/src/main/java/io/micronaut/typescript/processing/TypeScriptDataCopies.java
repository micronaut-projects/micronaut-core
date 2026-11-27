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
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.GuestConversions;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Writes the function of JavaScript that makes the Java copy of an object of a data class (D39): it reads the
 * properties where reading them costs nothing and calls the constructor of the Java type once, where Java reading
 * them enters the JavaScript context for each. The run time evaluates it once on each event loop
 * ({@code JsDataCopy}), and the generated {@code fromPolyglotValue} asks it first.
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

    private static final ClassTypeDef JS_DATA_COPY = ClassTypeDef.of("io.micronaut.context.typescript.JsDataCopy");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);
    private static final String FIELD = "micronautDataCopy";
    private static final Map<String, String> NUMBERS = Map.of("int", "0", "long", "0", "double", "0", "boolean", "false");
    private static final Map<String, String> BOXES = Map.of("java.lang.String", "string", "java.lang.Integer", "number",
        "java.lang.Long", "number", "java.lang.Double", "number", "java.lang.Boolean", "boolean");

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
        for (int i = 0; i < parameters.length; i++) {
            ClassElement type = parameters[i].getType();
            String local = "p" + i;
            String member = "v[" + quoted(parameters[i].getName()) + "]";
            if (type.isPrimitive() && type.getArrayDimensions() == 0) {
                String kind = "boolean".equals(type.getName()) ? "boolean" : "number";
                reads.add("const " + local + " = " + member + "; if (" + local + " != null && typeof " + local + " !== '" + kind + "') return null;");
                arguments.add("(" + local + " ?? " + NUMBERS.get(type.getName()) + ")");
                continue;
            }
            String box = type.getArrayDimensions() == 0 ? BOXES.get(type.getName()) : null;
            if (box != null) {
                reads.add("const " + local + " = " + member + "; if (" + local + " != null && typeof " + local + " !== '" + box + "') return null;");
                arguments.add("(" + local + " ?? null)");
                continue;
            }
            String slot = "c[" + converters.size() + "]";
            converters.add(converter.apply(type));
            ClassElement element = GuestConversions.kindOf(type, declared -> false) == GuestConversions.Kind.LIST ? type.getFirstTypeArgument().orElse(null) : null;
            if (copiedByJs.test(type)) {
                // an object of a data class that JavaScript copies too: by its function
                reads.add("const " + local + " = one(" + nested.size() + ", " + member + ", " + slot + ");");
                nested.add(new ExpressionDef.Constant(CLASS, ClassTypeDef.of(type.getName())));
            } else if (element != null && copiedByJs.test(element)) {
                // a list of them: an ArrayList filled by that function
                String elementSlot = "c[" + converters.size() + "]";
                converters.add(converter.apply(element));
                reads.add("const " + local + " = many(" + nested.size() + ", " + member + ", " + slot + ", " + elementSlot + ");");
                nested.add(new ExpressionDef.Constant(CLASS, ClassTypeDef.of(element.getName())));
            } else if (element != null && element.getArrayDimensions() == 0 && "java.lang.String".equals(element.getName())) {
                reads.add("const " + local + " = strings(" + member + "); if (" + local + " === FALLBACK) return null;");
            } else {
                reads.add("const " + local + " = " + slot + ".convert(" + member + ");");
            }
            arguments.add(local);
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
            .append("    const list = lists.copies(a.length);\n")
            .append("    for (let k = 0; k < a.length; k++) {\n")
            .append("      const e = a[k];\n")
            .append("      list.put(e == null ? null : (copy(e) ?? each.convert(e)));\n")
            .append("    }\n")
            .append("    return list;\n")
            .append("  };\n")
            .append("  const strings = (a) => {\n")
            .append("    if (a === null || a === undefined) return null;\n")
            .append("    if (!Array.isArray(a)) return FALLBACK;\n")
            .append("    const n = a.length;\n")
            .append("    for (let k = 0; k < n; k++) {\n")
            .append("      const e = a[k];\n")
            .append("      if (e != null && typeof e !== 'string') return FALLBACK;\n")
            .append("    }\n")
            .append("    switch (n) {\n")
            .append("      case 1: return lists.strings1(a[0] ?? null);\n")
            .append("      case 2: return lists.strings2(a[0] ?? null, a[1] ?? null);\n")
            .append("      case 3: return lists.strings3(a[0] ?? null, a[1] ?? null, a[2] ?? null);\n")
            .append("      case 4: return lists.strings4(a[0] ?? null, a[1] ?? null, a[2] ?? null, a[3] ?? null);\n")
            .append("    }\n")
            .append("    const list = lists.strings(n);\n")
            .append("    for (let k = 0; k < n; k++) {\n")
            .append("      list.put(a[k] ?? null);\n")
            .append("    }\n")
            .append("    return list;\n")
            .append("  };\n")
            .append("  return function (v) {\n")
            .append("    if (v === null || typeof v !== 'object' || Object.getPrototypeOf(v) !== Type.prototype) return null;\n");
        for (String read : reads) {
            source.append("    ").append(read).append('\n');
        }
        source.append("    return new Copy(").append(String.join(", ", arguments)).append(");\n")
            .append("  };\n")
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
}
