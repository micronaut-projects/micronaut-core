/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.inject.configuration;

import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.core.annotation.AllowedValues;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.format.ReadableBytes;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.utils.JsonWriter;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.ClassWriterOutputVisitor;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * A {@link ConfigurationMetadataWriter} that writes per-class JSON Schema (Draft 2020-12)
 * for each {@code @ConfigurationProperties} / {@code @EachProperty} annotated type.
 */
public final class JsonSchemaConfigurationMetadataWriter implements ConfigurationMetadataWriter {

    private static final String SCHEMAS_DIR = "micronaut-configuration-schemas";
    private static final String ATTR_MIN = "minimum";
    private static final String ATTR_MAX = "maximum";
    private static final String ATTR_CONST = "const";
    private static final String ATTR_FORMAT = "format";
    private static final String ATTR_PATTERN = "pattern";
    private static final String ATTR_TYPE = "type";
    private static final String ATTR_ENUM = "enum";
    private static final String ATTR_PROPERTIES = "properties";
    private static final String ATTR_ITEMS = "items";
    private static final String JV_NOT_NULL = "jakarta.validation.constraints.NotNull";
    private static final String JV_NOT_BLANK = "jakarta.validation.constraints.NotBlank";
    private static final String JV_ASSERT_TRUE = "jakarta.validation.constraints.AssertTrue";
    private static final String JV_ASSERT_FALSE = "jakarta.validation.constraints.AssertFalse";
    private static final String JV_EMAIL = "jakarta.validation.constraints.Email";
    private static final String JV_PATTERN = "jakarta.validation.constraints.Pattern";
    private static final String JV_SIZE = "jakarta.validation.constraints.Size";
    private static final String JV_NOT_EMPTY = "jakarta.validation.constraints.NotEmpty";
    private static final String ATTR_MIN_PROPERTIES = "minProperties";
    private static final String ATTR_MAX_PROPERTIES = "maxProperties";
    private static final String JV_MIN = "jakarta.validation.constraints.Min";
    private static final String JV_MAX = "jakarta.validation.constraints.Max";
    private static final String JV_DIGITS = "jakarta.validation.constraints.Digits";
    private static final String JV_DIGITS_INTEGER = "integer";
    private static final String JV_DIGITS_FRACTION = "fraction";
    private static final String JV_NEGATIVE = "jakarta.validation.constraints.Negative";
    private static final String JV_NEGATIVE_OR_ZERO = "jakarta.validation.constraints.NegativeOrZero";
    private static final String ATTR_EXCLUSIVE_MINIMUM = "exclusiveMinimum";
    private static final String ATTR_EXCLUSIVE_MAXIMUM = "exclusiveMaximum";
    private static final String JV_POSITIVE = "jakarta.validation.constraints.Positive";
    private static final String JV_POSITIVE_OR_ZERO = "jakarta.validation.constraints.PositiveOrZero";
    private static final String OBJECT = "object";
    private static final String DEFAULT = "default";
    private static final String ARRAY = "array";
    private static final String ATTR_MIN_ITEMS = "minItems";
    private static final String URL_JSON_SCHEMA = "https://json-schema.org/draft/2020-12/schema";
    private static final String STRING = "string";
    private static final String DURATION = "duration";
    private static final String READABLE_BYTES = "readable-bytes";
    /**
     * The values {@link io.micronaut.core.convert.format.ReadableBytesTypeConverter} accepts:
     * a whole number with an optional, case-insensitive KB, MB or GB suffix.
     */
    private static final String READABLE_BYTES_PATTERN = "^[+-]?[0-9]+([kKmMgG][bB])?$";
    private static final String ATTR_ADDITIONAL_PROPERTIES = "additionalProperties";
    /**
     * The deepest nesting of maps, collections and arrays the schema of a builder property is written to.
     */
    private static final int MAX_GENERIC_TYPE_DEPTH = 16;
    private static final String BOOLEAN = "boolean";
    private static final String INTEGER = "integer";
    private static final String NUMBER = "number";
    private static final String BYTE = "byte";
    private static final String SHORT = "short";
    private static final String INT = "int";
    private static final String LONG = "long";
    private static final String FLOAT = "float";
    private static final String DOUBLE = "double";
    private static final String BYTE_WRAPPER = "java.lang.Byte";
    private static final String SHORT_WRAPPER = "java.lang.Short";
    private static final String INTEGER_WRAPPER = "java.lang.Integer";
    private static final String LONG_WRAPPER = "java.lang.Long";
    private static final String FLOAT_WRAPPER = "java.lang.Float";
    private static final String DOUBLE_WRAPPER = "java.lang.Double";
    private static final String BIG_INTEGER = "java.math.BigInteger";
    private static final String BIG_DECIMAL = "java.math.BigDecimal";
    private static final String NUMBER_WRAPPER = "java.lang.Number";
    private static final Set<String> INTEGRAL_TYPES = Set.of(
        BYTE, SHORT, INT, LONG, BYTE_WRAPPER, SHORT_WRAPPER, INTEGER_WRAPPER, LONG_WRAPPER, BIG_INTEGER
    );

    @Override
    public void write(ConfigurationMetadataBuilder metadataBuilder, ClassWriterOutputVisitor outputVisitor) throws IOException {
        final List<ConfigurationMetadata> configs = metadataBuilder.getConfigurations();
        if (configs.isEmpty()) {
            return;
        }
        // We need VisitorContext for richer type info where available.
        final TypeResolver vc = new TypeResolver(outputVisitor instanceof VisitorContext visitorContext ? visitorContext : null);

        // Build quick index of properties by path for efficient filtering
        final List<PropertyMetadata> props = metadataBuilder.getProperties();

        Set<String> seen = new HashSet<>();
        for (ConfigurationMetadata cm : configs) {
            final String fqcn = cm.getType();
            if (!seen.add(fqcn)) {
                continue;
            }
            final String fileName = SCHEMAS_DIR + "/" + fqcn + ".json";
            Optional<GeneratedFile> fileOpt = outputVisitor.visitMetaInfFile(fileName, metadataBuilder.getOriginatingElements());
            if (fileOpt.isEmpty()) {
                continue;
            }

            JsonWriter json = new JsonWriter();
            writeSchemaFor(cm, props, vc, json);
            try (Writer out = fileOpt.get().openWriter()) {
                json.writeTo(out);
            }
        }
    }

    private void writeSchemaFor(ConfigurationMetadata cm,
                                List<PropertyMetadata> allProps,
                                TypeResolver vc,
                                JsonWriter out) {
        // Determine prefix and whether this is EachProperty
        String fullPrefix = cm.getName(); // may contain .* or [*]
        boolean isEachMap = fullPrefix.endsWith(".*");
        boolean isEachList = fullPrefix.endsWith("[*]");
        String basePrefix = fullPrefix;
        if (isEachMap) {
            basePrefix = fullPrefix.substring(0, fullPrefix.length() - 2);
        }
        if (isEachList) {
            basePrefix = fullPrefix.substring(0, fullPrefix.length() - 3);
        }

        // JSON begin
        out.beginObject();
        out.name("$schema").value(URL_JSON_SCHEMA);
        out.name("$id").value("urn:micronaut:config:" + cm.getType());
        out.name("title").value(cm.getType());
        if (cm.getDescription() != null) {
            out.name("description").value(cm.getDescription());
        }
        // Vendor extension at root
        out.name("x-micronaut");
        out.beginObject();
        out.name("prefix").value(basePrefix);
        out.name(ATTR_TYPE).value(cm.getType());
        boolean isEach = isEachMap || isEachList;
        out.name("kind").value(isEach ? "each-property" : "configuration-properties");
        if (isEach) {
            out.name("container").value(isEachMap ? "map" : "list");
        }
        out.endObject();

        // Root schema shape
        if (isEachMap) {
            // type: object; minProperties:1; additionalProperties: $ref $defs.Entry
            out.name(ATTR_TYPE).value(OBJECT);
            out.name(ATTR_MIN_PROPERTIES).value(1);
            emitAdditionalPropertiesRef(out);
            // defs entry schema
            emitEntryDefs(cm, basePrefix, allProps, vc, out, true, vc.resolve(cm.getType()));
        } else if (isEachList) {
            // type: array; minItems:1; items: $ref $defs.Entry
            out.name(ATTR_TYPE).value(ARRAY);
            out.name(ATTR_MIN_ITEMS).value(1);
            out.name(ATTR_ITEMS);
            refEntry(out);
            emitEntryDefs(cm, basePrefix, allProps, vc, out, false, vc.resolve(cm.getType()));
        } else {
            // Plain configuration object
            out.name(ATTR_TYPE).value(OBJECT);
            // properties: object
            out.name(ATTR_PROPERTIES);
            ClassElement classElement = vc.resolve(cm.getType());
            Set<String> required = writePropertiesObject(out, cm, basePrefix, allProps, vc, /*containerMode*/ null, classElement);
            emitRequired(out, required);
            // keep additionalProperties default (omitted) or explicitly true
        }
        out.endObject();
    }

    private void emitRequired(JsonWriter out, Set<String> required) {
        if (!required.isEmpty()) {
            out.name("required").beginArray().values(required).endArray();
        }
    }

    private void emitEntryDefs(ConfigurationMetadata cm,
                               String basePrefix,
                               List<PropertyMetadata> allProps,
                               TypeResolver vc,
                               JsonWriter out,
                               boolean mapMode,
                               @Nullable ClassElement classElement) {
        out.name("$defs");
        out.beginObject();
        out.name("Entry");
        out.beginObject();
        out.name(ATTR_TYPE).value(OBJECT);
        out.name(ATTR_PROPERTIES);
        Set<String> required = writePropertiesObject(out, cm, basePrefix, allProps, vc, mapMode ? ContainerMode.MAP : ContainerMode.LIST, classElement);
        emitRequired(out, required);
        out.endObject();
        out.endObject();
    }

    private enum ContainerMode {
        MAP,
        LIST
    }

    private Set<String> writePropertiesObject(JsonWriter out,
                                              ConfigurationMetadata cm,
                                              String basePrefix,
                                              List<PropertyMetadata> allProps,
                                              TypeResolver vc,
                                              @Nullable ContainerMode containerMode,
                                              @Nullable ClassElement classElement) {
        // Build nested property tree from matching properties
        Map<String, Object> tree = new LinkedHashMap<>();
        Set<String> required = new LinkedHashSet<>();
        final String matchPrefix;
        if (containerMode == ContainerMode.MAP) {
            matchPrefix = basePrefix + ".*.";
        } else if (containerMode == ContainerMode.LIST) {
            matchPrefix = basePrefix + "[*].";
        } else {
            matchPrefix = basePrefix + ".";
        }
        for (PropertyMetadata pm : allProps) {
            String path = pm.getPath();
            if (!path.startsWith(matchPrefix)) {
                continue;
            }
            String rel = path.substring(matchPrefix.length());
            if (rel.isEmpty()) {
                continue;
            }
            // Split into segments
            List<String> segs = splitOnDot(rel);
            Map<String, Object> cursor = tree;
            for (int i = 0; i < segs.size(); i++) {
                String seg = segs.get(i);
                boolean last = (i == segs.size() - 1);
                if (last) {
                    // Leaf: store PropertyMetadata
                    cursor.put(seg, pm);
                } else {
                    Object n = cursor.get(seg);
                    if (!(n instanceof Map)) {
                        n = new LinkedHashMap<String, Object>();
                        cursor.put(seg, n);
                    }
                    //noinspection unchecked
                    cursor = (Map<String, Object>) n;
                }
            }
        }
        if (tree.isEmpty()) {
            for (PropertyMetadata pm : allProps) {
                if (pm.getDeclaringType().equals(cm.getType())) {
                    tree.put(pm.getName(), pm);
                }
            }
        }
        // Serialize properties from the tree
        emitProperties(out, vc, classElement, tree, required);
        return required;
    }

    private void emitProperties(JsonWriter out, TypeResolver vc, @Nullable ClassElement classElement, Map<String, Object> tree, Set<String> required) {
        out.beginObject();
        for (Map.Entry<String, Object> e : tree.entrySet()) {
            out.name(e.getKey());
            writeSchemaNode(out, e.getValue(), vc, classElement, e.getKey(), required);
        }
        out.endObject();
    }

    @SuppressWarnings("unchecked")
    private void writeSchemaNode(JsonWriter out, Object node, TypeResolver vc, @Nullable ClassElement classElement, @Nullable String currentKey, Set<String> requiredOut) {
        if (node instanceof PropertyMetadata pm) {
            // Leaf property schema
            out.beginObject();
            // type mapping (best effort)
            writeTypeForProperty(out, pm, vc);
            // description
            if (pm.getDescription() != null) {
                out.name("description").value(pm.getDescription());
            }
            // default
            boolean wroteDefault;
            if (pm.getDefaultValue() != null) {
                Object coerced = coerceDefault(pm.getDefaultValue(), pm.getType());
                if (coerced != null) {
                    out.name(DEFAULT).value(coerced);
                    wroteDefault = true;
                } else {
                    wroteDefault = false;
                }
            } else {
                wroteDefault = false;
            }
            // vendor ext per property
            out.name("x-micronaut-javaType").value(pm.getType());
            out.name("x-micronaut-sourceType").value(pm.getDeclaringType());
            out.name("x-micronaut-path").value(pm.getPath());
            if (vc.hasVisitorContext()) {
                if (classElement != null) {
                    PropertyElement pe = findProperty(vc, classElement, pm.getName());
                    if (pe != null) {
                        applyValidationConstraints(out, pe, currentKey, requiredOut);
                        if (!wroteDefault) {
                            String defaultValue = pe.stringValue(Bindable.class, "defaultValue").orElse(null);
                            if (defaultValue != null) {
                                Object aDefault = coerceDefault(defaultValue, pm.getType());
                                if (aDefault != null) {
                                    out.name(DEFAULT).value(aDefault);
                                }
                            } else {
                                String constantName = "DEFAULT_" + NameUtils.environmentName(pm.getName());
                                FieldElement constantField = classElement.getEnclosedElement(ElementQuery.ALL_FIELDS.named(constantName).onlyStatic()).orElse(null);
                                if (constantField != null) {
                                    Object constantValue = constantField.getConstantValue();
                                    if (constantValue != null) {
                                        out.name(DEFAULT).value(constantValue);
                                    }
                                }
                            }
                        }
                        if (pe.hasStereotype(Deprecated.class)) {
                            out.name("deprecated").value(true);
                        }
                    }
                    writeOtherConstraints(out, pm, vc, classElement, currentKey, requiredOut);
                }
            }
            out.endObject();
        } else if (node instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) node;
            out.beginObject();
            out.name(ATTR_TYPE).value(OBJECT);
            out.name(ATTR_PROPERTIES);
            Set<String> required = new LinkedHashSet<>();
            emitProperties(out, vc, classElement, m, required);
            emitRequired(out, required);
            if (!required.isEmpty() && currentKey != null) {
                // an object that holds a required property is required itself
                requiredOut.add(currentKey);
            }
            out.endObject();
        } else {
            // Should not happen; write permissive schema
            out.beginObject().name(ATTR_TYPE).value(OBJECT).endObject();
        }
    }

    /**
     * Writes the constraints of the other properties that are bound to the same key, which a value has to satisfy too.
     */
    private void writeOtherConstraints(JsonWriter out, PropertyMetadata pm, TypeResolver vc, ClassElement classElement, @Nullable String currentKey, Set<String> requiredOut) {
        List<PropertyElement> others = pm.getOtherNames().stream()
            .map(name -> findProperty(vc, classElement, name))
            .filter(Objects::nonNull)
            .toList();
        if (others.isEmpty()) {
            return;
        }
        out.name("allOf").beginArray();
        for (PropertyElement other : others) {
            out.beginObject();
            applyValidationConstraints(out, other, currentKey, requiredOut);
            out.endObject();
        }
        out.endArray();
    }

    @Nullable
    private static PropertyElement findProperty(TypeResolver vc, ClassElement classElement, String name) {
        return vc.beanProperties(classElement)
            .stream().filter(p -> p.getName().equals(name))
            .findFirst().orElse(null);
    }

    private void writeTypeForProperty(JsonWriter out, PropertyMetadata pm, TypeResolver vc) {
        String fqcn = pm.getType();
        // Try to refine via VisitorContext (generics, enums)
        ClassElement ce = vc.resolve(pm.getDeclaringType());
        PropertyElement pe = null;
        if (ce != null) {
            pe = findProperty(vc, ce, pm.getName());
        }
        if (pe != null) {
            AllowedValuesSchema allowed = AllowedValuesSchema.of(pe, vc);
            // Optional
            ClassElement t = pe.getGenericType();
            if (t.isOptional()) {
                t = t.getOptionalValueType().orElse(t);
            }
            // Collection/Array
            if (t.isArray() || t.isIterable()) {
                out.name(ATTR_TYPE).value(ARRAY);
                out.name(ATTR_ITEMS);
                if (t.isArray()) {
                    ClassElement item = t.fromArray();
                    while (item.isArray()) {
                        item = item.fromArray();
                    }
                    writeChildTypeSchema(out, item, allowed);
                } else {
                    ClassElement item = t.getFirstTypeArgument().orElse(null);
                    if (item != null) {
                        writeChildTypeSchema(out, item, allowed);
                    } else {
                        out.beginObject();
                        writeSimpleTypeName(out, "java.lang.String", allowed);
                        out.endObject();
                    }
                }
                return;
            }
            // Map
            if (t.isAssignable(Map.class)) {
                out.name(ATTR_TYPE).value(OBJECT);
                out.name(ATTR_ADDITIONAL_PROPERTIES);
                ClassElement v = t.getTypeArguments().get("V");
                if (v == null) {
                    v = t;
                }
                writeChildTypeSchema(out, v, allowed);
                return;
            }
            // Plain type
            if (isReadableBytesProperty(pe)) {
                writeReadableBytesType(out);
                return;
            }
            writeSimpleTypeSchema(out, t, allowed);
            return;
        }
        // Fallback: no bean property describes it, as for a method of a @ConfigurationBuilder. The type the
        // property was visited with still has its type arguments, which give the items of a collection and the
        // values of a map; otherwise only the raw type is known.
        ClassElement builder = pm.getBuilderMethod() == null ? null : builderType(pm, vc);
        ClassElement genericType = builder == null ? null : builderParameterType(pm, builder);
        if (genericType != null && !genericType.isArray() && fqcn.equals(genericType.getName())
            && (genericType.isAssignable(Map.class) || genericType.isAssignable(Collection.class))) {
            writeGenericTypeSchema(out, genericType, builder, 0);
            return;
        }
        writeRawTypeSchema(out, fqcn, vc);
    }

    /**
     * The schema of a type with its type arguments, written into the open schema object: a map is an object whose
     * values have the schema of its value type, a collection or array an array whose items have the schema of its
     * element type, each resolved as {@link Map} and {@link Collection} declare them, so a subtype that binds or
     * reorders their variables is read right, and nested. Only a collection is an array, as configuration binds
     * it: another {@link Iterable}, such as a {@link java.nio.file.Path}, which iterates over paths, is bound from
     * its simple value. A type that is not known, an unbound variable, a wildcard or {@link Object}, accepts any
     * value and writes nothing, as does a type nested deeper than {@value #MAX_GENERIC_TYPE_DEPTH} levels, which
     * only a type that contains itself, such as a map of its own type, reaches.
     *
     * @param out   The writer, inside the schema object
     * @param type  The type
     * @param owner The type that owns the property, which binds the variables of the types it inherits from
     * @param depth The nesting depth of the type
     */
    private void writeGenericTypeSchema(JsonWriter out, @Nullable ClassElement type, @Nullable ClassElement owner, int depth) {
        if (type == null || depth > MAX_GENERIC_TYPE_DEPTH) {
            return;
        }
        // an array first: the element of an array reports the name of its component, Object for an Object[], and
        // an array of a variable, T[], keeps its dimensions only until the variable is resolved
        if (type.isArray()) {
            writeArraySchema(out, type, owner, depth);
            return;
        }
        ClassElement t = resolvePlaceholder(type, owner);
        if (t.isArray()) {
            // a variable bound to an array type
            writeArraySchema(out, t, owner, depth);
            return;
        }
        if (t.isOptional()) {
            writeGenericTypeSchema(out, t.getOptionalValueType().orElse(null), owner, depth + 1);
            return;
        }
        if (isUnconstrained(t)) {
            return;
        }
        if (t.isAssignable(Map.class)) {
            out.name(ATTR_TYPE).value(OBJECT);
            out.name(ATTR_ADDITIONAL_PROPERTIES).beginObject();
            writeGenericTypeSchema(out, typeArgument(t, Map.class, "V"), owner, depth + 1);
            out.endObject();
        } else if (t.isAssignable(Collection.class)) {
            out.name(ATTR_TYPE).value(ARRAY);
            out.name(ATTR_ITEMS).beginObject();
            writeGenericTypeSchema(out, typeArgument(t, Collection.class, "E"), owner, depth + 1);
            out.endObject();
        } else {
            writeSimpleTypeSchema(out, t, null);
        }
    }

    /**
     * The type, with its type arguments, of the parameter of the configuration builder method that sets a property,
     * found on the type that owns the property as it is resolved now, since an element kept from an earlier round
     * of the compiler may no longer be read.
     *
     * @param pm      The property
     * @param builder The builder type, as resolved now
     * @return The parameter type, or {@code null} if no builder method of one parameter of the property's type sets it
     */
    private static @Nullable ClassElement builderParameterType(PropertyMetadata pm, ClassElement builder) {
        for (MethodElement method : builder.getEnclosedElements(ElementQuery.ALL_METHODS.named(pm.getBuilderMethod()).onlyInstance())) {
            ParameterElement[] parameters = method.getParameters();
            // the element of an array reports the name of its component, so an overload taking an array of the
            // type is told apart by its dimensions
            if (parameters.length == 1 && !parameters[0].getType().isArray()
                && pm.getType().equals(parameters[0].getType().getName())) {
                return parameters[0].getGenericType();
            }
        }
        return null;
    }

    /**
     * The type of the configuration builder a property is set through, with the type arguments of the field or
     * accessor method it is read from, as a {@code Builder<Integer>} field binds the variable of {@code Builder};
     * or, when that is not found, the builder class.
     *
     * @param pm The property
     * @param vc The type resolver
     * @return The builder type, or {@code null} if it cannot be resolved
     */
    private static @Nullable ClassElement builderType(PropertyMetadata pm, TypeResolver vc) {
        String member = pm.getBuilderMember();
        ClassElement holder = pm.getBuilderOwner() == null || member == null ? null : vc.resolve(pm.getBuilderOwner());
        if (holder != null) {
            if (pm.isBuilderMemberMethod()) {
                for (MethodElement accessor : holder.getEnclosedElements(ElementQuery.ALL_METHODS.named(member).onlyInstance())) {
                    if (!accessor.hasParameters() && pm.getDeclaringType().equals(accessor.getReturnType().getName())) {
                        return accessor.getGenericReturnType();
                    }
                }
            } else {
                FieldElement field = holder.getEnclosedElement(ElementQuery.ALL_FIELDS.named(member).onlyInstance()).orElse(null);
                if (field != null && pm.getDeclaringType().equals(field.getType().getName())) {
                    return field.getGenericType();
                }
            }
        }
        return vc.resolve(pm.getDeclaringType());
    }

    private void writeArraySchema(JsonWriter out, ClassElement array, @Nullable ClassElement owner, int depth) {
        out.name(ATTR_TYPE).value(ARRAY);
        out.name(ATTR_ITEMS).beginObject();
        writeGenericTypeSchema(out, array.fromArray(), owner, depth + 1);
        out.endObject();
    }

    /**
     * The argument a type binds to a variable of one of its super types, resolved along the path that reaches it.
     *
     * @param type      The type
     * @param superType The super type that declares the variable
     * @param variable  The name of the variable
     * @return The argument, or {@code null} if the type does not bind it
     */
    private static @Nullable ClassElement typeArgument(ClassElement type, Class<?> superType, String variable) {
        for (ClassElement candidate : type.getAllSuperTypes()) {
            if (superType.getName().equals(candidate.getName())) {
                return candidate.getTypeArguments().get(variable);
            }
        }
        return null;
    }

    /**
     * The type a variable is bound to where it is used, or the variable itself when it is not bound. A variable of
     * a class the owner inherits from, as the parameter of an inherited builder method may be, is bound as the
     * owner binds the variables of that class.
     *
     * @param type  The type
     * @param owner The type that owns the property
     * @return The bound type
     */
    private static ClassElement resolvePlaceholder(ClassElement type, @Nullable ClassElement owner) {
        ClassElement t = type;
        for (int i = 0; i < MAX_GENERIC_TYPE_DEPTH && t instanceof GenericPlaceholderElement placeholder; i++) {
            ClassElement resolved = placeholder.getResolved().orElse(null);
            if (resolved == null && owner != null) {
                ClassElement declaringClass = declaringClass(placeholder);
                if (declaringClass != null) {
                    resolved = owner.getTypeArguments(declaringClass.getName()).get(placeholder.getVariableName());
                }
            }
            if (resolved == null || resolved == t) {
                break;
            }
            t = resolved;
        }
        return t;
    }

    /**
     * The class that declares a variable: the declaring class itself, or the class of the method it is used in
     * unless the method declares the variable.
     *
     * @param placeholder The variable
     * @return The class, or {@code null} if a method declares the variable or its declaration is not known
     */
    private static @Nullable ClassElement declaringClass(GenericPlaceholderElement placeholder) {
        Element declaring = placeholder.getDeclaringElement().orElse(null);
        if (declaring instanceof ClassElement classElement) {
            return classElement;
        }
        if (declaring instanceof MethodElement method) {
            String variable = placeholder.getVariableName();
            boolean declaredByMethod = method.getDeclaredTypeVariables().stream()
                .anyMatch(v -> v.getVariableName().equals(variable));
            return declaredByMethod ? null : method.getDeclaringType();
        }
        return null;
    }

    private static boolean isUnconstrained(ClassElement type) {
        return type instanceof GenericPlaceholderElement
            || type instanceof WildcardElement
            || Object.class.getName().equals(type.getName());
    }

    /**
     * The schema of a type known only by its raw name: an array ({@code []} per dimension) is an array of its
     * component, a map an object and a collection an array, whatever their elements, and anything else is mapped
     * by name.
     */
    private void writeRawTypeSchema(JsonWriter out, String fqcn, TypeResolver vc) {
        if (fqcn.endsWith("[]")) {
            out.name(ATTR_TYPE).value(ARRAY);
            out.name(ATTR_ITEMS);
            out.beginObject();
            writeRawTypeSchema(out, fqcn.substring(0, fqcn.length() - 2), vc);
            out.endObject();
            return;
        }
        ClassElement rawType = vc.resolve(fqcn);
        if (rawType != null && rawType.isAssignable(Map.class)) {
            out.name(ATTR_TYPE).value(OBJECT);
            return;
        }
        if (rawType != null && rawType.isAssignable(Collection.class)) {
            out.name(ATTR_TYPE).value(ARRAY);
            return;
        }
        writeSimpleTypeName(out, fqcn, null);
    }

    /**
     * A {@link ReadableBytes} property also accepts a size such as {@code 10MB}, so it is an
     * integer or a string in that format.
     */
    private void writeReadableBytesType(JsonWriter out) {
        out.name(ATTR_TYPE).beginArray().value(INTEGER).value(STRING).endArray();
        out.name(ATTR_FORMAT).value(READABLE_BYTES);
        out.name(ATTR_PATTERN).value(READABLE_BYTES_PATTERN);
    }

    /**
     * @param pe The property
     * @return Whether the property is an integral type bound through {@link ReadableBytes}
     */
    private static boolean isReadableBytesProperty(PropertyElement pe) {
        ClassElement type = pe.getGenericType();
        if (type.isOptional()) {
            type = type.getOptionalValueType().orElse(type);
        }
        return isIntegral(type.getName()) && isReadableBytes(pe);
    }

    private static boolean isReadableBytes(PropertyElement pe) {
        if (pe.hasStereotype(ReadableBytes.class) || isReadableBytesConstructorParameter(pe)) {
            return true;
        }
        MethodElement setter = pe.getWriteMethod().orElse(null);
        if (setter != null) {
            ParameterElement[] parameters = setter.getParameters();
            if (setter.hasStereotype(ReadableBytes.class)
                || (parameters.length == 1 && parameters[0].hasStereotype(ReadableBytes.class))) {
                return true;
            }
        }
        return pe.getField().map(field -> field.hasStereotype(ReadableBytes.class)).orElse(false);
    }

    /**
     * Immutable configurations bind properties through the parameters of their
     * {@link ConfigurationInject} or primary constructor.
     */
    private static boolean isReadableBytesConstructorParameter(PropertyElement pe) {
        ClassElement owner = pe.getOwningType();
        List<MethodElement> constructors = new ArrayList<>();
        owner.getAccessibleConstructors().stream()
            .filter(constructor -> constructor.hasStereotype(ConfigurationInject.class))
            .forEach(constructors::add);
        owner.getPrimaryConstructor().ifPresent(constructors::add);
        for (MethodElement constructor : constructors) {
            for (ParameterElement parameter : constructor.getParameters()) {
                if (parameter.getName().equals(pe.getName()) && parameter.hasStereotype(ReadableBytes.class)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isIntegral(String typeName) {
        return INTEGRAL_TYPES.contains(typeName);
    }

    private void writeChildTypeSchema(JsonWriter out, ClassElement t, @Nullable AllowedValuesSchema allowed) {
        out.beginObject();
        writeSimpleTypeSchema(out, t, allowed);
        out.endObject();
    }

    private void writeSimpleTypeSchema(JsonWriter out, ClassElement t, @Nullable AllowedValuesSchema allowed) {
        // Enum
        if (t.isEnum()) {
            out.name(ATTR_TYPE).value(STRING);
            List<String> values = t instanceof io.micronaut.inject.ast.EnumElement ee ? ee.values() : Collections.emptyList();
            if (allowed != null) {
                allowed.writeEnumConstants(out, values);
            } else {
                out.name(ATTR_ENUM).beginArray().values(values).endArray();
            }
            return;
        }
        // URI/URL
        String n = t.getName();
        if ("java.net.URI".equals(n) || "java.net.URL".equals(n)) {
            out.name(ATTR_TYPE).value(STRING);
            out.name(ATTR_FORMAT).value("uri");
            if (allowed != null) {
                allowed.write(out, STRING, n);
            }
            return;
        }
        if ("java.time.Duration".equals(n)) {
            out.name(ATTR_TYPE).value(STRING);
            out.name(ATTR_FORMAT).value(DURATION);
            if (allowed != null) {
                allowed.write(out, STRING, n);
            }
            return;
        }
        // Basic primitives/wrappers/strings
        writeSimpleTypeName(out, n, allowed);
    }

    private void writeSimpleTypeName(JsonWriter out, String fqcn, @Nullable AllowedValuesSchema allowed) {
        String type = isIntegral(fqcn) ? INTEGER : switch (fqcn) {
            case BOOLEAN, "java.lang.Boolean" -> BOOLEAN;
            case FLOAT, DOUBLE, FLOAT_WRAPPER, DOUBLE_WRAPPER, BIG_DECIMAL, NUMBER_WRAPPER ->
                NUMBER;
            default -> STRING;
        };
        out.name(ATTR_TYPE).value(type);
        if (allowed != null) {
            allowed.write(out, type, fqcn);
        }
    }

    private @Nullable Object coerceDefault(String value, String typeName) {
        try {
            if (isIntegral(typeName)) {
                return Long.parseLong(value);
            }
            return switch (typeName) {
                case BOOLEAN, "java.lang.Boolean" -> Boolean.parseBoolean(value);
                case FLOAT, DOUBLE, FLOAT_WRAPPER, DOUBLE_WRAPPER,
                     BIG_DECIMAL, NUMBER_WRAPPER -> Double.parseDouble(value);
                default -> value; // string/enum/uri fall back to string
            };
        } catch (Exception e) {
            return null;
        }
    }

    private void emitAdditionalPropertiesRef(JsonWriter out) {
        out.name(ATTR_ADDITIONAL_PROPERTIES);
        refEntry(out);
    }

    private static List<String> splitOnDot(String rel) {
        if (rel.indexOf('.') < 0) {
            return List.of(rel);
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < rel.length(); i++) {
            if (rel.charAt(i) == '.') {
                parts.add(rel.substring(start, i));
                start = i + 1;
            }
        }
        if (start <= rel.length()) {
            parts.add(rel.substring(start));
        }
        return parts;
    }

    private void refEntry(JsonWriter out) {
        out.beginObject();
        out.name("$ref").value("#/$defs/Entry");
        out.endObject();
    }

    private void applyValidationConstraints(JsonWriter out,
                                            PropertyElement pe,
                                            @Nullable String currentKey,
                                            Set<String> requiredOut) {
        BiFunction<String, String, @Nullable String> sval = (ann, member) ->
            pe.stringValue(ann, member).orElseGet(() -> {
                List<AnnotationValue<Annotation>> values = pe.getDeclaredAnnotationValuesByName(ann);
                if (!values.isEmpty()) {
                    return values.getFirst().stringValue(member).orElse(null);
                }
                return null;
            }
        );

        // Collect NotNull -> required
        if ((hasValidationAnnotation(pe, JV_NOT_NULL) || hasValidationAnnotation(pe, JV_NOT_BLANK)) && currentKey != null) {
            requiredOut.add(currentKey);
        }
        // Null -> const null? skip (rare); users should use @Nullable to allow nulls
        // AssertTrue/False -> const
        if (hasValidationAnnotation(pe, JV_ASSERT_TRUE)) {
            out.name(ATTR_CONST).value(true);
        }
        if (hasValidationAnnotation(pe, JV_ASSERT_FALSE)) {
            out.name(ATTR_CONST).value(false);
        }
        // Email
        if (hasValidationAnnotation(pe, JV_EMAIL)) {
            out.name(ATTR_FORMAT).value("email");
        }
        // Pattern
        String pattern = sval.apply(JV_PATTERN, "regexp");
        if (pattern != null && !pattern.isEmpty()) {
            out.name(ATTR_PATTERN).value(pattern);
        }
        // Size
        Integer sizeMinBox = intValue(pe, JV_SIZE, "min");
        Integer sizeMaxBox = intValue(pe, JV_SIZE, "max");
        int sizeMin = sizeMinBox == null ? -1 : sizeMinBox;
        int sizeMax = sizeMaxBox == null ? -1 : sizeMaxBox;
        ClassElement t = pe.getType();
        boolean isString = String.class.getName().equals(t.getName());
        boolean isArray = t.isArray() || t.isIterable();
        boolean isMap = t.isAssignable(java.util.Map.class);
        if (isString) {
            if (hasValidationAnnotation(pe, JV_NOT_BLANK) || hasValidationAnnotation(pe, JV_NOT_EMPTY)) {
                sizeMin = Math.max(sizeMin, 1);
            }
            if (sizeMin >= 0) {
                out.name("minLength").value(sizeMin);
            }
            if (sizeMax >= 0) {
                out.name("maxLength").value(sizeMax);
            }
        } else if (isArray) {
            if (hasValidationAnnotation(pe, JV_NOT_EMPTY)) {
                sizeMin = Math.max(sizeMin, 1);
            }
            if (sizeMin >= 0) {
                out.name(ATTR_MIN_ITEMS).value(sizeMin);
            }
            if (sizeMax >= 0) {
                out.name("maxItems").value(sizeMax);
            }
        } else if (isMap) {
            if (hasValidationAnnotation(pe, JV_NOT_EMPTY)) {
                sizeMin = Math.max(sizeMin, 1);
            }
            if (sizeMin >= 0) {
                out.name(ATTR_MIN_PROPERTIES).value(sizeMin);
            }
            if (sizeMax >= 0) {
                out.name(ATTR_MAX_PROPERTIES).value(sizeMax);
            }
        }
        // Min/Max
        Long min = longValue(pe, JV_MIN, AnnotationMetadata.VALUE_MEMBER);
        Long max = longValue(pe, JV_MAX, AnnotationMetadata.VALUE_MEMBER);
        if (min != null) {
            out.name(ATTR_MIN).value(min);
        }
        if (max != null) {
            out.name(ATTR_MAX).value(max);
        }
        // DecimalMin/DecimalMax
        String dmin = sval.apply("jakarta.validation.constraints.DecimalMin", AnnotationMetadata.VALUE_MEMBER);
        Boolean dminInc = booleanValue(pe, "jakarta.validation.constraints.DecimalMin", "inclusive");
        if (dmin != null) {
            out.name(dminInc == null || dminInc ? ATTR_MIN : ATTR_EXCLUSIVE_MINIMUM).raw(dmin);
        }
        String dmax = sval.apply("jakarta.validation.constraints.DecimalMax", AnnotationMetadata.VALUE_MEMBER);
        Boolean dmaxInc = booleanValue(pe, "jakarta.validation.constraints.DecimalMax", "inclusive");
        if (dmax != null) {
            out.name(dmaxInc == null || dmaxInc ? ATTR_MAX : ATTR_EXCLUSIVE_MAXIMUM).raw(dmax);
        }
        // Positive / Negative variants
        if (hasValidationAnnotation(pe, JV_POSITIVE)) {
            out.name(ATTR_EXCLUSIVE_MINIMUM).value(0);
        }
        if (hasValidationAnnotation(pe, JV_POSITIVE_OR_ZERO)) {
            out.name(ATTR_MIN).value(0);
        }
        if (hasValidationAnnotation(pe, JV_NEGATIVE)) {
            out.name(ATTR_EXCLUSIVE_MAXIMUM).value(0);
        }
        if (hasValidationAnnotation(pe, JV_NEGATIVE_OR_ZERO)) {
            out.name(ATTR_MAX).value(0);
        }
        // Digits -> regex. A readable-bytes value is matched by the byte size grammar instead, and a
        // second pattern would reject sizes such as 1KB.
        if (isReadableBytesProperty(pe)) {
            return;
        }
        Integer intDigits = intValue(pe, JV_DIGITS, JV_DIGITS_INTEGER);
        Integer fracDigits = intValue(pe, JV_DIGITS, JV_DIGITS_FRACTION);
        if (intDigits != null || fracDigits != null) {
            StringBuilder re = new StringBuilder("^");
            int id = intDigits != null ? intDigits : 0;
            int fd = fracDigits != null ? fracDigits : 0;
            if (id > 0) {
                re.append("\\d{1,").append(id).append("}");
            } else {
                re.append("\\d+");
            }
            if (fd > 0) {
                re.append("(\\.\\d{1,").append(fd).append("})?");
            }
            re.append("$");
            out.name(ATTR_PATTERN).value(re.toString());
        }
    }

    @Nullable
    private static Boolean booleanValue(PropertyElement pe, String ann, String member) {
        return pe.booleanValue(ann, member).orElseGet(() -> {
                List<AnnotationValue<Annotation>> values = pe.getDeclaredAnnotationValuesByName(ann);
                if (!values.isEmpty()) {
                    return values.getFirst().booleanValue(member).orElse(null);
                }
                return null;
            }
        );
    }

    @Nullable
    private static Long longValue(PropertyElement pe, String ann, String member) {
        OptionalLong opt = pe.longValue(ann, member);
        if (opt.isPresent()) {
            return opt.getAsLong();
        } else {
            List<AnnotationValue<Annotation>> values = pe.getDeclaredAnnotationValuesByName(ann);
            if (!values.isEmpty()) {
                OptionalLong optionalInt = values.getFirst().longValue(member);
                if (optionalInt.isPresent()) {
                    return optionalInt.getAsLong();
                }
            }
            return null;
        }
    }

    @Nullable
    private static Integer intValue(PropertyElement pe, String ann, String member) {
        OptionalInt opt = pe.intValue(ann, member);
        if (opt.isPresent()) {
            return opt.getAsInt();
        } else {
            List<AnnotationValue<Annotation>> values = pe.getDeclaredAnnotationValuesByName(ann);
            if (!values.isEmpty()) {
                OptionalInt optionalInt = values.getFirst().intValue(member);
                if (optionalInt.isPresent()) {
                    return optionalInt.getAsInt();
                }
            }
            return null;
        }
    }

    private static boolean hasValidationAnnotation(PropertyElement pe, String ann) {
        List<AnnotationValue<Annotation>> values = pe.getDeclaredAnnotationValuesByName(ann);
        return !values.isEmpty();
    }

    /**
     * Resolves class elements by name and caches them for the duration of one write, so that
     * a configuration class and its bean properties are resolved once instead of once per property.
     */
    private static final class TypeResolver {

        private final @Nullable VisitorContext visitorContext;
        private final Map<String, Optional<ClassElement>> resolved = new HashMap<>();
        private final Map<String, List<PropertyElement>> properties = new HashMap<>();

        TypeResolver(@Nullable VisitorContext visitorContext) {
            this.visitorContext = visitorContext;
        }

        boolean hasVisitorContext() {
            return visitorContext != null;
        }

        void fail(String message, Element element) {
            if (visitorContext != null) {
                visitorContext.fail(message, element);
            }
        }

        @Nullable
        ClassElement resolve(String name) {
            if (visitorContext == null) {
                return null;
            }
            return resolved.computeIfAbsent(name, visitorContext::getClassElement).orElse(null);
        }

        List<PropertyElement> beanProperties(ClassElement classElement) {
            return properties.computeIfAbsent(classElement.getName(), n -> classElement.getBeanProperties(
                PropertyElementQuery.of(classElement).visibility(BeanProperties.Visibility.ANY)));
        }
    }

    /**
     * The values of {@link AllowedValues} on a property, written as the {@code enum} keyword with the JSON type of
     * the property.
     *
     * @param values   The declared values
     * @param property The annotated property, for errors
     * @param vc       The type resolver, for errors
     */
    private record AllowedValuesSchema(List<String> values, PropertyElement property, TypeResolver vc) {

        @Nullable
        static AllowedValuesSchema of(PropertyElement property, TypeResolver vc) {
            String[] values = property.stringValues(AllowedValues.class);
            if (values.length == 0) {
                return null;
            }
            // the metadata of a property merges its field, accessors and record component, which may all declare the values
            return new AllowedValuesSchema(List.copyOf(new LinkedHashSet<>(Arrays.asList(values))), property, vc);
        }

        void write(JsonWriter out, String type, String javaType) {
            out.name(ATTR_ENUM).beginArray();
            for (String value : values) {
                Object coerced = coerce(value, type, javaType);
                if (coerced == null) {
                    vc.fail("@AllowedValues value '" + value + "' of property '" + property.getName() + "' is not a valid " + javaType, property);
                    coerced = value;
                }
                out.value(coerced);
            }
            out.endArray();
        }

        void writeEnumConstants(JsonWriter out, List<String> constants) {
            for (String value : values) {
                if (!constants.isEmpty() && !constants.contains(value)) {
                    vc.fail("@AllowedValues value '" + value + "' of property '" + property.getName() + "' is not a constant of the enum: " + constants, property);
                }
            }
            out.name(ATTR_ENUM).beginArray().values(values).endArray();
        }

        /**
         * Converts a value to the Java type of the property, so that a value out of the range of the type fails.
         */
        @Nullable
        private static Object coerce(String value, String type, String javaType) {
            String v = value.trim();
            try {
                return switch (javaType) {
                    case BYTE, BYTE_WRAPPER -> Byte.parseByte(v);
                    case SHORT, SHORT_WRAPPER -> Short.parseShort(v);
                    case INT, INTEGER_WRAPPER -> Integer.parseInt(v);
                    case LONG, LONG_WRAPPER -> Long.parseLong(v);
                    case BIG_INTEGER -> new java.math.BigInteger(v);
                    case FLOAT, FLOAT_WRAPPER -> finite(Float.valueOf(v));
                    case DOUBLE, DOUBLE_WRAPPER -> finite(Double.valueOf(v));
                    case BIG_DECIMAL -> new java.math.BigDecimal(v);
                    default -> BOOLEAN.equals(type) ? parseBoolean(value) : value;
                };
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Nullable
        private static Boolean parseBoolean(String value) {
            if (StringUtils.TRUE.equals(value) || StringUtils.FALSE.equals(value)) {
                return Boolean.valueOf(value);
            }
            return null;
        }

        @Nullable
        private static Number finite(Number value) {
            return Double.isFinite(value.doubleValue()) ? value : null;
        }
    }
}
