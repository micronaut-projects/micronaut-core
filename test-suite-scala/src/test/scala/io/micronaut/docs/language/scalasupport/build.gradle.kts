// tag::gradle[]
plugins {
    scala
}

val scalaVersion = "3.9.0"
val micronautVersion = "5.3.0"
val micronautScalaVersion = "1.0.0-M3"

dependencies {
    implementation("org.scala-lang:scala3-library_3:$scalaVersion")
    implementation("io.micronaut:micronaut-runtime:$micronautVersion")
    scalaCompilerPlugins("io.micronaut.scala:micronaut-inject-scala_$scalaVersion:$micronautScalaVersion")
    runtimeOnly("io.micronaut.scala:micronaut-runtime-scala:$micronautScalaVersion")
}

tasks.withType<ScalaCompile>().configureEach {
    scalaCompileOptions.additionalParameters.add("-release:25")
    scalaCompileOptions.forkOptions.jvmArgs = listOf("--add-modules=java.compiler")
}
// end::gradle[]
