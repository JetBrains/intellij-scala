lazy val root = project.in(file("."))
  .enablePlugins(BuildInfoPlugin)
  .settings(
    name := "duplicated-generated-source-roots",
    scalaVersion := "3.7.1",
    buildInfoKeys := Seq[BuildInfoKey](name, version, scalaVersion, sbtVersion),
    buildInfoPackage := "org.example",
    buildInfoOptions += BuildInfoOption.ConstantValue
  )
