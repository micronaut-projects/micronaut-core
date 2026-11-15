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
package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.json.JsonMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An interface that is data has the annotations a call puts on its properties: here the name of one in JSON.
 */
@MicronautTest
class AnnotatedShapeTest {

    @Test
    void aPropertyOfAShapeIsWrittenByTheNameItsAnnotationGivesIt(ApplicationContext context, JsonMapper mapper) throws Exception {
        // the bean is compiled from TypeScript, so it is named and not referenced
        Object members = context.getBean(Class.forName("docs.Members"));
        Object member = members.getClass().getMethod("find", String.class).invoke(members, "Sam");

        String json = mapper.writeValueAsString(member);
        assertTrue(json.contains("\"display_name\":\"Sam\""), json);
        assertTrue(json.contains("\"since\":2020"), json);
        assertFalse(json.contains("displayName"), json);
    }
}
