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
package io.micronaut.typescript.tool;

import io.micronaut.core.annotation.Internal;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.InnerClassesAttribute;
import java.lang.classfile.attribute.SourceDebugExtensionAttribute;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.util.List;

/**
 * What a class file declares: the class file without what its methods do.
 *
 * <p>The TypeScript sources are compiled against the Java classes of a class path for what those declare: their
 * members and the types of those, their annotations, what they extend. An edit of the body of a Java method changes
 * the class file and nothing of that, so a compilation that asks whether the class path is what it was asks for the
 * declarations, and does not compile the TypeScript sources again for such an edit.</p>
 */
@Internal
final class ClassDeclarations {

    // written again with a constant pool of its own: the constants a body adds, or has in another order, do not count
    private static final ClassFile CLASS_FILE = ClassFile.of(ClassFile.ConstantPoolSharingOption.NEW_POOL);
    // with the code go the line numbers and the local variables in it, and the bootstrap methods only code names
    private static final MethodTransform WITHOUT_CODE = MethodTransform.dropping(element -> element instanceof CodeAttribute);

    private ClassDeclarations() {
    }

    /**
     * @param classFile A class file
     * @return The class file without the bodies of its methods and without the name of its source. Bytes that are
     *     no class file this release reads are returned as they are.
     */
    static byte[] of(byte[] classFile) {
        try {
            ClassModel model = CLASS_FILE.parse(classFile);
            String topLevel = topLevel(model.thisClass().asInternalName());
            return CLASS_FILE.transformClass(model, (builder, element) -> {
                if (element instanceof SourceFileAttribute || element instanceof SourceDebugExtensionAttribute) {
                    return;
                }
                if (element instanceof InnerClassesAttribute nested) {
                    // The nested classes of the class and of the class it is nested in. A class file also lists the
                    // nested classes of others that it names, and a body names some that a signature does not: the
                    // lookup of method handles, which the concatenation of strings brings with it
                    List<InnerClassInfo> own = nested.classes().stream().filter(info -> topLevel(info.innerClass().asInternalName()).equals(topLevel)).toList();
                    if (!own.isEmpty()) {
                        builder.with(InnerClassesAttribute.of(own));
                    }
                } else if (element instanceof MethodModel method) {
                    builder.transformMethod(method, WITHOUT_CODE);
                } else {
                    builder.with(element);
                }
            });
        } catch (RuntimeException e) {
            return classFile;
        }
    }

    // The class a nested class is declared in at the top, by its internal name: a/B for a/B$C$1
    private static String topLevel(String internalName) {
        int dollar = internalName.indexOf('$', internalName.lastIndexOf('/') + 1);
        return dollar > internalName.lastIndexOf('/') + 1 ? internalName.substring(0, dollar) : internalName;
    }
}
