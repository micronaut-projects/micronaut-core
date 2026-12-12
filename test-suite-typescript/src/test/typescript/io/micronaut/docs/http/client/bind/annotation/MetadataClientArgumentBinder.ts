//tag::clazz[]
import { ArgumentConversionContext } from "java:io.micronaut.core.convert";
import { NameUtils } from "java:io.micronaut.core.naming";
import { StringUtils } from "java:io.micronaut.core.util";
import { MutableHttpRequest } from "java:io.micronaut.http";
import { AnnotatedClientArgumentRequestBinder, ClientRequestUriContext } from "java:io.micronaut.http.client.bind";
import { Singleton } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import type { JavaClass } from "micronaut";
import { Metadata } from "./Metadata";

@Singleton
export class MetadataClientArgumentBinder implements AnnotatedClientArgumentRequestBinder<typeof Metadata> {

    getAnnotationType(): JavaClass<typeof Metadata> {
        return Metadata;
    }

    bind(context: ArgumentConversionContext<any>,
         uriContext: ClientRequestUriContext,
         value: any,
         request: MutableHttpRequest<any>): void {
        if (value instanceof JavaMap) {
            for (const entry of value.entrySet()) {
                const key = NameUtils.hyphenate(StringUtils.capitalize(entry.getKey().toString()), false);
                request.header("X-Metadata-" + key, entry.getValue().toString());
            }
        }
    }
}
//end::clazz[]
