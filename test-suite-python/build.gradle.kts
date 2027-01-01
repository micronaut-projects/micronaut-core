import io.micronaut.build.python.PythonCompile

plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-python")
}

dependencies {
    implementation(projects.micronautCoreProcessor)
    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextPython)
    testImplementation(projects.micronautContextPythonNetty)
    testImplementation(projects.micronautInjectPython)
    testImplementation(projects.micronautInjectPythonTest)
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(projects.micronautHttpClient)
    testImplementation(projects.micronautHttpClientCore)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(projects.micronautRuntime)
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }
    testImplementation(projects.micronautInject)
    testImplementation(projects.micronautManagement)
    testImplementation(libs.micronaut.session) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(platform(libs.test.boms.micronaut.data))
    testImplementation(platform(libs.test.boms.micronaut.sql))
    testImplementation("io.micronaut.data:micronaut-data-processor") {
        exclude(group = "io.micronaut")
    }
    testImplementation("io.micronaut.data:micronaut-data-jdbc") {
        exclude(group = "io.micronaut")
    }
    testImplementation("io.micronaut.data:micronaut-data-model") {
        exclude(group = "io.micronaut")
    }
    testImplementation("io.micronaut.sql:micronaut-jdbc-hikari")
    testImplementation("io.micronaut.sql:micronaut-hibernate-jpa")
    testImplementation("io.micronaut.data:micronaut-data-hibernate-jpa") {
        exclude(group = "io.micronaut")
    }
    testImplementation("com.h2database:h2")
    testImplementation("jakarta.data:jakarta.data-api:1.1.0-M4")
    testImplementation(libs.managed.jackson.dataformat.yaml)
    testImplementation(libs.managed.snakeyaml)
    testRuntimeOnly(libs.apiguardian)
}

tasks.withType<Test>().configureEach {
    systemProperty("micronaut.python.pool.enabled", "false")
    // Hibernate JPA is on the test classpath for the hibernate examples, which enable it with @Property;
    // the other examples defining a DataSource must not get a SessionFactory.
    systemProperty("jpa.enabled", "false")
    // Module tests use the default client; JIT warm-up under the parallel full-suite run exceeded the 10s default once.
    systemProperty("micronaut.http.client.read-timeout", "30s")
    // The asyncio context-isolation test compares IDs across pooled contexts.
    systemProperty("micronaut.python.context-id.enabled", "true")
}

tasks.named<PythonCompile>("compileTestPython") {
    dependsOn(tasks.named("classes"))
    classpath.from(sourceSets.main.get().output)
    // Hibernate reads @Entity, @Id, ... reflectively from the generated Java classes of the JPA examples:
    // the compiler copies runtime annotations only onto the generated classes this property names
    // (the compiler reads it from the -A option or, as here, from a system property of its JVM;
    // micronaut-build 8.1.2 adds compilerArgs for the -A form).
    systemProperties.put("micronaut.introspection.allow-reflection", "micronaut.docs.hibernate.*")
}
