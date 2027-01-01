plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

val graalVersion = libs.versions.managed.graal.get()

dependencies {
    // What the run-time support of a guest language shares with the others. It knows the polyglot API and no language.
    api(projects.micronautCore)
    api("org.graalvm.polyglot:polyglot:$graalVersion")
}
