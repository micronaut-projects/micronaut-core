plugins {
    id("java")
    id("org.graalvm.buildtools.native")
}

description = "Test suite for definitions with added enum values"

// A type the tests compile against and that is absent when they run, as with an optional dependency
val absent by sourceSets.creating

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // the bean of the absent type is no test, and test discovery would fail to read its constructor
    exclude("example/micronaut/absent/OptionalDependencyUser.class")
}

dependencies {
    testAnnotationProcessor(projects.micronautGraal)
    testAnnotationProcessor(projects.testSuiteAnnotationRemapperVisitor)
    testAnnotationProcessor(projects.micronautInjectJava)
    testAnnotationProcessor(projects.micronautGraal)
    testCompileOnly(absent.output)
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(projects.micronautHttpClient)
    testImplementation(libs.logback.classic)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

graalvmNative {
    toolchainDetection = false
    metadataRepository {
        enabled = true
    }
    binaries {
        configureEach {
            if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_21)) {
                buildArgs.add("--initialize-at-build-time=org.junit.platform.commons.logging.LoggerFactory\$DelegatingLogger")
                buildArgs.add("--initialize-at-build-time=org.junit.platform.suite.engine.IsSuiteClass")
                buildArgs.add("--initialize-at-build-time=org.junit.platform.suite.engine.IsPotentialTestContainer")
                buildArgs.add("-H:+SharedArenaSupport")
            }
            resources.autodetect()
        }
    }
}
