plugins {
    id("io.micronaut.build.internal.convention-library")
    id("io.micronaut.build.internal.convention-typescript")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    annotationProcessor(projects.micronautInjectJava)

    // the run time the tests run in, and the application context that gives a test its beans
    api(projects.micronautContextTypescript)
    // a run is handed to JUnit as dynamic tests
    api(libs.junit.jupiter.api)
    // its interceptors wrap the tests where the application has it, as it does with the class the build writes for a file
    compileOnly(libs.micronaut.test.core) {
        exclude(group = "io.micronaut")
    }
}
