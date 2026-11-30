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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Works out how a module that is running becomes the module as it is written now, without evaluating it again: the
 * module keeps its classes, its functions and what it holds, which every other module and every object refers to.
 *
 * <p>What can be given a running module is what a method does. The methods and accessors of a class are evaluated
 * again, in the scope of the module, as the members of a class that extends what the class extends, and are put
 * where the old ones are: on the prototype of the class, and on the class for the static ones. A function the
 * module declares is assigned again. The script that does both has each of them on the line it has in the module,
 * so an error names the line it would after a restart.</p>
 *
 * <p>Anything else that changed is refused, and the application restarts: what is outside the classes and the
 * functions, what a class extends, its constructor, its fields and its static blocks, which the objects that exist
 * were created by, and the set of its methods. So is a class with private names, which methods of another evaluation
 * cannot read, a class with a method whose name is the result of a call or of an assignment, which would be evaluated
 * a second time, and a module whose methods a decorator wraps.</p>
 *
 * <p>The JavaScript is what the TypeScript compiler emits, which ends every statement and every field with a
 * semicolon. In JavaScript that leaves them out, a declaration or a member that follows one without a semicolon is
 * read as part of it: an edit there is then refused, and never patched wrongly.</p>
 */
@Internal
final class JsModulePatch {

    /**
     * What the script calls with a class and the class that has its methods as they are now.
     */
    static final String PATCH_CLASS = "__micronautPatchClass";

    /**
     * What the script calls for what a class extends.
     */
    static final String PATCH_BASE = "__micronautPatchBase";

    // a helper of the TypeScript compiler that applies decorators to members after their class is declared
    private static final Pattern DECORATED = Pattern.compile("\\b__(?:decorate|esDecorate)\\b");

    private JsModulePatch() {
    }

    /**
     * @param path The absolute path of the module, which an error in the script is reported with
     * @param was The JavaScript of the module as it runs
     * @param now The JavaScript of the module as it is written now
     * @return The script to evaluate in the scope of the module, or null where no method and no function changed
     * @throws Refused If the change is more than what methods and functions do
     */
    static @Nullable String script(String path, String was, String now) {
        List<JsModuleScan.Item> before;
        List<JsModuleScan.Item> after;
        try {
            before = JsModuleScan.items(was);
            after = JsModuleScan.items(now);
        } catch (IllegalArgumentException e) {
            throw new Refused("the JavaScript of " + path + " could not be read: " + e.getMessage());
        }
        if (before.size() != after.size()) {
            throw new Refused(path + " declares other classes or functions than it did");
        }
        if (!outside(was, before).equals(outside(now, after))) {
            throw new Refused("something outside the classes and the functions of " + path + " changed");
        }
        StringBuilder script = new StringBuilder(now.length() + 256);
        int written = 0;
        boolean patched = false;
        for (int i = 0; i < after.size(); i++) {
            JsModuleScan.Item old = before.get(i);
            JsModuleScan.Item item = after.get(i);
            if (old.isClass() != item.isClass() || !old.name().equals(item.name())) {
                throw new Refused(path + " declares other classes or functions than it did");
            }
            if (JsModuleScan.tokens(was, old.start(), old.end()).equals(JsModuleScan.tokens(now, item.start(), item.end()))) {
                continue;
            }
            blank(script, now, written, item.start());
            if (item.isClass()) {
                check(path, was, old, now, item);
                patchClass(script, now, item);
            } else {
                // what exports the function is read once, as the module is linked: export added or taken away, or
                // export default, is another module
                if (!JsModuleScan.tokens(was, old.start(), old.body()).equals(JsModuleScan.tokens(now, item.start(), item.body()))) {
                    throw new Refused("how " + path + " exports the function " + item.name() + " changed");
                }
                // the function is assigned to the name the module declares it by, which whoever calls it reads
                blank(script, now, item.start(), item.body());
                script.append(item.name()).append(" = ").append(now, item.body(), item.end()).append(';');
            }
            written = item.end();
            patched = true;
        }
        if (!patched) {
            return null;
        }
        blank(script, now, written, now.length());
        // what an error in a method names: the module, and the line the method has in it
        return script.append("\n//# sourceURL=").append(path).toString();
    }

    // What a class must have kept for its methods to be given to it
    private static void check(String path, String was, JsModuleScan.Item old, String now, JsModuleScan.Item item) {
        String name = item.name();
        if (!JsModuleScan.tokens(was, old.start(), old.body()).equals(JsModuleScan.tokens(now, item.start(), item.body()))) {
            throw new Refused("what the class " + name + " of " + path + " extends changed");
        }
        if (old.privateNames() || item.privateNames()) {
            throw new Refused("the class " + name + " of " + path + " has private names, which its methods read only where they are evaluated with it");
        }
        if (!kept(was, old).equals(kept(now, item))) {
            throw new Refused("the constructor, a field or a static block of the class " + name + " of " + path + " changed, which the objects that exist were created by");
        }
        List<String> methods = new ArrayList<>();
        List<String> methodsBefore = new ArrayList<>();
        item.members().stream().filter(member -> member.method() && !member.isConstructor()).forEach(member -> methods.add(member.signature()));
        old.members().stream().filter(member -> member.method() && !member.isConstructor()).forEach(member -> methodsBefore.add(member.signature()));
        methods.sort(null);
        methodsBefore.sort(null);
        if (!methods.equals(methodsBefore)) {
            throw new Refused("the class " + name + " of " + path + " has other methods than it had");
        }
        if (item.members().stream().anyMatch(member -> member.method() && member.isNamedByAnEvaluation())) {
            throw new Refused("a method of the class " + name + " of " + path + " has a name that is evaluated, which the patch would evaluate again");
        }
        if (DECORATED.matcher(now).find()) {
            throw new Refused("a decorator is applied to members of " + path + ", which wraps the methods it is given");
        }
    }

    // The members of a class that are not given again: its constructor, its fields and its static blocks
    private static List<String> kept(String source, JsModuleScan.Item item) {
        List<String> kept = new ArrayList<>();
        for (JsModuleScan.Member member : item.members()) {
            if (!member.method() || member.isConstructor()) {
                kept.add(JsModuleScan.tokens(source, member.start(), member.end()));
            }
        }
        return kept;
    }

    // The class as one that has its methods alone, each where it is in the module
    private static void patchClass(StringBuilder script, String now, JsModuleScan.Item item) {
        boolean derived = JsModuleScan.tokens(now, item.start(), item.body()).contains(" extends ");
        script.append(PATCH_CLASS).append('(').append(item.name()).append(", class ");
        if (derived) {
            // what the class extends is what it extended: the expression is not evaluated a second time
            script.append("extends ").append(PATCH_BASE).append('(').append(item.name()).append(") ");
        }
        script.append('{');
        blank(script, now, item.start(), item.body());
        int written = item.body() + 1;
        for (JsModuleScan.Member member : item.members()) {
            blank(script, now, written, member.start());
            if (member.method() && !member.isConstructor()) {
                script.append(now, member.start(), member.end());
            } else {
                blank(script, now, member.start(), member.end());
            }
            written = member.end();
        }
        blank(script, now, written, item.end() - 1);
        script.append("});");
    }

    // A part of the source with nothing in it: its lines, and a space for what is on them, so that what follows is
    // on the line and in the column it has in the module
    private static void blank(StringBuilder script, String source, int from, int to) {
        for (int i = from; i < to; i++) {
            script.append(source.charAt(i) == '\n' ? '\n' : ' ');
        }
    }

    // What a module has outside its classes and its functions, as tokens
    private static String outside(String source, List<JsModuleScan.Item> items) {
        StringBuilder outside = new StringBuilder();
        int from = 0;
        for (JsModuleScan.Item item : items) {
            outside.append(JsModuleScan.tokens(source, from, item.start())).append(" #");
            from = item.end();
        }
        return outside.append(JsModuleScan.tokens(source, from, source.length())).toString();
    }

    /**
     * A change that is more than a running module can be given.
     */
    static final class Refused extends RuntimeException {

        Refused(String message) {
            super(message);
        }
    }
}
