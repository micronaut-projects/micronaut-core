plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    // the run time the tests run in, and the application context that gives a test its beans
    api(projects.micronautContextTypescript)
    // a run is handed to JUnit as dynamic tests
    api(libs.junit.jupiter.api)
}
