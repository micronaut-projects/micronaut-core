plugins {
    id("io.micronaut.build.internal.convention-library")
}

dependencies {
    api(projects.micronautDev)

    // the harness compiles the fixture with the Micronaut annotation processor on the test classpath
    testImplementation(projects.micronautInjectJava)
    testAnnotationProcessor(projects.micronautInjectJava)
}

micronautBuild {
    binaryCompatibility {
        // released first in 5.3.0, which is not released yet: on the 5.4.0 line there is no version to compare
        // with. Back to enabledAfter("5.3.0") once 5.3.0 is released.
        enabledAfter("5.4.0")
    }
}
