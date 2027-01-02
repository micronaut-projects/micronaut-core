plugins {
    id("io.micronaut.build.internal.convention-library")
}

dependencies {
    compileOnly(projects.micronautInjectKotlin)
    api(libs.managed.groovy)
    api(libs.spock) {
        exclude(module = "groovy-all")
    }
    api(libs.zacsweers.kct.ksp)
    // the version of KSP that Micronaut is built with, which all of its artifacts have to share. The library above brings
    // one of its own, and the BOM manages only the first two
    api(libs.managed.ksp.api)
    runtimeOnly(libs.managed.ksp)
    runtimeOnly(libs.ksp.commonDeps)
    runtimeOnly(libs.ksp.aaEmbeddable)
}
