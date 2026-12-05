import { Format } from "java:io.micronaut.core.convert.format";
import { Controller, CookieValue, Get, Header } from "java:io.micronaut.http.annotation";

@Controller("/binding")
export class BindingController {
    // tag::cookie1[]
    @Get("/cookieName")
    cookieName(@CookieValue("myCookie") myCookie: string): string {
        // ...
    // end::cookie1[]
        return myCookie;
    // tag::cookie1[]
    }
    // end::cookie1[]

    // tag::cookie2[]
    @Get("/cookieInferred")
    cookieInferred(@CookieValue myCookie: string): string {
        // ...
    // end::cookie2[]
        return myCookie;
    // tag::cookie2[]
    }
    // end::cookie2[]

    // tag::cookieMultiple[]
    @Get("/cookieMultiple")
    cookieMultiple(@CookieValue("myCookieA") myCookieA: string,
                   @CookieValue("myCookieB") myCookieB: string): string[] {
        // ...
        // end::cookieMultiple[]
        return [myCookieA, myCookieB];
        // tag::cookieMultiple[]
    }
    // end::cookieMultiple[]

    // tag::header1[]
    @Get("/headerName")
    headerName(@Header("Content-Type") contentType: string): string {
        // ...
        // end::header1[]
        return contentType;
        // tag::header1[]
    }
    // end::header1[]

    // tag::header2[]
    @Get("/headerInferred")
    headerInferred(@Header contentType: string): string {
        // ...
        // end::header2[]
        return contentType;
        // tag::header2[]
    }
    // end::header2[]

    // tag::header3[]
    @Get("/headerNullable")
    headerNullable(@Header contentType: string | null): string | null {
        // ...
        // end::header3[]
        return contentType;
        // tag::header3[]
    }
    // end::header3[]

    // tag::format1[]
    @Get("/date")
    date(@Header date: Date): string {
        // ...
        // end::format1[]
        return date.toISOString();
        // tag::format1[]
    }
    // end::format1[]

    // tag::format2[]
    @Get("/dateFormat")
    dateFormat(@Format("dd/MM/yyyy hh:mm:ss a z") @Header date: Date): string {
        // ...
        // end::format2[]
        return date.toISOString();
        // tag::format2[]
    }
    // end::format2[]
}
