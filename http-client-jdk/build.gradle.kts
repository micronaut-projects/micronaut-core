@file:Suppress("UnstableApiUsage") // the JVM test suites are incubating

plugins {
    id("io.micronaut.build.internal.convention-core-library")
}

micronautBuild {
    core {
        usesMicronautTestSpock()
    }
}

dependencies {
    annotationProcessor(projects.micronautInjectJava)
    api(projects.micronautHttpClientCore)
    compileOnly(projects.micronautHttpClient)
    implementation(libs.managed.reactor)
    testImplementation(projects.micronautJacksonDatabind)
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(libs.bcpkix)
    testImplementation(libs.testcontainers.spock)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    // systemProperty("jdk.httpclient.HttpClient.log", "all") // Uncomment to enable logging
}

// the tests of the client without Netty: the default test classpath has the Netty server
testing {
    suites {
        register<JvmTestSuite>("testWithoutJson") {
            useJUnitJupiter(libs.versions.junit5)
            dependencies {
                implementation(project())
                implementation(projects.micronautHttpClient)
            }
        }
        register<JvmTestSuite>("testWithNetty") {
            useJUnitJupiter(libs.versions.junit5)
            dependencies {
                implementation(project())
                implementation(projects.micronautHttpClient)
                implementation(projects.micronautJacksonDatabind)
            }
        }
        // its own JVM: the JVM-wide TLS settings it sets would change what the other tests see
        register<JvmTestSuite>("testIsolatedTls") {
            useJUnitJupiter(libs.versions.junit5)
            dependencies {
                implementation(project())
                implementation(projects.micronautHttpClient)
                implementation(libs.bcpkix)
            }
            targets.all {
                testTask.configure {
                    // read once, when the JDK client classes load
                    systemProperty("jdk.internal.httpclient.disableHostnameVerification", "true")
                    // the test sets the javax.net.ssl stores before the JVM makes its first TLS context
                    forkEvery = 1
                }
            }
        }
        register<JvmTestSuite>("testWithoutNetty") {
            useJUnitJupiter(libs.versions.junit5)
            dependencies {
                implementation(project())
                implementation(projects.micronautJacksonDatabind)
                implementation(libs.managed.reactor)
            }
        }
    }
}

tasks.named("test") {
    dependsOn(
        testing.suites.named("testWithoutJson"),
        testing.suites.named("testWithoutNetty"),
        testing.suites.named("testWithNetty"),
        testing.suites.named("testIsolatedTls")
    )
}
