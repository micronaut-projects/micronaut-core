import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("io.micronaut.build.internal.convention-library")
    id("io.micronaut.build.internal.kotlin-base")
    alias(libs.plugins.managed.kotlin.jvm)
    alias(libs.plugins.managed.ksp)
}

micronautBuild {
    core {
        usesMicronautTest()
        usesMicronautTestKotest()
    }
}

dependencies {
    api(projects.micronautCoreProcessor)

    // We use ASM API for some type conversions
    implementation(mnSourcegen.asm)

    implementation(libs.managed.ksp.api)

    kspTest(project)
    kspTest(platform(libs.test.boms.micronaut.validation))
    kspTest(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    testImplementation(projects.micronautInjectTestUtils)
    testImplementation(libs.managed.kotlin.compiler.embeddable)
    testImplementation(projects.micronautContext)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(projects.micronautInjectKotlinTest)
    testImplementation(projects.micronautHttpValidation)
    testImplementation(projects.micronautReflection)
    testImplementation(projects.micronautRouter)
    testImplementation(projects.micronautHttpServer)
    testImplementation(libs.managed.kotlin.stdlib)
    testImplementation(projects.micronautHttpClient)
    testImplementation(libs.managed.jackson.annotations)
    testImplementation(libs.managed.reactor)
    testImplementation(libs.hibernate)
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.javax.persistence)
    testImplementation(projects.micronautRuntime)
    testImplementation(libs.neo4j.bolt)
    testImplementation(libs.managed.kotlinx.coroutines.core)
    testImplementation(libs.managed.kotlinx.coroutines.jdk8)
    testImplementation(libs.managed.kotlinx.coroutines.rx2)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.kotlin.kotest.junit5)
}


configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(libs.versions.managed.kotlin.asProvider().get())
        } else if (requested.group == "com.google.devtools.ksp") {
            useVersion(libs.versions.managed.ksp.get())
        }
    }
}

tasks {
    withType<KotlinCompile>().configureEach {
        compilerOptions {
            freeCompilerArgs = listOf("-Xjvm-default=all")
        }
    }
    compileTestGroovy {
        classpath += files(compileTestKotlin)
    }
    test {
        classpath += files(compileTestKotlin)
//    testLogging {
//        showStandardStreams = true
//    }
        maxHeapSize = "3G"
        maxParallelForks = 4
        // The annotation processing tests run short compilations: C2 costs more CPU than it saves.
        // A C1-only JVM defaults to a 48 MB code cache, which the forks kept for the whole run outgrow,
        // so give it the size of the default tiered code cache
        jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=240m")
    }
}
