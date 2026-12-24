// tag::sbt[]
ThisBuild / scalaVersion := "3.9.0"

lazy val micronautVersion = "5.3.0"
lazy val micronautScalaVersion = "1.0.0-M4"

libraryDependencies ++= Seq(
  "io.micronaut" % "micronaut-runtime" % micronautVersion,
  "io.micronaut.scala" % "micronaut-runtime-scala" % micronautScalaVersion % Runtime
)

addCompilerPlugin(
  "io.micronaut.scala" % "micronaut-inject-scala" % micronautScalaVersion cross CrossVersion.full
)

scalacOptions ++= Seq("-release:25", "-J--add-modules=java.compiler")
// end::sbt[]
