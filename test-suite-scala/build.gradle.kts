import org.gradle.api.tasks.scala.ScalaCompile

plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("scala")
}

micronautBuild {
    core {
        usesMicronautTestJunit()
    }
}

dependencies {
    // A self-contained jar: it bundles the Micronaut classes it runs in the Scala compiler.
    scalaCompilerPlugins(libs.micronaut.scala.inject)

    // the expression context registrar of the main source set, which the compiler plugin loads for the tests
    compileOnly(projects.micronautCoreProcessor)

    testImplementation(libs.scala3.library)
    testImplementation(libs.micronaut.scala.runtime) {
        exclude(group = "io.micronaut")
    }

    testImplementation(projects.micronautContext)
    testImplementation(projects.micronautContextPropagation)
    // the reload harness of the development mode guide
    testImplementation(projects.micronautDevTck)
    testImplementation(projects.micronautInjectJava)
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(projects.micronautHttpClient)
    testImplementation(projects.micronautRuntime)
    testImplementation(projects.micronautInject)
    testImplementation(projects.micronautManagement)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(libs.managed.reactor)
    testImplementation(libs.managed.groovy.templates)
    testImplementation(libs.logbook.netty)
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }
}

// The compiler plugin 1.0.0-M3 overflows the stack on an annotation whose meta-annotation names the annotation
// itself, as @Endpoint and @ServerWebSocket do with @Indexed, and it bundles Micronaut Core 5.2, which cannot run
// the visitor of @TypeHierarchyImport (micronaut-scala#61).
sourceSets.test {
    scala.exclude(
        "io/micronaut/docs/server/endpoint/**",
        "io/micronaut/docs/http/server/netty/websocket/**",
        "io/micronaut/docs/ioc/hierarchy/**"
    )
}

val javaTarget = 25

tasks.withType<ScalaCompile>().configureEach {
    sourceCompatibility = javaTarget.toString()
    targetCompatibility = javaTarget.toString()
    scalaCompileOptions.additionalParameters.addAll(
        listOf(
            "-release:$javaTarget",
            // the compiler plugin uses javax.lang.model
            "-J--add-modules=java.compiler"
        )
    )
    scalaCompileOptions.forkOptions.memoryMaximumSize = "2g"
    scalaCompileOptions.forkOptions.jvmArgs =
        (scalaCompileOptions.forkOptions.jvmArgs ?: emptyList()) + "--add-modules=java.compiler"
}
