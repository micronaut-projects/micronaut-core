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
import io.micronaut.context.annotation.Secondary;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.beans.visitor.IntrospectedTypeElementVisitor;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.Generated;
import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Writes the serializer of a list of a data class that Micronaut Serialization writes a serializer of. What
 * Micronaut Serialization has for the list calls the serializer of the element for each, and that one calls a
 * serializer for each list of strings and each object the element holds. The serializer written here makes the same
 * calls of the {@code Encoder} in one loop, which takes about 15% off a response with a list of 50 objects.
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
    // What a type cannot be called: the serializer inherits a type of this name, which Java reads the name as
    private static final String INHERITED_TYPE = "EncoderContext";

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
        ClassDef serializer = new Definition(type, type.getName() + NAME_SUFFIX).define(properties);
        SourceGenerators.findByLanguage(context.getLanguage())
            .orElseThrow(() -> new IllegalStateException("The Java source generator of Micronaut Sourcegen is not on the processor path"))
            .write(serializer, context, type);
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
            || type.getSimpleName().equals(INHERITED_TYPE) || type.getName().indexOf('$') >= 0 || !saysNothing(type)) {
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
        // the Java source generator of Sourcegen reads a dollar sign in the name of a method as a place to fill
        if (getter == null || getter.getName().indexOf('$') >= 0 || property.isExcluded() || type.getArrayDimensions() != 0) {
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
     * The serializer of a list of a class, as the model of Micronaut Sourcegen that the Java source is written from.
     */
    private static final class Definition {

        private static final ClassTypeDef ARGUMENT = ClassTypeDef.of(Argument.class);
        private static final ClassTypeDef METADATA = ClassTypeDef.of(AnnotationMetadata.class);
        // by its name: of a class, the model gives a method of any number of values an array of what it declares,
        // and a list of an Object[] is no list of lists
        private static final ClassTypeDef LISTS = ClassTypeDef.of(LIST);
        private static final ClassTypeDef COLLECTION = ClassTypeDef.of(Collection.class);
        private static final ClassTypeDef THROWABLE = ClassTypeDef.of(Throwable.class);
        private static final ClassTypeDef IO_EXCEPTION = ClassTypeDef.of(IOException.class);
        private static final ClassTypeDef ENCODER = ClassTypeDef.of("io.micronaut.serde.Encoder");
        private static final ClassTypeDef SERIALIZER = ClassTypeDef.of("io.micronaut.serde.Serializer");
        private static final ClassTypeDef CONTEXT = ClassTypeDef.of("io.micronaut.serde.Serializer.EncoderContext");
        private static final ClassTypeDef FORMATTED_SERIALIZER = ClassTypeDef.of("io.micronaut.serde.FormattedSerializer");
        private static final ClassTypeDef FORMAT = ClassTypeDef.of("io.micronaut.serde.FormatConfiguration");
        private static final ClassTypeDef CONFIGURATION = ClassTypeDef.of(SERIALIZATION_CONFIGURATION);
        private static final ClassTypeDef INCLUSION = ClassTypeDef.of(SERDE_CONFIG + ".SerInclude");
        private static final ClassTypeDef SERDE_EXCEPTION = ClassTypeDef.of("io.micronaut.serde.exceptions.SerdeException");
        private static final ClassTypeDef REFERENCE_PATH = ClassTypeDef.of("io.micronaut.serde.exceptions.path.ReferencePath");
        private static final TypeDef BOOLEAN = TypeDef.Primitive.BOOLEAN;
        private static final TypeDef INT = TypeDef.Primitive.INT;
        private static final TypeDef STRINGS = TypeDef.parameterized(List.class, String.class);
        private static final TypeDef ARGUMENTS = TypeDef.parameterized(LISTS, ARGUMENT);
        private static final TypeDef PATHS_TYPE = TypeDef.parameterized(LISTS, ARGUMENTS);

        // null in the bean, which only creates the serializers of the lists it is asked for
        private static final FieldDef ELEMENT = FieldDef.builder("element", ARGUMENT).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();
        // whether what is null is written, and what is empty
        private static final FieldDef NULLS = FieldDef.builder("nulls", BOOLEAN).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();
        private static final FieldDef EMPTIES = FieldDef.builder("empties", BOOLEAN).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();

        // what serialize keeps for an error: the place of the object in the list, the property that is being written
        // by its place in PATHS, the list of strings that is being written, and the place in it, which counts no null
        private static final VariableDef.Local INDEX = new VariableDef.Local("index", INT);
        private static final VariableDef.Local AT = new VariableDef.Local("at", INT);
        private static final VariableDef.Local WRITTEN_STRINGS = new VariableDef.Local("strings", STRINGS);
        private static final VariableDef.Local STRING_INDEX = new VariableDef.Local("string", INT);

        private final ClassTypeDef type;
        private final ClassTypeDef serializerType;
        private final String elementSerializer;
        private final TypeDef values;
        private final TypeDef listArgument;
        // the argument of each value, in the order they are written
        private final List<FieldDef> arguments = new ArrayList<>();
        // the arguments each value is reached by, for an error
        private final List<ExpressionDef> paths = new ArrayList<>();
        // the arguments that are given to an encoder, each with the serializer that would have been used for it
        private final Map<ExpressionDef, String> serializers = new LinkedHashMap<>();

        Definition(ClassElement type, String name) {
            this.type = ClassTypeDef.of(type.getName());
            this.serializerType = ClassTypeDef.of(name);
            this.elementSerializer = serializerOf(type);
            this.values = TypeDef.parameterized(ClassTypeDef.of(Iterable.class), this.type);
            this.listArgument = TypeDef.parameterized(ARGUMENT, TypeDef.wildcardSubtypeOf(values));
        }

        ClassDef define(List<Property> properties) {
            // first, as it finds the arguments the other members name
            MethodDef serialize = serialize(properties);
            return ClassDef.builder(serializerType.getName()).addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addJavadoc("Serializes a list in one loop, where Micronaut Serialization would use the serializers it generates.")
                .addAnnotation(Singleton.class).addAnnotation(Secondary.class).addAnnotation(Internal.class)
                .addAnnotation(AnnotationDef.builder(Generated.class).addMember("value", "Micronaut").build())
                .addAnnotation(AnnotationDef.builder(SuppressWarnings.class).addMember("value", List.of("rawtypes", "unchecked", "NullAway")).build())
                .addSuperinterface(TypeDef.parameterized(FORMATTED_SERIALIZER, values))
                .addFields(arguments)
                .addField(FieldDef.builder("PATHS", PATHS_TYPE).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL).initializer(LISTS.invokeStatic("of", LISTS, paths)).build())
                .addField(ELEMENT).addField(NULLS).addField(EMPTIES)
                .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addAnnotation(Inject.class)
                    .build((self, parameters) -> constructed(self, ExpressionDef.nullValue(), ExpressionDef.falseValue(), ExpressionDef.falseValue())))
                .addMethod(MethodDef.constructor().addModifiers(Modifier.PRIVATE)
                    .addParameter(ELEMENT.getName(), ARGUMENT).addParameter(NULLS.getName(), BOOLEAN).addParameter(EMPTIES.getName(), BOOLEAN)
                    .build((self, parameters) -> constructed(self, parameters.get(0), parameters.get(1), parameters.get(2))))
                .addMethod(createSpecific()).addMethod(createSpecificOfFormat())
                .addMethod(forEveryList()).addMethod(configured()).addMethod(namesSettings()).addMethod(uses())
                .addMethod(isEmpty()).addMethod(isAbsent())
                .addMethod(serialize).addMethod(failed()).addMethod(closeAfter())
                .build();
        }

        private static StatementDef constructed(VariableDef.This self, ExpressionDef element, ExpressionDef nulls, ExpressionDef empties) {
            return StatementDef.multi(self.field(ELEMENT).assign(element), self.field(NULLS).assign(nulls), self.field(EMPTIES).assign(empties));
        }

        // This serializer where the list would have had the one for every list and the element and what it holds those
        // that Micronaut Serialization generated, and else what the list would have had
        private MethodDef createSpecific() {
            return overriding("createSpecific").addThrows(SERDE_EXCEPTION)
                .addParameter("context", CONTEXT).addParameter("type", listArgument).returns(TypeDef.parameterized(SERIALIZER, values))
                .build((self, parameters) -> {
                    VariableDef context = parameters.get(0);
                    VariableDef list = parameters.get(1);
                    VariableDef.Local others = new VariableDef.Local("others", SERIALIZER);
                    VariableDef.Local elements = new VariableDef.Local("elements", ARGUMENTS);
                    VariableDef.Local configuration = new VariableDef.Local("configuration", TypeDef.parameterized(ClassTypeDef.of(Optional.class), CONFIGURATION));
                    VariableDef.Local inclusion = new VariableDef.Local("inclusion", INCLUSION);
                    VariableDef.Local withNulls = new VariableDef.Local("withNulls", BOOLEAN);
                    VariableDef.Local withEmpties = new VariableDef.Local("withEmpties", BOOLEAN);
                    ExpressionDef first = elements.invoke("get", ARGUMENT, ExpressionDef.constant(0));
                    ExpressionDef.ConditionExpressionDef generated = withEmpties.isTrue().or(is(inclusion, "NON_EMPTY"))
                        .and(elements.invoke("size", INT).equalsReferentially(ExpressionDef.constant(1)))
                        .and(first.invoke("getType", TypeDef.CLASS).equalsReferentially(literal(type)))
                        .and(serializerType.invokeStatic("configured", BOOLEAN, list).isFalse())
                        .and(serializerType.invokeStatic("configured", BOOLEAN, first).isFalse())
                        .and(CONFIGURATION.getStaticField("DEFAULT_FEATURES", TypeDef.of(Set.class)).invoke("equals", BOOLEAN, context.invoke("getFeatures", TypeDef.of(Set.class))).isTrue())
                        .and(nameOfClass(others).invoke("equals", BOOLEAN, ExpressionDef.constant("io.micronaut.serde.support.serializers.CustomizedIterableSerializer")).isTrue())
                        .and(uses(context, first, elementSerializer));
                    for (Map.Entry<ExpressionDef, String> held : serializers.entrySet()) {
                        generated = generated.and(uses(context, held.getKey(), held.getValue()));
                    }
                    return StatementDef.multi(
                        others.defineAndAssign(serializerType.invokeStatic("forEveryList", SERIALIZER, context, list).invoke("createSpecific", SERIALIZER, context, list)),
                        elements.defineAndAssign(ClassTypeDef.of(Arrays.class).invokeStatic("asList", LISTS, list.invoke("getTypeParameters", ARGUMENT.array()))),
                        configuration.defineAndAssign(context.invoke("getSerializationConfiguration", configuration.type())),
                        inclusion.defineAndAssign(configuration.invoke("isPresent", BOOLEAN).isTrue()
                            .doIfElse(configuration.invoke("get", CONFIGURATION).invoke("getInclusion", INCLUSION), INCLUSION.getStaticField("ALWAYS", INCLUSION))),
                        withNulls.defineAndAssign(is(inclusion, "ALWAYS").or(is(inclusion, "USE_DEFAULTS"))),
                        withEmpties.defineAndAssign(withNulls.isTrue().or(is(inclusion, "NON_NULL")).or(is(inclusion, "NON_ABSENT"))),
                        generated.doIf(serializerType.instantiate(first, withNulls, withEmpties).returning()),
                        others.returning());
                });
        }

        private MethodDef createSpecificOfFormat() {
            return overriding("createSpecific").addThrows(SERDE_EXCEPTION)
                .addParameter("context", CONTEXT).addParameter("type", listArgument).addParameter("format", FORMAT).returns(TypeDef.parameterized(SERIALIZER, values))
                .build((self, parameters) -> serializerType.invokeStatic("forEveryList", SERIALIZER, parameters.get(0), parameters.get(1)).newLocal("others", others -> StatementDef.multi(
                    others.instanceOf(FORMATTED_SERIALIZER).doIf(others.cast(FORMATTED_SERIALIZER).invoke("createSpecific", SERIALIZER, parameters).returning()),
                    others.invoke("createSpecific", SERIALIZER, parameters.get(0), parameters.get(1)).returning())));
        }

        // the serializer of a list whose element says nothing of how it is serialized
        private static MethodDef forEveryList() {
            return MethodDef.builder("forEveryList").addModifiers(Modifier.PRIVATE, Modifier.STATIC).addThrows(SERDE_EXCEPTION)
                .addParameter("context", CONTEXT).addParameter("type", ARGUMENT).returns(SERIALIZER)
                .buildStatic(parameters -> parameters.get(0).invoke("findSerializer", SERIALIZER, ARGUMENT.invokeStatic("of", ARGUMENT,
                    parameters.get(1).invoke("getType", TypeDef.CLASS), ARGUMENT.getStaticField("OBJECT_ARGUMENT", ARGUMENT))).returning());
        }

        // whether an annotation where the list is declared says how it is serialized
        private MethodDef configured() {
            return MethodDef.builder("configured").addModifiers(Modifier.PRIVATE, Modifier.STATIC).addParameter("type", ARGUMENT).returns(BOOLEAN)
                .buildStatic(parameters -> parameters.get(0).invoke("getAnnotationMetadata", METADATA).newLocal("metadata", metadata ->
                    metadata.invoke("getValues", TypeDef.of(Map.class), ExpressionDef.constant(SERDE_CONFIG)).invoke("isEmpty", BOOLEAN).isFalse()
                        .or(serializerType.invokeStatic("namesSettings", BOOLEAN, metadata.invoke("getAnnotationNames", TypeDef.of(Set.class))).isTrue())
                        .or(serializerType.invokeStatic("namesSettings", BOOLEAN, metadata.invoke("getStereotypeAnnotationNames", TypeDef.of(Set.class))).isTrue())
                        .returning()));
        }

        private static MethodDef namesSettings() {
            return MethodDef.builder("namesSettings").addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .addParameter("annotations", TypeDef.parameterized(Set.class, String.class)).returns(BOOLEAN)
                .buildStatic(parameters -> StatementDef.multi(
                    forEach(parameters.get(0), "names", "name", TypeDef.STRING, name ->
                        name.invoke("startsWith", BOOLEAN, ExpressionDef.constant(SERDE_CONFIG + "$")).isTrue().doIf(ExpressionDef.trueValue().returning())),
                    ExpressionDef.falseValue().returning()));
        }

        private static MethodDef uses() {
            return MethodDef.builder("uses").addModifiers(Modifier.PRIVATE, Modifier.STATIC).addThrows(SERDE_EXCEPTION)
                .addParameter("context", CONTEXT).addParameter("type", ARGUMENT).addParameter("serializer", TypeDef.STRING).returns(BOOLEAN)
                .buildStatic(parameters -> nameOfClass(parameters.get(0).invoke("findSerializer", SERIALIZER, parameters.get(1)).invoke("createSpecific", SERIALIZER, parameters.get(0), parameters.get(1)))
                    .invoke("equals", BOOLEAN, parameters.get(2)).returning());
        }

        private ExpressionDef.ConditionExpressionDef uses(ExpressionDef context, ExpressionDef argument, String serializer) {
            return serializerType.invokeStatic("uses", BOOLEAN, context, argument, ExpressionDef.constant(serializer)).isTrue();
        }

        private MethodDef isEmpty() {
            return overriding("isEmpty").addParameter("context", CONTEXT).addParameter("values", values).returns(BOOLEAN)
                .build((self, parameters) -> {
                    VariableDef list = parameters.get(1);
                    return StatementDef.multi(
                        list.isNull().doIf(ExpressionDef.trueValue().returning()),
                        list.instanceOf(COLLECTION).doIf(list.cast(COLLECTION).invoke("isEmpty", BOOLEAN).returning()),
                        list.invoke("iterator", TypeDef.of(Iterator.class)).invoke("hasNext", BOOLEAN).isFalse().returning());
                });
        }

        private MethodDef isAbsent() {
            return overriding("isAbsent").addParameter("context", CONTEXT).addParameter("values", values).returns(BOOLEAN)
                .build((self, parameters) -> parameters.get(1).isNull().returning());
        }

        // Every value is written in the loop, and not by a method for each object: the virtual machine compiles such a
        // method by itself, and a list took a third longer
        private MethodDef serialize(List<Property> properties) {
            return overriding("serialize").addThrows(IO_EXCEPTION)
                .addParameter("encoder", ENCODER).addParameter("context", CONTEXT).addParameter("type", listArgument).addParameter("values", values)
                .build((self, parameters) -> {
                    VariableDef encoder = parameters.get(0);
                    VariableDef context = parameters.get(1);
                    VariableDef list = parameters.get(2);
                    VariableDef objects = parameters.get(3);
                    VariableDef.Local array = new VariableDef.Local("array", ENCODER);
                    VariableDef.Local object = new VariableDef.Local("object", ENCODER);
                    StatementDef each = forEach(objects, "objects", "value", type, value -> StatementDef.multi(
                        value.ifNull(array.invoke("encodeNull", TypeDef.VOID), StatementDef.multi(
                            object.defineAndAssign(array.invoke("encodeObject", ENCODER, self.field(ELEMENT))),
                            written(self, properties, value, object, List.of()),
                            AT.assign(ExpressionDef.constant(-1)),
                            object.invoke("finishStructure", TypeDef.VOID))),
                        next(INDEX)));
                    return StatementDef.multi(
                        self.field(ELEMENT).ifNull(StatementDef.multi(
                            self.invoke("createSpecific", SERIALIZER, context, list).invoke("serialize", TypeDef.VOID, parameters),
                            new StatementDef.Return(null))),
                        INDEX.defineAndAssign(ExpressionDef.constant(0)),
                        AT.defineAndAssign(ExpressionDef.constant(-1)),
                        WRITTEN_STRINGS.defineAndAssign(ExpressionDef.nullValue()),
                        STRING_INDEX.defineAndAssign(ExpressionDef.constant(0)),
                        array.defineAndAssign(encoder.invoke("encodeArray", ENCODER, list)),
                        // as a try statement with the array as its resource, which the model has none of: it is closed
                        // too where saying what failed fails itself
                        each.doTry().doCatch(Throwable.class, error ->
                                serializerType.invokeStatic("failed", IO_EXCEPTION, error, list, objects, INDEX, AT, WRITTEN_STRINGS, STRING_INDEX).doThrow())
                            .doTry().doCatch(Throwable.class, failure -> StatementDef.multi(
                                serializerType.invokeStatic("closeAfter", TypeDef.VOID, failure, array), failure.doThrow())),
                        array.invoke("close", TypeDef.VOID));
                });
        }

        // The statements that write the properties of the object a variable holds with the encoder another holds
        private StatementDef written(VariableDef.This self, List<Property> properties, ExpressionDef object, ExpressionDef encoder, List<ExpressionDef> path) {
            List<StatementDef> statements = new ArrayList<>();
            for (Property property : properties) {
                int place = arguments.size();
                String scalar = SCALARS.get(property.type());
                TypeDef declared = declared(property);
                FieldDef field = FieldDef.builder("P" + place, ARGUMENT).addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .initializer(argument(property, scalar, declared).invoke("withName", ARGUMENT, ExpressionDef.constant(property.name()))).build();
                arguments.add(field);
                ExpressionDef argument = serializerType.getStaticField(field);
                List<ExpressionDef> here = Stream.concat(path.stream(), Stream.of(argument)).toList();
                paths.add(LISTS.invokeStatic("of", LISTS, here));
                statements.add(AT.assign(ExpressionDef.constant(place)));
                StatementDef key = encoder.invoke("encodeKey", TypeDef.VOID, ExpressionDef.constant(property.name()));
                ExpressionDef read = object.invoke(property.getter(), declared);
                if (scalar != null && declared.isPrimitive()) {
                    statements.add(key);
                    statements.add(encoder.invoke(scalar, TypeDef.VOID, read));
                    continue;
                }
                VariableDef.Local value = new VariableDef.Local("value" + place, declared);
                StatementDef some;
                if (scalar != null) {
                    some = encoder.invoke(scalar, TypeDef.VOID, value);
                } else if (property.type().equals(STRING)) {
                    some = encoder.invoke("encodeString", TypeDef.VOID, value);
                } else if (property.nested() == null) {
                    some = writtenStrings(encoder, argument, value);
                } else {
                    serializers.put(argument, Objects.requireNonNull(property.serializer()));
                    VariableDef.Local nested = new VariableDef.Local("object" + place, ENCODER);
                    some = StatementDef.multi(
                        nested.defineAndAssign(encoder.invoke("encodeObject", ENCODER, argument)),
                        written(self, property.nested(), value, nested, here),
                        AT.assign(ExpressionDef.constant(place)),
                        nested.invoke("finishStructure", TypeDef.VOID));
                }
                // what may be left out by the setting for what is included: null, and what is empty
                some = StatementDef.multi(key, some);
                if (property.type().equals(STRING) || property.type().equals(LIST)) {
                    some = self.field(EMPTIES).isTrue().or(value.invoke("isEmpty", BOOLEAN).isFalse()).doIf(some);
                }
                statements.add(value.defineAndAssign(read));
                statements.add(value.ifNull(self.field(NULLS).ifTrue(StatementDef.multi(key, encoder.invoke("encodeNull", TypeDef.VOID))), some));
            }
            return StatementDef.multi(statements);
        }

        private StatementDef writtenStrings(ExpressionDef encoder, ExpressionDef argument, VariableDef value) {
            serializers.put(argument, "io.micronaut.serde.support.serializers.StringIterableSerializer");
            VariableDef.Local texts = new VariableDef.Local("texts", ENCODER);
            return StatementDef.multi(
                texts.defineAndAssign(encoder.invoke("encodeArray", ENCODER, argument)),
                WRITTEN_STRINGS.assign(value),
                STRING_INDEX.assign(ExpressionDef.constant(0)),
                forEach(value, "each", "text", TypeDef.STRING, text -> text.ifNull(
                    texts.invoke("encodeNull", TypeDef.VOID),
                    StatementDef.multi(texts.invoke("encodeString", TypeDef.VOID, text), next(STRING_INDEX)))),
                WRITTEN_STRINGS.assign(ExpressionDef.nullValue()),
                texts.invoke("finishStructure", TypeDef.VOID));
        }

        // The failure with where it was, as the serializers of Micronaut Serialization say it: the place in the list
        // of strings that was being written, the property, and the place of the object in the list
        private MethodDef failed() {
            return MethodDef.builder("failed").addModifiers(Modifier.PRIVATE, Modifier.STATIC).returns(IO_EXCEPTION)
                .addParameter("error", THROWABLE).addParameter("type", ARGUMENT).addParameter("values", TypeDef.of(Iterable.class))
                .addParameter(INDEX.name(), INT).addParameter(AT.name(), INT).addParameter(WRITTEN_STRINGS.name(), STRINGS).addParameter(STRING_INDEX.name(), INT)
                .buildStatic(parameters -> {
                    VariableDef at = parameters.get(4);
                    VariableDef strings = parameters.get(5);
                    VariableDef.Local failure = new VariableDef.Local("failure", THROWABLE);
                    VariableDef.Local path = new VariableDef.Local("path", ARGUMENTS);
                    VariableDef.Local place = new VariableDef.Local("place", INT);
                    VariableDef.Local property = new VariableDef.Local("property", ARGUMENT);
                    VariableDef.Local owner = new VariableDef.Local("owner", TypeDef.CLASS);
                    ExpressionDef.ConditionExpressionDef described = failure.instanceOf(SERDE_EXCEPTION);
                    StatementDef properties = StatementDef.multi(
                        path.defineAndAssign(serializerType.getStaticField("PATHS", PATHS_TYPE).invoke("get", ARGUMENTS, at)),
                        place.defineAndAssign(path.invoke("size", INT).math(ExpressionDef.MathBinaryOperation.OpType.SUBTRACTION, ExpressionDef.constant(1))),
                        strings.isNonNull().and(described).doIf(reached(failure, "ofCollection", strings.invokeGetClass(), path.invoke("get", ARGUMENT, place), parameters.get(6))),
                        place.compare(ExpressionDef.ComparisonOperation.OpType.GREATER_THAN_OR_EQUAL, ExpressionDef.constant(0)).whileLoop(StatementDef.multi(
                            property.defineAndAssign(path.invoke("get", ARGUMENT, place)),
                            place.assign(place.math(ExpressionDef.MathBinaryOperation.OpType.SUBTRACTION, ExpressionDef.constant(1))),
                            owner.defineAndAssign(place.compare(ExpressionDef.ComparisonOperation.OpType.LESS_THAN, ExpressionDef.constant(0))
                                .doIfElse(literal(type), path.invoke("get", ARGUMENT, place).invoke("getType", TypeDef.CLASS))),
                            described.isFalse().doIf(failure.assign(SERDE_EXCEPTION.instantiate(
                                ExpressionDef.constant("Error getting property [").stringConcat(property).stringConcat(ExpressionDef.constant("] of type [")).stringConcat(owner)
                                    .stringConcat(ExpressionDef.constant("]: ")).stringConcat(failure.invoke("getMessage", TypeDef.STRING)),
                                failure))),
                            reached(failure, "ofProperty", owner, property))));
                    return StatementDef.multi(
                        failure.defineAndAssign(parameters.get(0)),
                        at.compare(ExpressionDef.ComparisonOperation.OpType.GREATER_THAN_OR_EQUAL, ExpressionDef.constant(0)).doIf(properties),
                        described.doIf(reached(failure, "ofCollection", parameters.get(2).invokeGetClass(), parameters.get(1), parameters.get(3))),
                        thrown(failure, RuntimeException.class),
                        thrown(failure, Error.class),
                        failure.instanceOf(IO_EXCEPTION).doIf(failure.cast(IO_EXCEPTION).returning()),
                        IO_EXCEPTION.instantiate(failure).returning());
                });
        }

        private static MethodDef closeAfter() {
            return MethodDef.builder("closeAfter").addModifiers(Modifier.PRIVATE, Modifier.STATIC).returns(TypeDef.VOID)
                .addParameter("failure", THROWABLE).addParameter("array", ENCODER)
                .buildStatic(parameters -> parameters.get(1).invoke("close", TypeDef.VOID)
                    .doTry().doCatch(Throwable.class, closing -> parameters.get(0).invoke("addSuppressed", TypeDef.VOID, closing)));
        }

        private static StatementDef reached(ExpressionDef failure, String kind, ExpressionDef... place) {
            return failure.cast(SERDE_EXCEPTION).invoke("getPath", TypeDef.of(Collection.class)).invoke("add", BOOLEAN, REFERENCE_PATH.invokeStatic(kind, REFERENCE_PATH, place));
        }

        private static StatementDef thrown(ExpressionDef failure, Class<? extends Throwable> unchecked) {
            return failure.instanceOf(ClassTypeDef.of(unchecked)).doIf(failure.cast(unchecked).doThrow());
        }

        // what is done for each element of an Iterable, by an Iterator as the model has no other loop
        private static StatementDef forEach(ExpressionDef iterable, String iterator, String name, TypeDef type, Function<VariableDef, StatementDef> body) {
            VariableDef.Local iterated = new VariableDef.Local(iterator, TypeDef.parameterized(ClassTypeDef.of(Iterator.class), type));
            return StatementDef.multi(
                iterated.defineAndAssign(iterable.invoke("iterator", iterated.type())),
                iterated.invoke("hasNext", BOOLEAN).isTrue().whileLoop(iterated.invoke("next", type).newLocal(name, body)));
        }

        private static StatementDef next(VariableDef.Local place) {
            return place.assign(place.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, ExpressionDef.constant(1)));
        }

        private static ExpressionDef.ConditionExpressionDef is(ExpressionDef inclusion, String constant) {
            return inclusion.equalsReferentially(INCLUSION.getStaticField(constant, INCLUSION));
        }

        private static ExpressionDef nameOfClass(ExpressionDef object) {
            return object.invokeGetClass().invoke("getName", TypeDef.STRING);
        }

        private static ExpressionDef literal(TypeDef type) {
            return new ExpressionDef.Constant(TypeDef.CLASS, type);
        }

        private static MethodDef.MethodDefBuilder overriding(String method) {
            return MethodDef.builder(method).overrides().addAnnotation(Override.class).addModifiers(Modifier.PUBLIC);
        }

        // the argument Micronaut Serialization has for a property, but for its name: the primitive type for a Long too
        private static ExpressionDef argument(Property property, @Nullable String scalar, TypeDef declared) {
            if (scalar != null) {
                return ARGUMENT.invokeStatic("of", ARGUMENT, literal(TypeDef.primitive(scalar.substring("encode".length()).toLowerCase(Locale.ROOT))));
            }
            return property.type().equals(LIST)
                ? ARGUMENT.invokeStatic("of", ARGUMENT, literal(LISTS), ARGUMENT.invokeStatic("ofTypeVariable", ARGUMENT, literal(TypeDef.STRING), ExpressionDef.constant("E")))
                : ARGUMENT.invokeStatic("of", ARGUMENT, literal(declared));
        }

        private static TypeDef declared(Property property) {
            return property.type().equals(LIST) ? STRINGS
                : SCALARS.containsKey(property.type()) && property.type().indexOf('.') < 0 ? TypeDef.primitive(property.type())
                : ClassTypeDef.of(property.type());
        }
    }
}
