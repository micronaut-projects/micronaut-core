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
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.body.MessageBodyHandler;
import io.micronaut.http.codec.CodecException;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions.FlowStyle;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
//end::imports[]

@Requires(property = "spec.name", value = "CustomMediaTypeTest")
//tag::clazz[]
@Singleton
@Consumes(MediaType.APPLICATION_YAML) // <1>
@Produces(MediaType.APPLICATION_YAML) // <2>
public class YamlMessageHandler<T> implements MessageBodyHandler<T> { // <3>

    private final JsonMapper jsonMapper;

    YamlMessageHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public @Nullable T read(Argument<T> type,
                            @Nullable MediaType mediaType,
                            Headers httpHeaders,
                            InputStream inputStream) throws CodecException {
        try {
            Object tree = new Yaml(new SafeConstructor(new LoaderOptions())).load(inputStream); // <4>
            return jsonMapper.readValue(jsonMapper.writeValueAsBytes(tree), type);
        } catch (IOException | YAMLException e) {
            throw new CodecException("Error reading YAML: " + e.getMessage(), e); // <5>
        }
    }

    @Override
    public void writeTo(Argument<T> type,
                        MediaType mediaType,
                        T object,
                        MutableHeaders outgoingHeaders,
                        OutputStream outputStream) throws CodecException {
        outgoingHeaders.setIfMissing(HttpHeaders.CONTENT_TYPE, mediaType); // <6>
        try {
            String json = new String(jsonMapper.writeValueAsBytes(type, object), StandardCharsets.UTF_8);
            Object tree = new Yaml(new SafeConstructor(new LoaderOptions())).load(json); // <7>
            outputStream.write(new Yaml().dumpAs(tree, null, FlowStyle.BLOCK).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | YAMLException e) {
            throw new CodecException("Error writing YAML: " + e.getMessage(), e);
        }
    }
}
//end::clazz[]
