plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    // What the build-time support of a guest language shares with the others: it works on Micronaut's elements and
    // builds Sourcegen models, and knows nothing of any one language
    api(projects.micronautCoreProcessor)
    api(mnSourcegen.micronaut.sourcegen.generator)
}

noReflection {
    // The visitors of a build are found and asked what they visit as the Java processor does it. None of it runs
    // in an application.
    allowIn("io.micronaut.polyglot.processing.GuestTypeElementVisitors", "ANNOTATIONS", "GENERIC_SIGNATURES", "SERVICE_LOADING")
}
