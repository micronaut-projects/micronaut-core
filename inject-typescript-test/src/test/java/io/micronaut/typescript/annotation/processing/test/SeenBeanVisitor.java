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
package io.micronaut.typescript.annotation.processing.test;

import io.micronaut.context.annotation.Prototype;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Keeps what it is told of the prototypes of a package while a specification has it enabled, leaves one out, and adds a
 * bean.
 */
public final class SeenBeanVisitor implements BeanElementVisitor<Prototype> {

    static volatile boolean enabled;
    static volatile BeanElement seen;
    static volatile Set<String> beanTypes = Set.of();
    static volatile Set<String> injectionPoints = Set.of();
    static volatile boolean started;
    static volatile boolean finished;

    static void reset(boolean enable) {
        enabled = enable;
        seen = null;
        started = false;
        finished = false;
        beanTypes = Set.of();
        injectionPoints = Set.of();
    }

    @Override
    public void start(VisitorContext visitorContext) {
        started = enabled;
    }

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        if (!enabled) {
            return beanElement;
        }
        Element producing = beanElement.getProducingElement();
        String name = producing instanceof MemberElement member ? member.getDeclaringType().getName() : producing.getName();
        if (name.startsWith("seen.Test")) {
            seen = beanElement;
            beanTypes = names(beanElement.getBeanTypes());
            injectionPoints = names(beanElement.getInjectionPoints());
        }
        return name.equals("seen.Excluded") ? null : beanElement;
    }

    private static Set<String> names(Iterable<? extends Element> elements) {
        Set<String> names = new LinkedHashSet<>();
        elements.forEach(element -> names.add(element.getName()));
        return names;
    }

    @Override
    public void finish(VisitorContext visitorContext) {
        if (!enabled) {
            return;
        }
        BeanElement bean = seen;
        if (bean != null) {
            visitorContext.getClassElement(String.class).ifPresent(string -> bean.addAssociatedBean(string, visitorContext)
                .createWith(string.getEnclosedElement(ElementQuery.of(ConstructorElement.class)
                    .filter(constructor -> constructor.hasParameters() && constructor.getParameters()[0].getType().isAssignable(String.class))).orElseThrow())
                .withParameters(parameters -> parameters[0].injectValue("test")));
        }
        finished = true;
    }
}
