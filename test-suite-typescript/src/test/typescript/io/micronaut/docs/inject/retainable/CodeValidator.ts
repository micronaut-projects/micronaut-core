//tag::imports[]
import { Singleton } from "java:jakarta.inject";
import { MaxLength } from "./MaxLength";
import { MinLength } from "./MinLength";
//end::imports[]

//tag::class[]
@MinLength(3)
@MaxLength(9)
@Singleton
export class CodeValidator {
}
//end::class[]
