//tag::imports[]
import { AliasFor, Requires } from "java:io.micronaut.context.annotation";
import { AnnotationMetadata } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { Inherited } from "java:java.lang.annotation";
import { annotation } from "micronaut";
//end::imports[]

//tag::class[]
@Inherited // <1>
@Requires({ property: "datasource.url" }) // <2>
@Named // <3>
@Singleton // <4>
class SqlRepositoryMembers {
    @AliasFor({ annotation: Named, member: AnnotationMetadata.VALUE_MEMBER }) // <5>
    value?: string = "";
}
export const SqlRepository = annotation(SqlRepositoryMembers);
//end::class[]
