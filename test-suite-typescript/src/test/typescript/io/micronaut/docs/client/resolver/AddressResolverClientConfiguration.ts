export class AddressResolverClientConfiguration {

    // tag::properties[]
    static serviceConfiguration(): Map<string, any> {
        return new Map<string, any>([
            ["micronaut.http.services.foo.urls[0]", "https://api.example.com"], // <1>
            ["micronaut.http.services.foo.address-resolver-group-name", "custom"] // <2>
        ]);
    }
    // end::properties[]
}
