//tag::imports[]
import { Named } from "java:jakarta.inject";
//end::imports[]
import { BaseSqlRepository } from "./BaseSqlRepository";

//tag::class[]
@Named("bookRepository")
export class BookRepository extends BaseSqlRepository {
}
//end::class[]
