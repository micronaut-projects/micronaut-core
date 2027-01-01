import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Get, Post } from "java:io.micronaut.http.annotation";
// tag::schema[]
import { Checked } from "micronaut";
import { Schema, Stream } from "effect";

const OrderFields = Schema.Struct({
    title: Schema.NonEmptyString,
    seats: Schema.Int.check(Schema.isBetween({ minimum: 1, maximum: 9 })),
});
export type Order = typeof OrderFields.Type;
export const Order = Schema.toStandardSchemaV1(OrderFields); // <1>

@Controller("/orders")
export class OrderController {

    @Post("/")
    place(@Body @Checked(Order) order: Order): string { // <2>
        return `${order.seats} x ${order.title}`;
    }
    // end::schema[]

    // tag::stream[]
    @Get({ value: "/countdown", produces: [MediaType.TEXT_PLAIN] })
    countdown(): AsyncIterable<string> {
        return Stream.toAsyncIterable(Stream.fromIterable([3, 2, 1]).pipe( // <1>
            Stream.map((left) => `${left}\n`),
        ));
    }
    // end::stream[]
// tag::schema[]
}
// end::schema[]
