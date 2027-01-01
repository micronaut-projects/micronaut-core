//tag::class[]
import { BeanProvider } from "java:io.micronaut.context";
import { Requires } from "java:io.micronaut.context.annotation";
import { Environment } from "java:io.micronaut.context.env";
import { HttpRequest, MutableHttpRequest } from "java:io.micronaut.http";
import { ClientFilter, RequestFilter } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";

@Requires({ env: Environment.GOOGLE_COMPUTE })
@ClientFilter("/google-auth/api/**")
export class GoogleAuthFilter {

    constructor(private readonly authClientProvider: BeanProvider<HttpClient>) { // <1>
    }

    @RequestFilter
    async filter(request: MutableHttpRequest<any>): Promise<void> {
        const token = await this.authClientProvider.get().retrieve(HttpRequest.GET(this.encodeURI(request)) // <2>
            .header("Metadata-Flavor", "Google"));
        request.bearerAuth(token!);
    }

    private encodeURI(request: MutableHttpRequest<any>): string {
        const fullURI = request.getUri();
        const receivingURI = `${fullURI.getScheme()}://${fullURI.getHost()}`;
        return "http://metadata/computeMetadata/v1/instance/service-accounts/default/identity?audience="
            + encodeURIComponent(receivingURI);
    }
}
//end::class[]
