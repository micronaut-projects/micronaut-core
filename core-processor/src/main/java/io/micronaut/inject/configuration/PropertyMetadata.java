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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.Writable;
import io.micronaut.inject.utils.JsonWriter;
import org.jspecify.annotations.NullUnmarked;

import java.io.IOException;
import java.io.Writer;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Metadata about a property.
 *
 * @author Graeme Rocher
 */
@NullUnmarked
public class PropertyMetadata implements Writable {

    String type;
    String name;
    String description;
    String path;
    String defaultValue;
    String declaringType;
    /**
     * The name of the {@link io.micronaut.context.annotation.ConfigurationBuilder} method that sets the property, if
     * one does. Not written: it only lets the JSON schema of the property, which no bean property describes, find
     * the type arguments of the method's parameter, such as the value type of a map. Only the name is kept, because
     * an element of the compiler, such as the parameter, may not be read once the round that created it is over.
     */
    String builderMethod;
    /**
     * The type that holds the {@link io.micronaut.context.annotation.ConfigurationBuilder} the property is set
     * through, if one is. Not written: with {@link #builderMember} it gives the builder's type with its type
     * arguments, which bind the variables of the builder method's parameter.
     */
    String builderOwner;
    /**
     * The name of the field of {@link #builderOwner} that holds the builder, or of its accessor method when
     * {@link #builderMemberMethod} is set.
     */
    String builderMember;
    /**
     * Whether {@link #builderMember} names an accessor method rather than a field.
     */
    boolean builderMemberMethod;
    /**
     * The names of the other properties of the class that are bound to the same path. Not written: the JSON schema
     * of the path has the constraints of all of them.
     */
    private final Set<String> otherNames = new LinkedHashSet<>();

    /**
     * @return The type
     */
    public String getType() {
        return type;
    }

    /**
     * @return The name
     */
    public String getName() {
        return name;
    }

    /**
     * @return The description
     */
    public String getDescription() {
        return description;
    }

    /**
     * @return The path
     */
    public String getPath() {
        return path;
    }

    /**
     * @return The default value
     */
    public String getDefaultValue() {
        return defaultValue;
    }

    /**
     * @return The declaring type
     */
    public String getDeclaringType() {
        return declaringType;
    }

    /**
     * @return The name of the configuration builder method that sets the property, or {@code null}
     */
    String getBuilderMethod() {
        return builderMethod;
    }

    /**
     * @return The type that holds the configuration builder the property is set through, or {@code null}
     */
    String getBuilderOwner() {
        return builderOwner;
    }

    /**
     * @return The name of the field, or accessor method, that the configuration builder is read from, or {@code null}
     */
    String getBuilderMember() {
        return builderMember;
    }

    /**
     * @return Whether the configuration builder is read from an accessor method rather than a field
     */
    boolean isBuilderMemberMethod() {
        return builderMemberMethod;
    }

    /**
     * @return The names of the other properties of the class that are bound to the same path
     */
    Set<String> getOtherNames() {
        return otherNames;
    }

    /**
     * Records another property of the class that is bound to the same path.
     *
     * @param otherName The name of the property in the class
     */
    @Internal
    public void addOtherName(String otherName) {
        if (!otherName.equals(name)) {
            otherNames.add(otherName);
        }
    }

    /**
     * Records the configuration builder method that sets the property and the member the builder is read from, by
     * name only.
     *
     * @param builderOwner        The type that holds the builder
     * @param builderMember       The name of the field, or accessor method, the builder is read from
     * @param builderMemberMethod Whether the builder is read from an accessor method rather than a field
     * @param builderMethod       The name of the builder method
     */
    @Internal
    public void setBuilderMethod(String builderOwner, String builderMember, boolean builderMemberMethod, String builderMethod) {
        this.builderOwner = builderOwner;
        this.builderMember = builderMember;
        this.builderMemberMethod = builderMemberMethod;
        this.builderMethod = builderMethod;
    }

    @Override
    public void writeTo(Writer out) throws IOException {
        JsonWriter json = new JsonWriter();
        writeTo(json);
        json.writeTo(out);
    }

    /**
     * Writes the property as a JSON object.
     *
     * @param json The writer
     */
    public void writeTo(JsonWriter json) {
        json.beginObject()
            .name("name").value(path)
            .name("type").value(type)
            .name("sourceType").value(declaringType);
        if (description != null) {
            json.name("description").value(description);
        }
        if (defaultValue != null) {
            json.name("defaultValue").value(defaultValue);
        }
        json.endObject();
    }

    @Override
    public String toString() {
        return "PropertyMetadata{" +
                "type='" + type + '\'' +
                ", name='" + name + '\'' +
                ", description='" + description + '\'' +
                ", path='" + path + '\'' +
                ", defaultValue='" + defaultValue + '\'' +
                ", declaringType='" + declaringType + '\'' +
                '}';
    }
}
