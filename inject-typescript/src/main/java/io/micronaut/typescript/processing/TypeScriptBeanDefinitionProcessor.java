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

import io.micronaut.annotation.processing.AbstractInjectAnnotationProcessor;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.processing.BeanDefinitionCreatorFactory;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.TypeElement;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Writes the bean definitions of the TypeScript classes of an application, in a Java compilation. In the first round
 * it builds Micronaut's elements from the model of the sources and writes the Java type that stands for each
 * TypeScript type. The compiler compiles those, and in the second round the bean definition of each class is written
 * from its element, as the Java processor does for the elements of a Java source.
 */
@Experimental
public final class TypeScriptBeanDefinitionProcessor extends AbstractInjectAnnotationProcessor {

    private final List<Module> modules;
    private final @Nullable Consumer<ClassElement> classElements;
    private final Set<String> written = new HashSet<>();
    private final Map<String, String> stubSources = new LinkedHashMap<>();
    private @Nullable TypeScriptProcessingEnvironment environment;
    private boolean processed;

    /**
     * @param modules The model of the TypeScript sources
     */
    public TypeScriptBeanDefinitionProcessor(List<Module> modules) {
        this(modules, null);
    }

    /**
     * @param modules The model of the TypeScript sources
     * @param classElements Receives the element of every class and interface, before its bean definition is written
     */
    public TypeScriptBeanDefinitionProcessor(List<Module> modules, @Nullable Consumer<ClassElement> classElements) {
        this.modules = modules;
        this.classElements = classElements;
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of("*");
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            classWriterOutputVisitor.finish();
            return false;
        }
        TypeScriptProcessingEnvironment current = environment;
        if (current == null) {
            current = new TypeScriptProcessingEnvironment(javaVisitorContext, modules);
            environment = current;
            writeStubs(current);
            return false;
        }
        if (processed) {
            return false;
        }
        processed = true;
        TypeScriptVisitorContext visitorContext = current.visitorContext();
        for (TypeScriptClassElement classElement : current.classElements()) {
            if (classElements != null) {
                classElements.accept(classElement);
            }
            process(classElement, visitorContext);
        }
        return false;
    }

    /**
     * @return The Java source of the type that stands for each TypeScript type, by its qualified name, once the first
     *     round of the compilation has run
     */
    public Map<String, String> getStubSources() {
        return Collections.unmodifiableMap(stubSources);
    }

    private void writeStubs(TypeScriptProcessingEnvironment current) {
        SourceGenerator generator = SourceGenerators.findByLanguage(VisitorContext.Language.JAVA)
            .orElseThrow(() -> new IllegalStateException("The Java source generator of Micronaut Sourcegen is not on the processor path"));
        for (ObjectDef definition : new TypeScriptStubGenerator(current).generate()) {
            try {
                StringWriter source = new StringWriter();
                generator.write(definition, source);
                String text = source.toString();
                stubSources.put(definition.getName(), text);
                Optional<GeneratedFile> file = javaVisitorContext.visitGeneratedSourceFile(definition.getPackageName(), definition.getSimpleName());
                if (file.isPresent()) {
                    file.get().write(writer -> writer.write(text));
                }
            } catch (IOException e) {
                javaVisitorContext.fail("Failed to write the Java type of " + definition.getName() + ": " + e.getMessage(), null);
            }
        }
    }

    private void process(ClassElement classElement, TypeScriptVisitorContext visitorContext) {
        if (classElement.hasAnnotation(Generated.class) || classElement.hasAnnotation(Vetoed.class)) {
            return;
        }
        try {
            DefaultElementBeanDefinitionBuilderFactory builderFactory = new DefaultElementBeanDefinitionBuilderFactory(visitorContext);
            for (OutputObjectDef output : BeanDefinitionCreatorFactory.produce(classElement, builderFactory, visitorContext)) {
                if (written.add(output.objectDef().getName())) {
                    write(output, visitorContext);
                }
            }
        } catch (ProcessingException e) {
            String message = e.getMessage();
            visitorContext.fail(message == null ? "Unknown error processing " + classElement.getName() : message,
                e.getOriginatingElement() instanceof io.micronaut.inject.ast.Element element ? element : classElement);
        }
    }

    private void write(OutputObjectDef output, TypeScriptVisitorContext visitorContext) {
        ObjectDef objectDef = output.objectDef();
        io.micronaut.inject.ast.Element[] originatingElements = output.originatingElements().getOriginatingElements();
        Class<?> serviceClass = output.serviceClass();
        if (serviceClass != null) {
            visitorContext.visitServiceDescriptor(serviceClass, objectDef.getName(), originatingElements[0]);
        }
        try (OutputStream outputStream = visitorContext.visitClass(objectDef.getName(), originatingElements)) {
            outputStream.write(ByteCodeWriterUtils.writeByteCode(objectDef, visitorContext));
        } catch (IOException e) {
            visitorContext.fail("Failed to write the bean definition " + objectDef.getName() + ": " + e.getMessage(), null);
        }
    }
}
