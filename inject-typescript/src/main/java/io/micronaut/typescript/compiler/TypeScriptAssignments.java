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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Internal;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the code of a class or a module assigns or changes after it was created: the fields of a class, or the variables
 * of a module.
 */
@Internal
final class TypeScriptAssignments {

    private static final String EXPRESSION = "expression";
    private static final String IDENTIFIER = "Identifier";
    private static final String ELEMENT_ACCESS_EXPRESSION = "ElementAccessExpression";

    private static final Set<String> FUNCTIONS = Set.of("FunctionDeclaration", "FunctionExpression", "ArrowFunction", "MethodDeclaration", "Constructor",
        "GetAccessor", "SetAccessor");
    // the methods that change an array, a Map or a Set, and what such a collection is declared as or created by
    private static final Set<String> MUTATORS = Set.of("push", "pop", "shift", "unshift", "splice", "sort", "reverse", "fill", "copyWithin",
        "set", "add", "delete", "clear");
    private static final Set<String> COLLECTIONS = Set.of("Array", "Map", "Set", "WeakMap", "WeakSet");
    private static final Pattern COLLECTION_TYPE = Pattern.compile("(Array|ReadonlyArray|Map|Set|WeakMap|WeakSet)\\s*<.*", Pattern.DOTALL);
    private static final Set<String> COMPARISONS = Set.of("EqualsEqualsToken", "EqualsEqualsEqualsToken", "ExclamationEqualsToken",
        "ExclamationEqualsEqualsToken", "LessThanEqualsToken", "GreaterThanEqualsToken");

    private final TscSourceFile file;
    private final @Nullable String className;
    private final Set<String> assigned = new HashSet<>();
    private final Set<String> mutated = new HashSet<>();

    /**
     * @param file The file
     * @param className The name of the class whose fields are meant, or null for the variables of the module
     */
    TypeScriptAssignments(TscSourceFile file, @Nullable String className) {
        this.file = file;
        this.className = className;
    }

    /**
     * Reads a member of a class.
     *
     * @param member The member
     */
    void ofMember(int member) {
        collect(member, true, true, Set.of());
    }

    /**
     * Reads the module.
     */
    void ofModule() {
        collect(file.root(), false, false, Set.of());
    }

    /**
     * @param name The name of a field or of a variable
     * @param declaration Its declaration
     * @return Whether it is assigned, or holds a collection that is changed
     */
    boolean isReassigned(String name, int declaration) {
        return assigned.contains(name) || mutated.contains(name) && holdsCollection(declaration);
    }

    /**
     * Collects what is assigned under a node: the names of the fields of {@code this}, or the names of variables
     * that no enclosing function declares. Only an assignment inside a function counts for a variable, since what
     * a module assigns as it is loaded is how the variable starts. What a method changes in a collection one holds is
     * collected apart, since only one that holds a collection of JavaScript changes by it.
     */
    private void collect(int node, boolean ofThis, boolean inFunction, Set<String> shadowed) {
        Set<String> hidden = shadowed;
        boolean inside = inFunction;
        if (!ofThis && FUNCTIONS.contains(file.kindName(node))) {
            hidden = new HashSet<>(shadowed);
            declaredNames(node, hidden, true);
            inside = true;
        }
        int target = 0;
        int changed = 0;
        if (file.is(node, "BinaryExpression")) {
            String operator = file.kindName(file.child(node, "operatorToken"));
            if (operator.endsWith("EqualsToken") && !COMPARISONS.contains(operator)) {
                target = file.child(node, "left");
                if (file.is(target, ELEMENT_ACCESS_EXPRESSION)) {
                    // an element of what the field holds: items[i] = item, cache[key] = value
                    changed = file.child(target, EXPRESSION);
                    target = 0;
                }
            }
        } else if (file.is(node, "PrefixUnaryExpression") || file.is(node, "PostfixUnaryExpression")) {
            String operator = file.operatorName(node);
            if ("PlusPlusToken".equals(operator) || "MinusMinusToken".equals(operator)) {
                target = file.child(node, "operand");
                if (file.is(target, ELEMENT_ACCESS_EXPRESSION)) {
                    changed = file.child(target, EXPRESSION);
                    target = 0;
                }
            }
        } else if (file.is(node, "CallExpression")) {
            // a method that changes a collection: items.push(item), names.set(key, name)
            int callee = file.child(node, EXPRESSION);
            if (file.is(callee, "PropertyAccessExpression") && MUTATORS.contains(file.text(file.child(callee, "name")))) {
                changed = file.child(callee, EXPRESSION);
            }
        } else if (file.is(node, "DeleteExpression") && file.is(file.child(node, EXPRESSION), ELEMENT_ACCESS_EXPRESSION)) {
            changed = file.child(file.child(node, EXPRESSION), EXPRESSION);
        }
        String name = assignedName(target, ofThis, inside);
        if (name != null && !hidden.contains(name)) {
            assigned.add(name);
        }
        String collection = assignedName(changed, ofThis, inside);
        if (collection != null && !hidden.contains(collection)) {
            mutated.add(collection);
        }
        for (int child : file.children(node)) {
            collect(child, ofThis, inside, hidden);
        }
    }

    // The field of this or the class, or the variable, that an expression names, or null
    private @Nullable String assignedName(int target, boolean ofThis, boolean inside) {
        if (target == 0) {
            return null;
        }
        if (ofThis && file.is(target, "PropertyAccessExpression") && isSelf(file.child(target, EXPRESSION))) {
            return file.text(file.child(target, "name"));
        }
        if (!ofThis && inside && file.is(target, IDENTIFIER)) {
            return file.text(target);
        }
        return null;
    }

    /**
     * Whether a field, a property of the constructor or a variable holds a collection of JavaScript, by how it is
     * declared: an array or a Map or a Set by its type, or an array literal or such a collection created as it
     * starts. Only of such a one does a method like push or set change state: an injected Java object has methods
     * of those names too.
     */
    private boolean holdsCollection(int declaration) {
        int typeNode = file.child(declaration, "type");
        if (typeNode != 0) {
            String text = file.sourceText(typeNode).strip();
            return text.endsWith("[]") || COLLECTION_TYPE.matcher(text).matches();
        }
        int initializer = file.child(declaration, "initializer");
        if (file.is(initializer, "ArrayLiteralExpression")) {
            return true;
        }
        if (file.is(initializer, "NewExpression")) {
            int created = file.child(initializer, EXPRESSION);
            return file.is(created, IDENTIFIER) && COLLECTIONS.contains(file.text(created));
        }
        return false;
    }

    // this, or the class by its name, through which a static field is assigned
    private boolean isSelf(int expression) {
        return file.is(expression, "ThisKeyword") || file.is(expression, IDENTIFIER) && className != null && className.equals(file.text(expression));
    }

    /** The names a function declares: its parameters, and the variables anywhere in its body. */
    private void declaredNames(int node, Set<String> names, boolean top) {
        if (file.is(node, "Parameter") || file.is(node, "VariableDeclaration")) {
            int name = file.child(node, "name");
            String text = file.is(name, IDENTIFIER) ? file.text(name) : null;
            if (text != null) {
                names.add(text);
            }
        }
        if (!top && FUNCTIONS.contains(file.kindName(node))) {
            // what a nested function declares is hidden only inside it
            return;
        }
        for (int child : file.children(node)) {
            declaredNames(child, names, false);
        }
    }
}
