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

import io.micronaut.context.annotation.Prototype;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

/**
 * Sees the beans of the packages whose names start with {@code beanelements}, leaves out one named {@code Excluded},
 * and adds a string for what it saw.
 */
public class BeanRecorder implements BeanElementVisitor<Prototype> {

    public BeanElement seen;
    public boolean started;
    public boolean finished;

    @Override
    public void start(VisitorContext visitorContext) {
        seen = null;
        started = true;
        finished = false;
    }

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        Element producing = beanElement.getProducingElement();
        String name = producing instanceof MemberElement member ? member.getDeclaringType().getName() : producing.getName();
        if (name.equals("beanelements.Excluded")) {
            return null;
        }
        if (name.startsWith("beanelements")) {
            seen = beanElement;
        }
        return beanElement;
    }

    @Override
    public void finish(VisitorContext visitorContext) {
        if (seen != null) {
            visitorContext.getClassElement(String.class).ifPresent(type -> seen.addAssociatedBean(type, visitorContext)
                .createWith(type.getEnclosedElement(ElementQuery.of(ConstructorElement.class)
                    .filter(constructor -> constructor.hasParameters() && constructor.getParameters()[0].getType().isAssignable(String.class))).orElseThrow())
                .withParameters(parameters -> parameters[0].injectValue("recorded")));
        }
        finished = true;
    }
}
