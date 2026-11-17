// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
// end::imports[]

// tag::class[]
@Introspected
export class Book {
    @Introspected.Property("book_title")
    title: string | null = null;

    @Introspected.Property("author_name")
    readonly author: string = "Ursula Le Guin";
}
// end::class[]
