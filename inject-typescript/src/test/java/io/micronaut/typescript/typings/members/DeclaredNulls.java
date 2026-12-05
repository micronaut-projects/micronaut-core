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
package io.micronaut.typescript.typings.members;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Says what may be null by annotations on the declarations, as jakarta.annotation does, and by one of the class
 * file only, as those of JetBrains are.
 */
public class DeclaredNulls {

    /**
     * May be null, said of the field.
     */
    @SeenNullable
    public String note;

    /**
     * May be null, said of the constant.
     */
    @SeenNullable
    public static final String NONE = null;

    /**
     * Holds a value.
     */
    public String plain = "plain";

    /**
     * @return what may be null, said of the method
     */
    @SeenNullable
    public String find() {
        return null;
    }

    /**
     * @return what may be null, said in the class file alone
     */
    @Nullable
    public String hidden() {
        return null;
    }

    /**
     * @param value What may be null, said of the parameter
     * @param other What may not be null
     */
    public void take(@SeenNullable String value, String other) {
    }

    /**
     * An annotation of the declaration, of the class file alone.
     */
    @Retention(RetentionPolicy.CLASS)
    @Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD})
    public @interface Nullable {
    }

    /**
     * An annotation of the declaration that the run time sees, named as one that says what may be null.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD})
    public @interface SeenNullable {
    }
}
