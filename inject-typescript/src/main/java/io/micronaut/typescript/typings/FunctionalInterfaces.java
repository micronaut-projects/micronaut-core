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
package io.micronaut.typescript.typings;

import org.jspecify.annotations.Nullable;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Signature;
import java.lang.reflect.AccessFlag;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The abstract methods an interface has, with those of the interfaces it extends: what tells whether GraalJS turns a
 * JavaScript function into it. A method an interface declares again is counted once, a method that an interface
 * gives a body is not abstract to the interfaces that extend it, and a method every object has, as {@code equals},
 * is not one a function has to be.
 */
final class FunctionalInterfaces {

    // what every object has, by name and the erased types of its parameters
    private static final Set<String> OBJECT_METHODS = Set.of("equals(Ljava/lang/Object;)", "hashCode()", "toString()");

    private FunctionalInterfaces() {
    }

    /**
     * @param model An interface
     * @param classes The classes that are declared, by their binary names
     * @return How many abstract methods it has, or 2 where an interface it extends is not declared and may add some
     */
    static int abstractCount(ClassModel model, Map<String, ClassModel> classes) {
        Found found = find(model, classes);
        return found.unknown ? Math.max(2, found.methods.size()) : found.methods.size();
    }

    /**
     * @param model An interface
     * @param classes The classes that are declared, by their binary names
     * @return Its single abstract method, also where an interface it extends declares it, or null where it has none
     *     or several
     */
    static @Nullable Single single(ClassModel model, Map<String, ClassModel> classes) {
        Found found = find(model, classes);
        if (found.methods.size() != 1) {
            return null;
        }
        Single single = found.methods.values().iterator().next();
        // an interface that is not declared may add one, unless the interface itself declares the method
        return found.unknown && !single.path().isEmpty() ? null : single;
    }

    // The interfaces are visited nearest first, so that what an interface says of a method is what an interface
    // that extends it says, where it says anything
    private static Found find(ClassModel model, Map<String, ClassModel> classes) {
        Map<String, Single> methods = new LinkedHashMap<>();
        // what the methods counted so far are, by name and number of parameters
        Map<String, List<Decided>> decided = new HashMap<>();
        boolean unknown = false;
        Deque<Single> queue = new ArrayDeque<>();
        queue.add(new Single(model, null, List.of()));
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            Single next = queue.poll();
            ClassModel current = next.owner();
            if (!visited.add(current.thisClass().asInternalName())) {
                continue;
            }
            Set<String> own = new HashSet<>();
            for (MethodModel method : current.methods()) {
                String name = method.methodName().stringValue();
                if (method.flags().has(AccessFlag.STATIC) || name.startsWith("<") || OBJECT_METHODS.contains(overrideKey(method))) {
                    continue;
                }
                // by name and number of parameters, which a method that overrides one of a generic interface keeps.
                // Overloads an interface declares itself are methods of their own: apply(String) and apply(Integer).
                // So are those of two interfaces where neither takes a type variable, whose erased parameters
                // tell them apart: an interface that extends one with apply(String) and one with apply(Integer)
                // has both.
                String byArity = name + "/" + method.methodTypeSymbol().parameterCount();
                Decided seen = new Decided(overrideKey(method), takesTypeVariable(method), current);
                List<Decided> same = decided.computeIfAbsent(byArity, ignored -> new ArrayList<>());
                boolean overrides = own.add(byArity) && same.stream().anyMatch(earlier -> earlier.overriddenBy(seen));
                if (!overrides && same.stream().noneMatch(earlier -> earlier.key().equals(seen.key()))) {
                    same.add(seen);
                    if (method.flags().has(AccessFlag.ABSTRACT)) {
                        methods.put(seen.key(), new Single(current, method, next.path()));
                    }
                }
            }
            for (Signature.ClassTypeSig extended : superinterfaces(current)) {
                ClassModel superinterface = classes.get(binaryName(extended));
                if (superinterface == null) {
                    unknown = true;
                    continue;
                }
                List<Signature.ClassTypeSig> path = new ArrayList<>(next.path());
                path.add(extended);
                queue.add(new Single(superinterface, null, List.copyOf(path)));
            }
        }
        return new Found(methods, unknown);
    }

    private static List<Signature.ClassTypeSig> superinterfaces(ClassModel model) {
        return model.findAttribute(Attributes.signature())
            .map(attribute -> attribute.asClassSignature().superinterfaceSignatures())
            .orElseGet(() -> model.interfaces().stream().map(type -> Signature.ClassTypeSig.of(type.asSymbol())).toList());
    }

    // Whether a parameter of a method is a type variable, or an array of one, whose erasure says nothing of what
    // an interface that extends its own makes of it
    private static boolean takesTypeVariable(MethodModel method) {
        return method.findAttribute(Attributes.signature())
            .map(attribute -> attribute.asMethodSignature().arguments().stream().anyMatch(FunctionalInterfaces::isTypeVariable))
            .orElse(false);
    }

    private static boolean isTypeVariable(Signature signature) {
        return signature instanceof Signature.TypeVarSig
            || signature instanceof Signature.ArrayTypeSig array && isTypeVariable(array.componentSignature());
    }

    private static String overrideKey(MethodModel method) {
        String descriptor = method.methodTypeSymbol().descriptorString();
        return method.methodName().stringValue() + descriptor.substring(0, descriptor.indexOf(')') + 1);
    }

    private static String binaryName(Signature.ClassTypeSig type) {
        return type.outerType()
            .map(outer -> binaryName(outer) + "$" + type.className())
            .orElseGet(() -> type.className().replace('/', '.'));
    }

    /**
     * The single abstract method of an interface.
     *
     * @param owner The interface that declares it
     * @param method The method, null while it is searched for
     * @param path The supertypes from the interface that was asked about to the one that declares the method, each as
     *     the one before it names it, with its type arguments: empty where the interface declares the method itself
     */
    record Single(ClassModel owner, @Nullable MethodModel method, List<Signature.ClassTypeSig> path) {
    }

    private record Found(Map<String, Single> methods, boolean unknown) {
    }

    // A method that was counted, or that hides those of the interfaces further away
    private record Decided(String key, boolean generic, ClassModel owner) {

        // Whether a method of an interface further away is this one: the same erased parameters, or parameters one
        // of the two leaves to a type variable. Two methods of one interface are never each other.
        boolean overriddenBy(Decided further) {
            return owner != further.owner && (key.equals(further.key) || generic || further.generic);
        }
    }
}
