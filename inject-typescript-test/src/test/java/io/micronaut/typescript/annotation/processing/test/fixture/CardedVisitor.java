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
package io.micronaut.typescript.annotation.processing.test.fixture;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Writes the Java source of a class for each class that is {@link Carded}, as Micronaut Serialization writes a
 * serializer: {@code CardOfBook} for {@code Book}.
 */
public final class CardedVisitor implements TypeElementVisitor<Carded, Object> {

    // the classes of each box, by its name with its package
    private final Map<String, List<ClassElement>> boxes = new TreeMap<>();

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public void start(VisitorContext context) {
        boxes.clear();
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        Element[] writtenFor = element.booleanValue(Carded.class, "said").orElse(true) ? new Element[] {element} : Element.EMPTY_ELEMENT_ARRAY;
        StringBuilder properties = new StringBuilder();
        element.getBeanProperties().forEach(property -> properties.append(' ').append(property.getName()));
        write(context, element.getPackageName(), "CardOf" + element.getSimpleName(), element.getName(), element.getSimpleName() + properties, writtenFor);
        element.stringValue(Carded.class, "box").ifPresent(box -> boxes.computeIfAbsent(element.getPackageName() + "." + box, ignored -> new ArrayList<>()).add(element));
    }

    @Override
    public void finish(VisitorContext context) {
        boxes.forEach((name, classes) -> write(context, name.substring(0, name.lastIndexOf('.')), name.substring(name.lastIndexOf('.') + 1), classes.get(0).getName(),
            String.join(" ", classes.stream().map(ClassElement::getSimpleName).sorted().toList()), classes.toArray(Element.EMPTY_ELEMENT_ARRAY)));
        boxes.clear();
    }

    private static void write(VisitorContext context, String packageName, String name, String type, String text, Element... writtenFor) {
        String source = "package " + packageName + ";\n\n@jakarta.inject.Singleton\npublic class " + name + " implements " + CardOf.class.getName() + " {\n"
            + "    @Override\n    public Class<?> type() {\n        return " + type + ".class;\n    }\n\n"
            + "    @Override\n    public String text() {\n        return \"" + text + "\";\n    }\n}\n";
        context.visitGeneratedSourceFile(packageName, name, writtenFor).ifPresent(file -> {
            try {
                file.write(writer -> writer.write(source));
            } catch (IOException e) {
                context.fail("Failed to write " + name + ": " + e.getMessage(), null);
            }
        });
    }
}
