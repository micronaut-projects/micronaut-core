//tag::clazz[]
import { ArgumentConversionContext } from "java:io.micronaut.core.convert";
import { Argument } from "java:io.micronaut.core.type";
import { MutableHttpRequest } from "java:io.micronaut.http";
import { ClientRequestUriContext, TypedClientArgumentRequestBinder } from "java:io.micronaut.http.client.bind";
import { Singleton } from "java:jakarta.inject";
import { Metadata } from "./Metadata";

@Singleton
export class MetadataClientArgumentBinder implements TypedClientArgumentRequestBinder.Required<Metadata> {

    argumentType(): Argument<Metadata> {
        return Argument.of(Metadata);
    }

    bind(context: ArgumentConversionContext<Metadata>,
         uriContext: ClientRequestUriContext,
         value: Metadata,
         request: MutableHttpRequest<any>): void {
        request.header("X-Metadata-Version", value.version.toString());
        request.header("X-Metadata-Deployment-Id", value.deploymentId.toString());
    }
}
//end::clazz[]
