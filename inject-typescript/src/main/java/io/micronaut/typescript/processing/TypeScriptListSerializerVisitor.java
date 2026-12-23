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

import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.beans.visitor.IntrospectedTypeElementVisitor;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Writes the serializer of a list of a data class that Micronaut Serialization writes a serializer of. What
 * Micronaut Serialization has for the list calls the serializer of the element for each, and that one calls a
 * serializer for each list of strings and each object the element holds. The serializer written here makes the same
 * calls of the {@code Encoder} in one loop, which takes a sixth off a response with a list of 50 objects.
 *
 * <p>It is a bean that is declared for an {@code Iterable} of the class, as the serializer Micronaut Serialization has
 * for every list is declared for an {@code Iterable}: Micronaut Serialization looks for the type of the list first,
 * and one declared for a type closer to {@code List} would take the lists of every other element from that
 * serializer. A serializer an application declares, for a list or for an {@code Iterable} of the class, comes before
 * this one. It writes a list by itself only where the list would have had the serializer for every list, and the
 * element and what it holds the serializers Micronaut Serialization generated, with none of the settings those hand
 * to its run time. That is asked once, when the serializer of a list is created.</p>
 *
 * <p>What the build knows is decided here. A serializer is written for a class whose properties are numbers,
 * booleans, strings, lists of strings and objects of classes of the same kind, that extends and implements nothing,
 * as there may be a serializer of what it does, and that has no annotation beside those that are known to say
 * nothing of how an object is serialized.</p>
 *
 * <p>Nothing here depends on Micronaut Serialization, which is built on Core: the serializer names its types, and is
 * written only where they are on the class path.</p>
 */
@Internal
final class TypeScriptListSerializerVisitor implements TypeElementVisitor<Object, Object> {

    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    // What Micronaut Serialization keeps every setting of an object as, which @Serdeable has with nothing set. Its
    // processor adds what it generates: members whose names start with the prefix, of which one says whether it
    // generates a serializer of the class and one the name of it.
    private static final String SERDE_CONFIG = "io.micronaut.serde.config.annotation.SerdeConfig";
    private static final String GENERATED_PREFIX = "sourcegen";
    private static final String GENERATES_SERIALIZER = "sourcegenSerializerEligible";
    private static final String GENERATED_SERIALIZER = "sourcegenSerializerClass";
    private static final String SERIALIZATION_CONFIGURATION = "io.micronaut.serde.config.SerializationConfiguration";
    // what else the serializer names that a version of Micronaut Serialization may be without
    private static final List<String> SERDE_TYPES = List.of("io.micronaut.serde.FormattedSerializer", "io.micronaut.serde.exceptions.path.ReferencePath");
    private static final String STRING = "java.lang.String";
    private static final String LIST = "java.util.List";
    // how the encoder writes each number and boolean
    private static final Map<String, String> SCALARS = Map.of("long", "encodeLong", "int", "encodeInt", "double", "encodeDouble", "boolean", "encodeBoolean",
        "java.lang.Long", "encodeLong", "java.lang.Integer", "encodeInt", "java.lang.Double", "encodeDouble", "java.lang.Boolean", "encodeBoolean");
    // The annotations that say nothing of how an object is serialized. Micronaut Serialization adds an annotation of
    // its own for each of another library it reads, so an annotation of these that it learns to read is seen.
    private static final List<String> OTHER_ANNOTATIONS = List.of(
        Introspected.class.getName(), BeanProperties.class.getName(), Internal.class.getName(), "io.micronaut.core.annotation.NonNull", "io.micronaut.core.annotation.Nullable",
        "io.micronaut.core.annotation.ReflectiveAccess", "io.micronaut.core.annotation.TypeHint", "io.micronaut.data.annotation.",
        "io.micronaut.inject.validation.RequiresValidation", "io.micronaut.validation.",
        "io.swagger.v3.oas.annotations.", "jakarta.annotation.", "jakarta.persistence.", "jakarta.validation.", "org.jspecify.annotations.");
    // a serializer that writes more is one the Java virtual machine compiles badly, and may not compile at all
    private static final int MOST_VALUES = 60;
    private static final int DEEPEST = 3;
    private static final String NAME_SUFFIX = "SerdeListSerializer";
    // The fields and variables of the serializer. A type in a package that starts with one of these names cannot be
    // named there: Java reads the name as the variable.
    private static final Pattern VARIABLES = Pattern.compile("array|at|collection|context|e|element|elements|empties|encoder|error|index|nulls|s|string|strings|type|v|values|[elpP][0-9]+");

    private boolean enabled;

    @Override
    public void start(VisitorContext visitorContext) {
        enabled = SERDE_TYPES.stream().allMatch(type -> visitorContext.getClassElement(type).isPresent())
            && visitorContext.getClassElement(SERIALIZATION_CONFIGURATION)
                .filter(type -> !type.getEnclosedElements(ElementQuery.ALL_FIELDS.named("DEFAULT_FEATURES")).isEmpty()).isPresent();
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (!enabled || !(element instanceof TypeScriptClassElement type) || type.getPackageName().isEmpty() || !type.hasAnnotation(SERDEABLE)) {
            return;
        }
        List<Property> properties = properties(type, 1);
        if (properties == null || count(properties) > MOST_VALUES) {
            return;
        }
        String simpleName = type.getSimpleName() + NAME_SUFFIX;
        Optional<GeneratedFile> file = context.visitGeneratedSourceFile(type.getPackageName(), simpleName, type);
        if (file.isPresent()) {
            try {
                file.get().write(writer -> writer.write(new Source(type.getName(), serializerOf(type)).write(type.getPackageName(), simpleName, properties)));
            } catch (IOException e) {
                context.fail("Failed to write the serializer of a list of " + type.getName() + ": " + e.getMessage(), type);
            }
        }
    }

    /**
     * After the visitor of Micronaut Serialization and the one that writes the introspections, which add to what is
     * known of the properties. Visitors run from the highest order to the lowest.
     */
    @Override
    public int getOrder() {
        return IntrospectedTypeElementVisitor.POSITION - 50;
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    // The properties of a class in the order they are written, which is that of the constructor every one of them is
    // given to, or null for a class that is left to Micronaut Serialization
    private static @Nullable List<Property> properties(TypeScriptClassElement type, int depth) {
        if (depth > DEEPEST || !type.isData() || type.isAbstract() || type.getArrayDimensions() != 0 || !type.getTypeArguments().isEmpty()
            || type.getEnclosingType().isPresent() || !type.getInterfaces().isEmpty()
            || type.getSuperType().filter(extended -> !extended.getName().equals(Object.class.getName())).isPresent()
            || VARIABLES.matcher(type.getName().split("\\.")[0]).matches() || !saysNothing(type)) {
            return null;
        }
        MethodElement constructor = type.getPrimaryConstructor().orElse(null);
        Map<String, PropertyElement> declared = new HashMap<>();
        type.getBeanProperties().forEach(property -> declared.put(property.getName(), property));
        if (constructor == null || constructor.getParameters().length == 0 || constructor.getParameters().length != declared.size()) {
            return null;
        }
        List<Property> properties = new ArrayList<>();
        for (ParameterElement parameter : constructor.getParameters()) {
            PropertyElement property = declared.get(parameter.getName());
            Property written = property == null || !property.getType().getName().equals(parameter.getType().getName()) || !saysNothing(parameter)
                ? null : property(property, depth);
            if (written == null) {
                return null;
            }
            properties.add(written);
        }
        return properties;
    }

    private static @Nullable Property property(PropertyElement property, int depth) {
        MethodElement getter = property.getReadMethod().orElse(null);
        ClassElement type = property.getType();
        if (getter == null || property.isExcluded() || type.getArrayDimensions() != 0) {
            return null;
        }
        if (SCALARS.containsKey(type.getName()) || type.getName().equals(STRING)) {
            return new Property(property.getName(), getter.getName(), type.getName(), null, null);
        }
        if (type.getName().equals(LIST)) {
            ClassElement element = type.getFirstTypeArgument().orElse(null);
            return element != null && element.getArrayDimensions() == 0 && element.getName().equals(STRING) && saysNothing(element.getTypeAnnotationMetadata())
                ? new Property(property.getName(), getter.getName(), LIST, null, null) : null;
        }
        List<Property> nested = type instanceof TypeScriptClassElement held ? properties(held, depth + 1) : null;
        return nested == null ? null : new Property(property.getName(), getter.getName(), type.getName(), nested, serializerOf(type));
    }

    // the name of the serializer Micronaut Serialization generates for a class
    private static String serializerOf(ClassElement type) {
        return type.stringValue(SERDE_CONFIG, GENERATED_SERIALIZER).orElseGet(() -> type.getPackageName() + ".Serde" + type.getSimpleName() + "Serializer");
    }

    // Whether neither a class nor any of its members has an annotation that may say how its objects are serialized
    private static boolean saysNothing(TypeScriptClassElement type) {
        if (!saysNothing(type.getAnnotationMetadata())
            || Stream.of("includes", "excludes", "excludedAnnotations").anyMatch(member -> type.stringValues(Introspected.class, member).length > 0)) {
            return false;
        }
        Stream<Element> members = Stream.concat(
            Stream.concat(Stream.of(type.getPackage()), type.getPrimaryConstructor().stream()),
            Stream.concat(type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance()).stream(), type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance()).stream()));
        return members.allMatch(TypeScriptListSerializerVisitor::saysNothing) && type.getBeanProperties().stream().allMatch(property -> saysNothing(property)
            && property.getReadMethod().map(TypeScriptListSerializerVisitor::saysNothing).orElse(true)
            && property.getWriteMethod().map(TypeScriptListSerializerVisitor::saysNothing).orElse(true)
            && property.getField().map(TypeScriptListSerializerVisitor::saysNothing).orElse(true));
    }

    private static boolean saysNothing(Element element) {
        return saysNothing(element.getAnnotationMetadata());
    }

    private static boolean saysNothing(AnnotationMetadata metadata) {
        return Stream.concat(metadata.getAnnotationNames().stream(), metadata.getStereotypeAnnotationNames().stream())
            .allMatch(name -> name.equals(SERDE_CONFIG)
                ? metadata.booleanValue(SERDE_CONFIG, GENERATES_SERIALIZER).orElse(true)
                    && metadata.getValues(SERDE_CONFIG).keySet().stream().allMatch(member -> member.toString().startsWith(GENERATED_PREFIX))
                : name.equals(SERDEABLE) || name.startsWith(SERDEABLE + "$") ? metadata.getValues(name).isEmpty()
                : OTHER_ANNOTATIONS.stream().anyMatch(other -> other.endsWith(".") ? name.startsWith(other) : name.equals(other) || name.startsWith(other + "$")));
    }

    private static int count(List<Property> properties) {
        return properties.stream().mapToInt(property -> 1 + (property.nested() == null ? 0 : count(property.nested()))).sum();
    }

    /**
     * What is written of a property.
     *
     * @param name Its name, which is its key
     * @param getter The method of the Java type that reads it
     * @param type The name of its Java type
     * @param nested The properties of the object it holds, or null where it holds none
     * @param serializer The name of the serializer Micronaut Serialization generates for that object, or null
     */
    private record Property(String name, String getter, String type, @Nullable List<Property> nested, @Nullable String serializer) {
    }

    /**
     * The source of the serializer of a list of a class.
     */
    private static final class Source {

        private static final String HEAD = """
            package %1$s;

            import io.micronaut.context.annotation.Secondary;
            import io.micronaut.core.annotation.AnnotationMetadata;
            import io.micronaut.core.annotation.Internal;
            import io.micronaut.core.type.Argument;
            import io.micronaut.serde.Encoder;
            import io.micronaut.serde.FormatConfiguration;
            import io.micronaut.serde.FormattedSerializer;
            import io.micronaut.serde.Serializer;
            import io.micronaut.serde.config.SerializationConfiguration;
            import io.micronaut.serde.config.annotation.SerdeConfig;
            import io.micronaut.serde.exceptions.SerdeException;
            import io.micronaut.serde.exceptions.path.ReferencePath;
            import java.io.IOException;
            import java.lang.Boolean;
            import java.lang.Class;
            import java.lang.Double;
            import java.lang.Error;
            import java.lang.Integer;
            import java.lang.Iterable;
            import java.lang.Long;
            import java.lang.Override;
            import java.lang.RuntimeException;
            import java.lang.String;
            import java.lang.SuppressWarnings;
            import java.lang.Throwable;
            import java.util.Collection;
            import java.util.List;
            import java.util.stream.Stream;
            import javax.annotation.processing.Generated;
            import jakarta.inject.Inject;
            import jakarta.inject.Singleton;

            /** Serializes a list of {@link %2$s} in one loop, where Micronaut Serialization would use the serializers it generates. */
            @Singleton
            @Secondary
            @Internal
            @Generated("Micronaut")
            @SuppressWarnings({"rawtypes", "unchecked", "NullAway"})
            public final class %3$s implements FormattedSerializer<Iterable<%2$s>> {

            """;
        private static final String CREATION = """
                // null in the bean, which only creates the serializers of the lists it is asked for
                private final Argument element;
                // whether what is null is written, and what is empty
                private final boolean nulls;
                private final boolean empties;

                @Inject
                public %2$s() {
                    this(null, false, false);
                }

                private %2$s(Argument element, boolean nulls, boolean empties) {
                    this.element = element;
                    this.nulls = nulls;
                    this.empties = empties;
                }

                @Override
                public Serializer<Iterable<%1$s>> createSpecific(Serializer.EncoderContext context, Argument<? extends Iterable<%1$s>> type)
                    throws SerdeException {
                    Serializer others = forEveryList(context, type).createSpecific(context, type);
                    Argument<?>[] elements = type.getTypeParameters();
                    SerdeConfig.SerInclude inclusion = context.getSerializationConfiguration().map(SerializationConfiguration::getInclusion)
                        .orElse(SerdeConfig.SerInclude.ALWAYS);
                    boolean withNulls = inclusion == SerdeConfig.SerInclude.ALWAYS || inclusion == SerdeConfig.SerInclude.USE_DEFAULTS;
                    boolean withEmpties = withNulls || inclusion == SerdeConfig.SerInclude.NON_NULL || inclusion == SerdeConfig.SerInclude.NON_ABSENT;
                    return (withEmpties || inclusion == SerdeConfig.SerInclude.NON_EMPTY)
                        && elements.length == 1 && elements[0].getType() == %1$s.class && !configured(type) && !configured(elements[0])
                        && SerializationConfiguration.DEFAULT_FEATURES.equals(context.getFeatures())
                        && others.getClass().getName().equals("io.micronaut.serde.support.serializers.CustomizedIterableSerializer")
                        && uses(context, elements[0], "%3$s")""";
        private static final String METHODS = """
                        ? new %2$s(elements[0], withNulls, withEmpties) : others;
                }

                @Override
                public Serializer<Iterable<%1$s>> createSpecific(Serializer.EncoderContext context, Argument<? extends Iterable<%1$s>> type,
                                                                 FormatConfiguration format) throws SerdeException {
                    Serializer others = forEveryList(context, type);
                    return others instanceof FormattedSerializer formatted ? formatted.createSpecific(context, type, format) : others.createSpecific(context, type);
                }

                // the serializer of a list whose element says nothing of how it is serialized
                private static Serializer forEveryList(Serializer.EncoderContext context, Argument<?> type) throws SerdeException {
                    return context.findSerializer((Argument) Argument.of(type.getType(), Argument.OBJECT_ARGUMENT));
                }

                // whether an annotation where the list is declared says how it is serialized
                private static boolean configured(Argument<?> type) {
                    AnnotationMetadata metadata = type.getAnnotationMetadata();
                    return !metadata.getValues(SerdeConfig.class.getName()).isEmpty()
                        || Stream.concat(metadata.getAnnotationNames().stream(), metadata.getStereotypeAnnotationNames().stream())
                            .anyMatch(name -> name.startsWith(SerdeConfig.class.getName() + "$"));
                }

                private static boolean uses(Serializer.EncoderContext context, Argument type, String serializer) throws SerdeException {
                    return context.findSerializer(type).createSpecific(context, type).getClass().getName().equals(serializer);
                }

                @Override
                public boolean isEmpty(Serializer.EncoderContext context, Iterable<%1$s> values) {
                    return values == null || (values instanceof Collection<?> collection ? collection.isEmpty() : !values.iterator().hasNext());
                }

                @Override
                public boolean isAbsent(Serializer.EncoderContext context, Iterable<%1$s> values) {
                    return values == null;
                }

                // The failure with where it was, as the serializers of Micronaut Serialization say it: the place in the list
                // of strings that was being written, the property, and the place of the object in the list
                private static IOException failed(Throwable error, Argument<?> type, Iterable<?> values, int index, int at, List<String> strings, int string) {
                    Throwable failure = error;
                    if (strings != null && failure instanceof SerdeException described) {
                        described.getPath().add(ReferencePath.ofCollection(strings.getClass(), PATHS[at][PATHS[at].length - 1], string));
                    }
                    for (int i = at < 0 ? -1 : PATHS[at].length - 1; i >= 0; i--) {
                        Argument<?> property = PATHS[at][i];
                        Class<?> owner = i == 0 ? %1$s.class : PATHS[at][i - 1].getType();
                        SerdeException described = failure instanceof SerdeException known ? known
                            : new SerdeException("Error getting property [" + property + "] of type [" + owner + "]: " + failure.getMessage(), failure);
                        described.getPath().add(ReferencePath.ofProperty(owner, property));
                        failure = described;
                    }
                    if (failure instanceof SerdeException described) {
                        described.getPath().add(ReferencePath.ofCollection(values.getClass(), type, index));
                    }
                    if (failure instanceof RuntimeException unchecked) {
                        throw unchecked;
                    }
                    if (failure instanceof Error unchecked) {
                        throw unchecked;
                    }
                    return failure instanceof IOException known ? known : new IOException(failure);
                }

                @Override
                public void serialize(Encoder encoder, Serializer.EncoderContext context, Argument<? extends Iterable<%1$s>> type,
                                      Iterable<%1$s> values) throws IOException {
                    if (element == null) {
                        createSpecific(context, type).serialize(encoder, context, type, values);
                        return;
                    }
                    int index = 0;
                    // the property that is being written, by its place in PATHS
                    int at = -1;
                    // the list of strings that is being written, and the place in it, which counts no null
                    List<String> strings = null;
                    int string = 0;
                    try (Encoder array = encoder.encodeArray(type)) {
                        try {
                            // Every value is written here, and not by a method for each object: the virtual machine
                            // compiles such a method by itself, and a list took a third longer
                            for (%1$s v : values) {
                                if (v == null) {
                                    array.encodeNull();
                                } else {
                                    Encoder e = array.encodeObject(element);
            """;
        private static final String END = """
                                    at = -1;
                                    e.finishStructure();
                                }
                                index++;
                            }
                        } catch (Throwable error) {
                            throw failed(error, type, values, index, at, strings, string);
                        }
                    }
                }
            }
            """;

        private final String type;
        private final String serializer;
        private final StringBuilder arguments = new StringBuilder();
        private final StringBuilder paths = new StringBuilder();
        private final StringBuilder checks = new StringBuilder();
        private final StringBuilder body = new StringBuilder();
        private int count;

        Source(String type, String serializer) {
            this.type = type;
            this.serializer = serializer;
        }

        String write(String packageName, String simpleName, List<Property> properties) {
            write(properties, "v", "e", "", "                        ");
            return HEAD.formatted(packageName, type, simpleName)
                + arguments
                + "    // what each value is reached by, for an error\n"
                + "    private static final Argument<?>[][] PATHS = {\n" + paths + "    };\n\n"
                + CREATION.formatted(type, simpleName, serializer).indent(4).stripTrailing() + checks + '\n'
                + METHODS.formatted(type, simpleName) + body + END;
        }

        // The statements that write the properties of the object a variable holds with the encoder another holds
        private void write(List<Property> properties, String object, String encoder, String path, String indent) {
            for (Property property : properties) {
                int at = count++;
                String argument = "P" + at;
                String here = path.isEmpty() ? argument : path + ", " + argument;
                paths.append("        {").append(here).append("},\n");
                line(indent, "at = " + at + ";");
                String value = "p" + at;
                String read = object + "." + property.getter() + "()";
                String key = encoder + ".encodeKey(" + quoted(property.name()) + ");";
                String scalar = SCALARS.get(property.type());
                if (scalar != null && property.type().indexOf('.') < 0) {
                    argument(argument, "Argument.of(" + primitive(scalar) + ".class)", property);
                    line(indent, key);
                    line(indent, encoder + "." + scalar + "(" + read + ");");
                    continue;
                }
                line(indent, declared(property) + " " + value + " = " + read + ";");
                // what may be left out by the setting for what is included: null, and what is empty
                line(indent, "if (" + value + " == null) {");
                line(indent, "    if (nulls) {");
                line(indent, "        " + key);
                line(indent, "        " + encoder + ".encodeNull();");
                line(indent, "    }");
                boolean mayBeEmpty = property.type().equals(STRING) || property.type().equals(LIST);
                line(indent, mayBeEmpty ? "} else if (empties || !" + value + ".isEmpty()) {" : "} else {");
                String inner = indent + "    ";
                line(inner, key);
                if (scalar != null) {
                    argument(argument, "Argument.of(" + primitive(scalar) + ".class)", property);
                    line(inner, encoder + "." + scalar + "(" + value + ");");
                } else if (property.type().equals(STRING)) {
                    argument(argument, "Argument.of(String.class)", property);
                    line(inner, encoder + ".encodeString(" + value + ");");
                } else if (property.type().equals(LIST)) {
                    argument(argument, "Argument.of(List.class, new Argument[] {Argument.ofTypeVariable(String.class, \"E\")})", property);
                    checks.append("\n            && uses(context, ").append(argument).append(", \"io.micronaut.serde.support.serializers.StringIterableSerializer\")");
                    line(inner, "Encoder l" + at + " = " + encoder + ".encodeArray(" + argument + ");");
                    line(inner, "strings = " + value + ";");
                    line(inner, "string = 0;");
                    line(inner, "for (String s : " + value + ") {");
                    line(inner, "    if (s == null) {");
                    line(inner, "        l" + at + ".encodeNull();");
                    line(inner, "    } else {");
                    line(inner, "        l" + at + ".encodeString(s);");
                    line(inner, "        string++;");
                    line(inner, "    }");
                    line(inner, "}");
                    line(inner, "strings = null;");
                    line(inner, "l" + at + ".finishStructure();");
                } else {
                    argument(argument, "Argument.of(" + property.type() + ".class)", property);
                    checks.append("\n            && uses(context, ").append(argument).append(", \"").append(property.serializer()).append("\")");
                    line(inner, "Encoder e" + at + " = " + encoder + ".encodeObject(" + argument + ");");
                    write(property.nested() == null ? List.of() : property.nested(), value, "e" + at, here, inner);
                    line(inner, "at = " + at + ";");
                    line(inner, "e" + at + ".finishStructure();");
                }
                line(indent, "}");
            }
        }

        private void argument(String name, String type, Property property) {
            arguments.append("    private static final Argument ").append(name).append(" = ").append(type).append(".withName(").append(quoted(property.name())).append(");\n");
        }

        private void line(String indent, String line) {
            body.append(indent).append(line).append('\n');
        }

        private static String declared(Property property) {
            return property.type().equals(LIST) ? "List<String>" : property.nested() != null ? property.type() : simple(property.type());
        }

        // the primitive type an encoder's method writes, which an error names for a Long too
        private static String primitive(String method) {
            return method.substring("encode".length()).toLowerCase(Locale.ROOT);
        }

        private static String simple(String type) {
            return type.substring(type.lastIndexOf('.') + 1);
        }

        private static String quoted(String text) {
            return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
    }
}
