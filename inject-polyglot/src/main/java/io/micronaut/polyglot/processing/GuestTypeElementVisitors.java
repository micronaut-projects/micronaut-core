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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The type element visitors of a compilation of a guest language, and the order they are run in. The classes of such
 * a compilation are visited in one round: every visitor is started, each visits the classes and members it asks for,
 * and then each is told that the round, the compilation and its own work are over. What a visitor writes and the
 * beans it adds go to the visitor context of the language, which the caller reads afterwards.
 *
 * <p>Nothing here knows a language: the classes are Micronaut's elements, whichever source they were read from. A
 * language that has work of its own between the steps, as Python has for the visitor that writes its Java types,
 * calls the steps one by one; one that has none calls {@link #visit(Collection, VisitorContext)}.</p>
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
     * Finds the isolating and the aggregating visitors on the class path of the build.
     *
     * @param classLoader The class loader the visitors are registered with
     * @param context The context, which is warned of a visitor that cannot be used
     * @return The visitors that are enabled, in the order they run in
     */
    public static GuestTypeElementVisitors load(ClassLoader classLoader, VisitorContext context) {
        return load(classLoader,
            kind -> kind == TypeElementVisitor.VisitorKind.ISOLATING || kind == TypeElementVisitor.VisitorKind.AGGREGATING,
            warning -> context.warn(warning, null));
    }

    /**
     * Finds the visitors on the class path of the build.
     *
     * @param classLoader The class loader the visitors are registered with
     * @param kinds Which kinds of visitor are wanted
     * @param warnings Is told of a visitor that cannot be used, and why
     * @return The visitors that are enabled, in the order they run in
     */
    public static GuestTypeElementVisitors load(ClassLoader classLoader, Predicate<TypeElementVisitor.VisitorKind> kinds, Consumer<String> warnings) {
        return of(find(classLoader, warnings), kinds);
    }

    /**
     * Finds the visitors of every kind on the class path of the build, for a build that runs them in more than one
     * pass to look them up once.
     *
     * @param classLoader The class loader the visitors are registered with
     * @param warnings Is told of a visitor that cannot be used, and why
     * @return The visitors that are enabled, one of each class
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List<TypeElementVisitor<?, ?>> find(ClassLoader classLoader, Consumer<String> warnings) {
        Map<Class<?>, TypeElementVisitor> found = new LinkedHashMap<>();
        Collection<TypeElementVisitor> candidates = SoftServiceLoader.load(TypeElementVisitor.class, classLoader)
            .disableFork()
            .collectAll(visitor -> isUsable(visitor, warnings));
        for (TypeElementVisitor candidate : candidates) {
            found.putIfAbsent(candidate.getClass(), candidate);
        }
        if (found.isEmpty()) {
            // a class loader the entries of Micronaut's own service files cannot be listed through
            // the module has no module-info: it is loaded from the class path, where no service is declared
            //noinspection Java9UndeclaredServiceUsage
            Iterator<ServiceLoader.Provider<TypeElementVisitor>> providers = ServiceLoader.load(TypeElementVisitor.class, classLoader).stream().iterator();
            while (providers.hasNext()) {
                Class<? extends TypeElementVisitor> type = null;
                try {
                    ServiceLoader.Provider<TypeElementVisitor> provider = providers.next();
                    type = provider.type();
                    // the same as one listed through Micronaut's service files: an enabled visitor for this version
                    TypeElementVisitor visitor = provider.get();
                    if (isUsable(visitor, warnings)) {
                        found.putIfAbsent(type, visitor);
                    }
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    warnings.accept("Error loading TypeElementVisitor " + (type != null ? type.getName() : "") + ": " + e.getMessage());
                }
            }
        }
        List<TypeElementVisitor<?, ?>> visitors = new ArrayList<>(found.size());
        found.values().forEach(visitor -> visitors.add((TypeElementVisitor<?, ?>) visitor));
        return visitors;
    }

    /**
     * @param found Visitors found with {@link #find(ClassLoader, Consumer)}
     * @param kinds Which kinds of visitor are wanted
     * @return Those of the kinds wanted, in the order they run in
     */
    public static GuestTypeElementVisitors of(Collection<? extends TypeElementVisitor<?, ?>> found, Predicate<TypeElementVisitor.VisitorKind> kinds) {
        List<Loaded> loaded = new ArrayList<>(found.size());
        for (TypeElementVisitor<?, ?> visitor : found) {
            if (!kinds.test(visitor.getVisitorKind())) {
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

    /**
     * @param added Visitors that are not registered on the class path of the build
     * @return The visitors with those, in the order they run in
     */
    public GuestTypeElementVisitors with(Collection<? extends TypeElementVisitor<?, ?>> added) {
        if (added.isEmpty()) {
            return this;
        }
        List<Loaded> all = new ArrayList<>(visitors);
        added.forEach(visitor -> all.add(new Loaded(visitor)));
        OrderUtil.reverseSort(all);
        return new GuestTypeElementVisitors(all);
    }

    private static boolean isUsable(TypeElementVisitor<?, ?> visitor, Consumer<String> warnings) {
        if (!visitor.isEnabled()) {
            return false;
        }
        Requires requires = visitor.getClass().getAnnotation(Requires.class);
        if (requires != null && requires.sdk() == Requires.Sdk.MICRONAUT) {
            String version = requires.version();
            if (StringUtils.isNotEmpty(version) && !VersionUtils.isAtLeastMicronautVersion(version)) {
                warnings.accept("TypeElementVisitor [" + visitor.getClass().getName() + "] will be ignored because Micronaut version ["
                    + VersionUtils.MICRONAUT_VERSION + "] must be at least " + version);
                return false;
            }
        }
        return true;
    }

    /**
     * @param type A type of visitor
     * @param <V> The type
     * @return The visitor of that type, or null if none was found
     */
    public <V> @Nullable V find(Class<V> type) {
        for (Loaded loaded : visitors) {
            if (type.isInstance(loaded.visitor)) {
                return type.cast(loaded.visitor);
            }
        }
        return null;
    }

    /**
     * Whether one of the visitors aggregates: an aggregating visitor, or an isolating one that aggregates the
     * compilation when it finishes it.
     *
     * @return Whether one does: what it writes follows from every class of the sources, so a
     *     compilation of some of the sources has it see the classes of the others too
     */
    public boolean hasAggregating() {
        for (Loaded loaded : visitors) {
            if (loaded.visitor.getVisitorKind() == TypeElementVisitor.VisitorKind.AGGREGATING || loaded.visitor.aggregatesCompilation()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs the visitors over the classes of the compilation, from their start to their finish.
     *
     * @param classes The classes the sources declare
     * @param context The visitor context of the language
     */
    public void visit(Collection<? extends ClassElement> classes, VisitorContext context) {
        start(context);
        visitClasses(classes, context, element -> { });
        finishRound(context);
        finishCompilation(context);
        finish(context, visitor -> true);
    }

    /**
     * Tells every visitor that processing starts.
     *
     * @param context The visitor context of the language
     */
    public void start(VisitorContext context) {
        for (Loaded loaded : visitors) {
            run(loaded, "start", context, () -> loaded.visitor.start(context));
        }
    }

    /**
     * Has every visitor visit the classes it asks for, and the members of each that it asks for.
     *
     * @param classes The classes
     * @param context The visitor context of the language
     * @param beforeVisit Is given a class each time a visitor is about to visit it
     */
    public void visitClasses(Collection<? extends ClassElement> classes, VisitorContext context, Consumer<ClassElement> beforeVisit) {
        for (Loaded loaded : visitors) {
            for (ClassElement element : classes) {
                if (!element.hasAnnotation(Generated.class) && loaded.matchesClass(element)) {
                    beforeVisit.accept(element);
                    run(loaded, "visitClass", context, element, () -> visitClass(loaded, element, context));
                }
            }
        }
    }

    /**
     * Tells every visitor that the round is over. The classes of a guest language are one round, and so its last.
     *
     * @param context The visitor context of the language
     */
    public void finishRound(VisitorContext context) {
        for (Loaded loaded : visitors) {
            run(loaded, "finishRound", context, () -> loaded.visitor.finishRound(context));
        }
    }

    /**
     * Tells every visitor that the compilation is over.
     *
     * @param context The visitor context of the language
     */
    public void finishCompilation(VisitorContext context) {
        for (Loaded loaded : visitors) {
            run(loaded, "finishCompilation", context, () -> loaded.visitor.finishCompilation(context));
        }
    }

    /**
     * Has visitors finish their work.
     *
     * @param context The visitor context of the language
     * @param which The visitors to finish now: a language may have one that has to finish after the others
     */
    public void finish(VisitorContext context, Predicate<TypeElementVisitor<?, ?>> which) {
        for (Loaded loaded : visitors) {
            if (which.test(loaded.visitor)) {
                run(loaded, "finish", context, () -> loaded.visitor.finish(context));
            }
        }
    }

    private static void run(Loaded loaded, String phase, VisitorContext context, Runnable step) {
        run(loaded, phase, context, null, step);
    }

    // A failure is reported at the class that was visited, where there is one: the language says where its source is
    private static void run(Loaded loaded, String phase, VisitorContext context, @Nullable ClassElement visited, Runnable step) {
        try {
            step.run();
        } catch (ProcessingException | VirtualMachineError e) {
            if (e instanceof StackOverflowError) {
                fail(loaded, phase, context, visited, e);
            } else {
                throw e;
            }
        } catch (Throwable e) {
            fail(loaded, phase, context, visited, e);
        }
    }

    private static void fail(Loaded loaded, String phase, VisitorContext context, @Nullable ClassElement visited, Throwable e) {
        String message = e.getMessage();
        context.fail("TypeElementVisitor [" + loaded.visitor.getClass().getName() + "] failed during " + phase + ": "
            + (message == null ? e.toString() : message), visited);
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
                // a visitor that implements the raw interface names what it visits by its methods alone
                classAnnotation = visitor.getClassType();
                elementAnnotation = visitor.getElementType();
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
