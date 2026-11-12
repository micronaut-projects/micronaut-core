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
package io.micronaut.polyglot.processing;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.reflect.GenericTypeUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The type element visitors of a compilation of a guest language, and the order they are run in. The classes of such
 * a compilation are visited in one round: every visitor is started, each visits the classes and members it asks for,
 * and then each is told that the round, the compilation and its own work are over. What a visitor writes and the
 * beans it adds go to the visitor context of the language, which the caller reads afterwards.
 *
 * <p>Nothing here knows a language: the classes are Micronaut's elements, whichever source they were read from.</p>
 */
@Internal
@Experimental
public final class GuestTypeElementVisitors {

    private static final String OBJECT = Object.class.getName();

    private final List<Loaded> visitors;

    private GuestTypeElementVisitors(List<Loaded> visitors) {
        this.visitors = visitors;
    }

    /**
     * Finds the visitors on the class path of the build.
     *
     * @param classLoader The class loader the visitors are registered with
     * @param context The context, which is told about a visitor that cannot be used
     * @return The visitors that are enabled, in the order they run in
     */
    @SuppressWarnings("rawtypes")
    public static GuestTypeElementVisitors load(ClassLoader classLoader, VisitorContext context) {
        Map<Class<?>, TypeElementVisitor> found = new LinkedHashMap<>();
        Collection<TypeElementVisitor> candidates = SoftServiceLoader.load(TypeElementVisitor.class, classLoader)
            .disableFork()
            .collectAll(visitor -> isUsable(visitor, context));
        for (TypeElementVisitor candidate : candidates) {
            if (candidate != null) {
                found.putIfAbsent(candidate.getClass(), candidate);
            }
        }
        List<Loaded> loaded = new ArrayList<>(found.size());
        for (TypeElementVisitor<?, ?> visitor : found.values()) {
            TypeElementVisitor.VisitorKind kind = visitor.getVisitorKind();
            if (kind != TypeElementVisitor.VisitorKind.ISOLATING && kind != TypeElementVisitor.VisitorKind.AGGREGATING) {
                continue;
            }
            try {
                loaded.add(new Loaded(visitor));
            } catch (TypeNotPresentException | NoClassDefFoundError e) {
                // the annotation the visitor asks for is not on the class path, so no class can carry it
            }
        }
        OrderUtil.reverseSort(loaded);
        return new GuestTypeElementVisitors(loaded);
    }

    private static boolean isUsable(TypeElementVisitor<?, ?> visitor, VisitorContext context) {
        if (!visitor.isEnabled()) {
            return false;
        }
        Requires requires = visitor.getClass().getAnnotation(Requires.class);
        if (requires != null && requires.sdk() == Requires.Sdk.MICRONAUT) {
            String version = requires.version();
            if (StringUtils.isNotEmpty(version) && !VersionUtils.isAtLeastMicronautVersion(version)) {
                context.warn("The type element visitor [" + visitor.getClass().getName() + "] is ignored: it needs Micronaut " + version
                    + ", and this is " + VersionUtils.MICRONAUT_VERSION, null);
                return false;
            }
        }
        return true;
    }

    /**
     * Runs the visitors over the classes of the compilation, from their start to their finish.
     *
     * @param classes The classes the sources declare
     * @param context The visitor context of the language
     */
    public void visit(Collection<? extends ClassElement> classes, VisitorContext context) {
        for (Loaded loaded : visitors) {
            run(loaded, "start", context, () -> loaded.visitor.start(context));
        }
        for (Loaded loaded : visitors) {
            for (ClassElement element : classes) {
                if (!element.hasAnnotation(Generated.class) && loaded.matchesClass(element)) {
                    run(loaded, "visitClass", context, () -> visitClass(loaded, element, context));
                }
            }
        }
        // the classes of a guest language are one round, and so its last
        for (Loaded loaded : visitors) {
            run(loaded, "finishRound", context, () -> loaded.visitor.finishRound(context));
        }
        for (Loaded loaded : visitors) {
            run(loaded, "finishCompilation", context, () -> loaded.visitor.finishCompilation(context));
        }
        for (Loaded loaded : visitors) {
            run(loaded, "finish", context, () -> loaded.visitor.finish(context));
        }
    }

    private static void run(Loaded loaded, String phase, VisitorContext context, Runnable step) {
        try {
            step.run();
        } catch (ProcessingException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            String message = e.getMessage();
            context.fail("The type element visitor [" + loaded.visitor.getClass().getName() + "] failed during " + phase + ": "
                + (message == null ? e.toString() : message), null);
        }
    }

    private static void visitClass(Loaded loaded, ClassElement element, VisitorContext context) {
        TypeElementVisitor<?, ?> visitor = loaded.visitor;
        TypeElementQuery query = visitor.query();
        visitor.visitClass(element, context);
        if (query.includesConstructors()) {
            for (ConstructorElement constructor : element.getEnclosedElements(ElementQuery.CONSTRUCTORS)) {
                if (loaded.matchesElement(constructor)) {
                    visitor.visitConstructor(constructor, context);
                }
            }
        }
        boolean fields = query.includesFields() || query.includesEnumConstants();
        boolean methods = query.includesMethods();
        List<? extends MemberElement> members;
        if (methods && fields) {
            members = element.getEnclosedElements(ElementQuery.ALL_FIELD_AND_METHODS);
        } else if (methods) {
            members = element.getEnclosedElements(ElementQuery.ALL_METHODS);
        } else if (fields) {
            members = element.getEnclosedElements(ElementQuery.ALL_FIELDS);
        } else {
            return;
        }
        for (MemberElement member : members) {
            if (!loaded.matchesElement(member)) {
                continue;
            }
            if (member instanceof EnumConstantElement constant) {
                if (query.includesEnumConstants()) {
                    visitor.visitEnumConstant(constant, context);
                }
            } else if (member instanceof FieldElement field) {
                if (query.includesFields()) {
                    visitor.visitField(field, context);
                }
            } else if (member instanceof MethodElement method && methods) {
                visitor.visitMethod(method, context);
            }
        }
    }

    /**
     * A visitor and the annotations it asks a class and a member to carry, which its type arguments name.
     */
    private static final class Loaded implements Ordered {

        private final TypeElementVisitor<?, ?> visitor;
        private final String classAnnotation;
        private final String elementAnnotation;

        Loaded(TypeElementVisitor<?, ?> visitor) {
            this.visitor = visitor;
            Class<?>[] arguments = GenericTypeUtils.resolveTypeArguments(visitor.getClass(), TypeElementVisitor.class);
            if (arguments.length == 2) {
                classAnnotation = arguments[0] == Object.class ? visitor.getClassType() : arguments[0].getName();
                elementAnnotation = arguments[1] == Object.class ? visitor.getElementType() : arguments[1].getName();
            } else {
                classAnnotation = OBJECT;
                elementAnnotation = OBJECT;
            }
        }

        @Override
        public int getOrder() {
            return visitor.getOrder();
        }

        boolean matchesClass(AnnotationMetadata metadata) {
            return classAnnotation.equals(OBJECT) || metadata.hasStereotype(classAnnotation);
        }

        boolean matchesElement(AnnotationMetadata metadata) {
            return elementAnnotation.equals(OBJECT) || metadata.hasStereotype(elementAnnotation);
        }
    }
}
