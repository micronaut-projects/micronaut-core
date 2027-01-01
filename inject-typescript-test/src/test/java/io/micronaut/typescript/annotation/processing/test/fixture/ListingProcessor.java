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

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.Set;

/**
 * A processor that is none of Micronaut's, and does nothing unless a compilation has its option: it writes a file for
 * each class of a package, named otherwise than the class, and does not say what it writes the file for.
 */
public final class ListingProcessor extends AbstractProcessor {

    private static final String LISTED = "fixture.listed.package";

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of("*");
    }

    @Override
    public Set<String> getSupportedOptions() {
        return Set.of(LISTED);
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        String listed = processingEnv.getOptions().get(LISTED);
        for (Element element : round.getRootElements()) {
            if (processingEnv.getElementUtils().getPackageOf(element).getQualifiedName().contentEquals(String.valueOf(listed))) {
                String name = element.getSimpleName().toString();
                try (Writer out = processingEnv.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "", listed + "/listed-" + name + ".txt").openWriter()) {
                    out.write(name);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        return false;
    }
}
