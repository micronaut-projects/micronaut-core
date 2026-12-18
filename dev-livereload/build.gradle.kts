plugins {
    id("io.micronaut.build.internal.convention-library")
}

dependencies {
    api(projects.micronautDev)
    api(libs.managed.netty.codec.http)

    // an application launched in development mode, compiled by the embedded javac, serves the pages the script goes into
    testImplementation(projects.micronautInjectJava)
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(libs.logback.classic)
}

micronautBuild {
    binaryCompatibility {
        // released first in 5.3.0, which is not released yet: on the 5.4.0 line there is no version to compare
        // with. Back to enabledAfter("5.3.0") once 5.3.0 is released.
        enabledAfter("5.4.0")
    }
}
