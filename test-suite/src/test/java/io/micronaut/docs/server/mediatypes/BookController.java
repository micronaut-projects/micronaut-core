/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.docs.server.mediatypes;

//tag::imports[]
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
//end::imports[]

@Requires(property = "spec.name", value = "CustomMediaTypeTest")
//tag::clazz[]
@Controller("/books")
public class BookController {

    @Post
    @Consumes(MediaType.APPLICATION_YAML) // <1>
    @Produces(MediaType.APPLICATION_YAML) // <2>
    public Book save(@Body Book book) {
        return book;
    }
}
//end::clazz[]
