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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * Looks at the elements of a source while it is compiled.
 */
abstract class AbstractElementInspectionSpec extends AbstractTypeScriptTypeElementSpec {

    private Closure<?> inspection
    private Throwable failure

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        if (inspection == null) {
            return []
        }
        return [new TypeElementVisitor<Object, Object>() {
            private boolean inspected

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (!inspected && element.name.startsWith("app.")) {
                    inspected = true
                    try {
                        Closure<ClassElement> type = { String name -> context.getClassElement("app." + name).get() }
                        if (inspection.maximumNumberOfParameters == 2) {
                            inspection.call(type, context)
                        } else {
                            inspection.call(type)
                        }
                    } catch (Throwable e) {
                        failure = e
                    }
                }
            }
        }]
    }

    /**
     * @param source A source, in the package {@code app}
     * @param inspection Receives a closure that gives the element of a type by its simple name, and the visitor
     *     context if it takes two parameters
     * @return true, when the inspection has run
     */
    protected boolean inspect(String source, Closure<?> inspection) {
        this.inspection = inspection
        this.failure = null
        try {
            buildOutput("app", source)
        } finally {
            this.inspection = null
        }
        if (failure != null) {
            throw failure
        }
        return true
    }
}
