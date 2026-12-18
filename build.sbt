import Common.*
import CompilationCache.{compilationCacheSettings, farmHashCache}
import Dependencies.provided
import DynamicDependenciesFetcher.*
import LocalRepoPackager.{localRepoDependencies, localRepoUpdate, relativeJarPath, sbtDep}
import com.github.sbt.junit.jupiter.sbt.Import.JupiterKeys
import org.jetbrains.sbt.kotlin.Keys.kotlincOptions
import org.jetbrains.sbtidea.Keys.*
import org.jetbrains.sbtidea.{JbrKind, PluginJars}

import java.nio.file.Path
import scala.concurrent.duration.{Duration, FiniteDuration}

// Global build settings

(ThisBuild / intellijPluginName) := "Scala"

(ThisBuild / intellijBuild) := Versions.intellijVersion

(ThisBuild / intellijPlatform) := (Global / intellijPlatform).??(IntelliJPlatform.Idea).value

(ThisBuild / autoRemoveOldCachedIntelliJSDK) := true
(ThisBuild / autoRemoveOldCachedDownloads) := true

// JCEF is decoupled from JBR (IJPL-203516): `jbr_jcef` archives are no longer published for new runtime builds
(ThisBuild / jbrInfo) := AutoJbr(explicitKind = Some(JbrKind.JBR_VANILLA))

// Set at build level so that every project gets it, including the ones defined with a bare
// `project.in(...)` which don't go through the `newProject`/`newPlainScalaProject` helpers.
// `CompilationCache` derives the compilation cache artifact coordinates from it, so a project which
// falls back to sbt's default (the project id) would publish outside the `JetBrains` namespace.
// The ultimate build loads this file as well, so this is the only definition needed.
ThisBuild / organization := JetBrains

ThisBuild / resolvers := {
//  not exactly sure why "releases" and "staging" would ever need to be enabled
//  Resolver.sonatypeOssRepos("releases") ++
//  Resolver.sonatypeOssRepos("staging") ++
//  enable if you need to resolve SNAPSHOT versions of open source libraries
//  Resolver.sonatypeOssRepos("snapshots") ++
//  enable if you need to resolve Scala 2.12, 2.13 RC versions
//  Seq(
//    "scala-integration" at "https://scala-ci.typesafe.com/artifactory/scala-integration/"
//  ) ++
  Seq(
    "JetBrains Maven Central" at "https://cache-redirector.jetbrains.com/maven-central"
  )
}

ThisBuild / libraryDependencySchemes += "org.scala-lang.modules" %% "scala-xml" % VersionScheme.Always

ThisBuild / scalaVersion := Versions.scala3Version
ThisBuild / scalacOptions := globalScala3ScalacOptions
ThisBuild / javacOptions := globalJavacOptions

Global / intellijAttachSources := true

// Reuse the JVM for repeated test runs without keeping agent-started servers idle for sbt's seven-day default.
// Opt in per server JVM, e.g. sbt --client -Dscala.sbt.idleTimeout=30m; absent property preserves the existing setting.
// A command-line property avoids saving this session preference in .jvmopts or global configuration.
// Later clients cannot change an existing server's startup properties; preserve user-managed server configuration.
// Ultimate also loads this file, so one setting covers both builds.
Global / serverIdleTimeout ~= { default =>
  sys.props.get("scala.sbt.idleTimeout").fold(default) { value =>
    scala.util.Try(Duration(value)).toOption match {
      case Some(timeout: FiniteDuration) if timeout > Duration.Zero => Some(timeout)
      case _ => sys.error(s"Invalid scala.sbt.idleTimeout '$value': expected a positive finite duration, e.g. 30m")
    }
  }
}

// One shared farm hash cache per sbt session, required by `compilationCacheSettings` (see CompilationCache).
// The ultimate build loads this file as well, so this is the only definition needed.
Global / farmHashCache := new java.util.concurrent.ConcurrentHashMap()

// Warn about old JDK used early, before compilation fails
Global / onLoad := {
  val prev = (Global / onLoad).value
  state => {
    // Keep the documented build JDK in docs/building.md aligned with this requirement.
    JdkVersionCheck.warnIfNotRequiredJdk(state.log, minJdkVersion = "25")
    prev(state)
  }
}

// Muted lint warnings for keys used by the IDE, but not by sbt (coming from sbt-ide-settings)
Global / excludeLintKeys ++= Set(idePackagePrefix, ideSkipProject, ideExcludedDirectories, ideaConfigOptions, intellijPlugins)

ThisBuild / cleanAll := Common.cleanAllTask.value

// Verifies the IntelliJ SDK subset classpaths (IntellijSdkSubsetInfo.All) used to compile
// modules that run outside the IDE contain only bytecode runnable on older Java versions (SCL-25518).
ThisBuild / verifyJpsSdkSubsetBytecode := Common.verifyJpsSdkSubsetBytecodeTask.value

// Disable Jupiter auto-registration of launcher and test execution listeners to suppress
// log spam during test discovery (see SCL-25184)
ThisBuild / JupiterKeys.jupiterLauncherSessionListenerAutoRegistrationEnabled := false
ThisBuild / JupiterKeys.jupiterLauncherDiscoveryListenerAutoRegistrationEnabled := false
ThisBuild / JupiterKeys.jupiterTestExecutionListenerAutoRegistrationEnabled := false
ThisBuild / JupiterKeys.jupiterPostDiscoveryFilterAutoRegistrationEnabled := false

ThisBuild / JupiterKeys.jupiterTestEngineAutoRegistrationEnabled := false
ThisBuild / JupiterKeys.jupiterTestEngines := Seq("org.junit.jupiter.engine.JupiterTestEngine")

val definedTestsScopeFilter: ScopeFilter =
  ScopeFilter(inDependencies(scalaCommunity, includeRoot = false), inConfigurations(Test))

// Main projects
lazy val scalaCommunity: sbt.Project =
  newProject("scalaCommunity", file("."))
    .dependsOn(
      communityMetaTestsStandalone % "test->test",
      bsp % "test->test;compile->compile",
      bspJUnit % "test->test;compile->compile",
      bspTerminal % "test->test;compile->compile",
      bspCompat,
      codeInsight % "test->test;compile->compile",
      conversion % "test->test;compile->compile",
      uast % "test->test;compile->compile",
      worksheet % "test->test;compile->compile",
      scalaApi % "test->test;compile->compile",
      settingsShared % "test->test;compile->compile",
      scalaPsiApi % "test->test;compile->compile",
      scalaPsiImpl % "test->test;compile->compile",
      formattingShared % "test->test;compile->compile",
      formattingBackend % "test->test;compile->compile",
      dependencyManager % "test->test;compile->compile",
      editorShared % "test->test;compile->compile",
      scalaFrontend % "test->test;compile->compile",
      scalaImpl % "test->test;compile->compile",
      scalaMetaImpl % "test->test;compile->compile",
      structureView % "test->test;compile->compile",
      sbtImpl % "test->test;compile->compile",
      sbtProjectStructureTests % "test->test",
      sbtProjectHighlightingTests % "test->test",
      sbtShellRuntimeTests % "test->test",
      sbtShellBuildDelegationTests % "test->test",
      bspIntegrationTests % "test->test",
      compilerIntegration % "test->test;compile->compile",
      compilerHighlighting % "test->test;compile->compile",
      compilerTestUtils % "test->test",
      compilerIntegrationServerManagement % "test->test;compile->compile",
      scalaCompilerPluginTests % "test->test;compile->compile",
      debugger % "test->test;compile->compile",
      testingSupport % "test->test;compile->compile",
      testingSupportMunit % "test->test;compile->compile",
      testingSupportCompat,
      testingSupportMunitCompat,
      copyrightIntegration % "test->test;compile->compile",
      gradleIntegration % "test->test;compile->compile",
      i18nIntegration % "test->test;compile->compile",
      intelliLangIntegration % "test->test;compile->compile",
      languageInjectionTests % "test->teste some",
      markdownIntegration % "test->test;compile->compile",
      mavenIntegration % "test->test;compile->compile",
      propertiesIntegration % "test->test;compile->compile",
      textAnalysis % "test->test;compile->compile",
      kotlinUtils % "test->test;compile->compile",
      structuralSearch % "test->test;compile->compile",
      scalaLanguageUtils % "test->test;compile->compile",
      scalaLanguageUtilsRt % "test->test;compile->compile",
      pluginXml,
      scalaCli % "test->test;compile->compile",
      javaDecompilerIntegration % "test->test;compile->compile",
      scalastyleIntegration,
      intellijBazelIntegration,
    )
    .settings(MainProjectSettings)
    .settings(
      packageAdditionalProjects := Seq(
        jps,
        compilerJps,
        repackagedZinc,
        worksheetReplInterfaceImpls,
        compileServer,
        scalaCompilerPlugin_2_12,
        scalaCompilerPlugin_2_13,
        scalaCompilerPlugin_3_3,
        nailgunRunners,
        devKitIntegration,
        featuresTrainerIntegration,
        runtimeDependencies,
        semanticDecompiler,
      ),
      // all sub-project tests need to be run within main project's classpath
      Test / definedTests := definedTests.all(definedTestsScopeFilter).value.flatten,

      // We modify `forkOptions` instead of setting `javaHome` because this way we can guarantee
      // that the provided JDK will be used only for running the tests and not for compiling the test code.
      Test / forkOptions := forkOptionsWithJBR.value,
      // Exclude scala-xml_3, which is brought in by BSP (compiled with Scala 3), because it causes a conflict.
      excludeDependencies += "org.scala-lang.modules" % "scala-xml_3"
    )

lazy val pluginXml = newProject("pluginXml", file("pluginXml"))
  .settings(NoSourceDirectories)
  .settings(
    packageMethod := PackagingMethod.Standalone(),
    packageFileMappings += {
      val patchedVersionFile: File = Common.patchPluginXML(baseDirectory.value / "resources" / "META-INF" / "plugin.xml")
      streams.value.log.info(s"patched version in file: ${patchedVersionFile.getPath}")
      patchedVersionFile -> "lib/pluginXml.jar!/META-INF/plugin.xml"
    },
  )

lazy val scalaApi = newProject("scala-api", file("scala/scala-api"))
  .dependsOn(scalaLanguageUtilsRt)
  .settings(
    intellijPlugins += "com.intellij.xml".toPlugin,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.api", embedded = true),
  )

lazy val settingsShared = newProject("settings-shared", file("scala/settings/shared"))
  .dependsOn(
    scalaApi,
  )
  .settings(
    Compile / scalacOptions ++= Seq(
      "-no-indent",
      "-Wconf:msg=Non local returns are no longer supported:s",
    ),
    packageMethod := PackagingMethod.PluginModule("intellij.scala.settings.shared", embedded = true)
  )

lazy val scalaPsiApi = newProject("scala-psi-api", file("scala/scala-psi-api"))
  .dependsOn(scalaApi)
  .settings(
    packageMethod := PackagingMethod.PluginModule("intellij.scala.psi.api", embedded = true),
  )

lazy val scalaPsiImpl = newProject("scala-psi-impl", file("scala/scala-psi-impl"))
  .dependsOn(
    compilerShared,
    sbtCore,
    scalaLanguageUtils,
    scalaPsiApi,
    settingsShared,
    tastyReader % "test->test;compile->compile",
  )
  .settings(
    Compile / scalacOptions ++= Seq(
      "-no-indent",
      "-Wconf:msg=Non local returns are no longer supported:s",
    ),
    intellijPlugins += "com.intellij.xml".toPlugin,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.psi.impl", embedded = true),
  )

/**
 * The resolve-free native Scala formatter that should be available on client in remote development.
 * Scalafmt support is in [[formattingBackend]].
 */
lazy val formattingShared = newProject("formatting-shared", file("scala/formatting/shared"))
  .dependsOn(
    scalaPsiImpl,
  )
  .settings(
    Compile / scalacOptions ++= Seq(
      "-no-indent",
      "-Wconf:msg=Non local returns are no longer supported:s",
    ),
    packageMethod := PackagingMethod.PluginModule("intellij.scala.formatting.shared", embedded = true),
  )

/**
 * Backend-only formatting support: Scalafmt integration, code style settings migration.
 */
lazy val formattingBackend = newProject("formatting-backend", file("scala/formatting/backend"))
  .dependsOn(
    formattingShared,
    sbtApi,
    dependencyManager,
    scalafmtDynamicShim,
  )
  .settings(
    Compile / scalacOptions ++= Seq(
      "-no-indent",
      "-Wconf:msg=Non local returns are no longer supported:s",
    ),
    intellijPlugins ++= Seq(
      "com.intellij.platform.vcs".toPlugin, // VcsUtil in ScalafmtConfigUtils
      "com.intellij.xml".toPlugin,
    ),
    packageMethod := PackagingMethod.PluginModule("intellij.scala.formatting.backend"),
  )

/**
 * Resolves and downloads libraries (e.g. scalafmt, compiler bridges) with Ivy.
 */
// TODO: a better module structure/name?
lazy val dependencyManager = newProject("dependency-manager", file("scala/dependency-manager"))
  .dependsOn(
    sbtApi,
  )
  .settings(
    libraryDependencies += Dependencies.ivy2,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.dependencyManager"),
  )

/**
 * Resolve-free editor-related code that should be available on client in remote development.
 * E.g.: backspace handlers, matching braces, folding, etc.
 */
lazy val editorShared = newProject("editor-shared", file("scala/editor/shared"))
  .dependsOn(
    scalaPsiImpl,
    formattingShared,
  )
  .settings(
    Compile / scalacOptions ++= Seq(
      "-no-indent",
      "-Wconf:msg=Non local returns are no longer supported:s",
    ),
    intellijPlugins += "com.intellij.xml".toPlugin,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.editor.shared", embedded = true),
  )

lazy val scalaFrontend = newProject("scala-frontend", file("scala/scala-frontend"))
  .dependsOn(
    scalaApi,
    editorShared,
    testUtilsPlatform % "test->test",
  )
  .settings(
    packageMethod := PackagingMethod.PluginModule("intellij.scala.frontend"),
  )

lazy val workspaceEntities = newProjectWithKotlin("workspace-entities", file("sbt/sbt-impl/workspace-entities"))
  .settings(
    autoScalaLibrary := false,
    managedScalaInstance := false
  )

// Register separate module for generated sources to be able to mute ton of warnings in the generated Kotlin sources
lazy val workspaceEntitiesGen = newProjectWithKotlin("workspace-entities-gen", file("sbt/sbt-impl/workspace-entities/src/gen"))
  .dependsOn(workspaceEntities)
  .settings(
    // The root "gen" directory is used as the root for generated sources for this module
    Compile / managedSourceDirectories := Seq(baseDirectory.value),
    Compile / kotlincOptions += "-nowarn",
    autoScalaLibrary := false,
    managedScalaInstance := false
  )

lazy val sbtKotlinUtils = newProjectWithKotlin("sbt-kotlin-utils", file("sbt/sbt-kotlin-utils"))
  .settings(
    crossPaths := false,
    autoScalaLibrary := false,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.sbt.impl"),
  )

// NOTE: this module used to be a `newProjectWithKotlin`. However, it became broken after an update to 262.7966+.
//       Compilation failed with errors like `Unresolved reference 'facet'`, `Unresolved reference 'KotlinFacet'`.
//       Even with the workaround below, the unresolved packages and classes should still be on the classpath as a
//       part of `kotlin-plugin.jar`. It seems like there is a bug in `sbt-kotlin-plugin`. The errors simply look
//       like a misconfigured classpath. For now, we decided to convert the module to Scala, but if there will be
//       a need to use Kotlin in the module again, we should be aware of the issue and investigate it first.
lazy val sbtKotlinIjPluginInterop =
  newProject("sbt-kotlin-ij-plugin-interop", file("sbt/sbt-kotlin-ij-plugin-interop"))
    .dependsOn(sbtApi)
    .settings(
      intellijPlugins += "org.jetbrains.kotlin".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.sbt.kotlinInterop"),

      // Work around Kotlin compiler plugin auto-discovery during this module compilation.
      // Adding the Kotlin IDE plugin puts all bundled Kotlin jars on the compiler classpath,
      // so kotlinc also sees compiler-plugin jars like Parcelize and tries to initialize them.
      // Those plugins expect a different runtime classpath and can fail with missing IntelliJ SDK classes.
      // Keep only the jars needed to compile direct Kotlin facet/compiler-settings API usages.
      intellijPluginJars := intellijPluginJars.value.map {
        case PluginJars(descriptor, root, classpath) if root.getName == "Kotlin" =>
          val requiredJars = Set(
            "intellij.kotlin.base.facet.jar", // KTIJ-39613
            "intellij.libraries.kotlinc.kotlin.analysis.api.implementation.cli.options.jar",
            "intellij.kotlin.jps.util.runtime.jar",
            "kotlin-plugin.jar"
          )

          PluginJars(descriptor, root, classpath.filter(file => requiredJars(file.getName)))

        case pluginJars =>
          pluginJars
      }
    )

lazy val sbtCore = newProject("sbt-core", file("sbt/sbt-core"))
  .dependsOn(scalaApi)
  .settings(
    packageMethod := PackagingMethod.PluginModule("intellij.scala.sbt.core", embedded = true),
  )

lazy val sbtApi =
  newProject("sbt-api", file("sbt/sbt-api"))
    .dependsOn(
      sbtCore,
      scalaApi,
      scalaPsiImpl,
      compilerShared,
      workspaceEntities,
      workspaceEntitiesGen,
      testUtilsCommon % "test->test"
    )
    .enablePlugins(BuildInfoPlugin)
    .settings(
      buildInfoPackage := "org.jetbrains.sbt.buildinfo",
      buildInfoKeys := Seq(
        "sbtStructureVersion" -> Versions.sbtStructureVersion,
        "sbtIdeaShellVersion" -> Versions.sbtIdeaShellVersion,
        "sbtIdeaCompilerIndicesVersion" -> Versions.compilerIndicesVersion,
        "sbtStructurePath_0_13" -> relativeJarPath(Dependencies.structureExtractor_0_13),
        "sbtStructurePath_1_0" -> relativeJarPath(Dependencies.structureExtractor_1_0),
        "sbtStructurePath_1_3" -> relativeJarPath(Dependencies.structureExtractor_1_3),
        "sbtStructurePath_2" -> relativeJarPath(Dependencies.structureExtractor_2),
      ),
      buildInfoOptions += BuildInfoOption.ConstantValue,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.sbt.api", embedded = true),
    )

lazy val codeInsight = newProject(
  "codeInsight",
  file("scala/codeInsight")
).dependsOn(
  scalaImpl % "test->test;compile->compile"
).settings(
  packageMethod := PackagingMethod.PluginModule("intellij.scala.codeInsight"),
)

lazy val conversion = newProject(
  "conversion",
  file("scala/conversion")
).dependsOn(
  codeInsight % "test->test;compile->compile"
).settings(
  packageMethod := PackagingMethod.PluginModule("intellij.scala.conversion"),
)

lazy val uast = newProject(
  "uast",
  file("scala/uast")
).dependsOn(
  scalaImpl % "test->test;compile->compile",
).settings(
  intellijPlugins += "JUnit".toPlugin,
  resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
  libraryDependencies += Dependencies.intellijUastTestFramework % Test,
  packageMethod := PackagingMethod.PluginModule("intellij.scala.uast"),
)

// The worksheet language (file type, languages, parsing and highlighting), shared with the frontend
lazy val worksheetShared = newProject("worksheet-shared", file("scala/worksheet/shared"))
  .dependsOn(
    scalaApi,
    scalaPsiImpl,
    editorShared,
  )
  .settings(
    packageMethod := PackagingMethod.PluginModule("intellij.scala.worksheet.shared"),
  )

lazy val worksheet =
  newProject("worksheet", file("scala/worksheet"))
    .dependsOn(
      worksheetShared,
      compilerIntegrationServerManagement,
      bsp,
      compilerIntegration % "test->test;compile->compile",
      compilerHighlighting % "test->test;compile->compile",
      compilerTestUtils % "test->test",
      testUtilsPlatform % "test->test",
      worksheetReplInterface,
      repl % "test->test;compile->compile", //do we indeed need this dependency on Scala REPL? can we get rid of it?
    ).settings(
      intellijPlugins += "com.intellij.scratch".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.worksheet")
    )

// A subproject which exists only to hold a precompiled jar in its `lib` directory.
lazy val worksheetReplInterface =
  Project("worksheet-repl-interface", file("scala/worksheet/repl-interface"))
    .settings(NoSourceDirectories)
    .settings(
      crossPaths := false,
      autoScalaLibrary := false,
      ideSkipProject := true,
      intellijMainJars := Seq.empty,
      intellijTestJars := Seq.empty,
      intellijPlugins := Seq.empty,
      // Settings for packaging unmanaged jar dependencies in the plugin (jar files in the `lib` project directory).
      // Without this definition of `packageFileMappings`, the unmanaged jar dependencies are ignored.
      packageMethod := PackagingMethod.DepsOnly(),
      packageFileMappings := {
        val unmanagedJars = ((Compile / unmanagedBase).value ** "*.jar").get()
        unmanagedJars.map(f => (f, s"lib/${f.getName}"))
      }
    )
    .settings(compilationCacheSettings)

// A subproject which exists only to hold a precompiled jar in its `lib` directory.
lazy val worksheetReplInterfaceImpls =
  Project("worksheet-repl-interface-impls", file("scala/worksheet/repl-interface/impls"))
    .settings(NoSourceDirectories)
    .settings(
      crossPaths := false,
      autoScalaLibrary := false,
      ideSkipProject := true,
      intellijMainJars := Seq.empty,
      intellijTestJars := Seq.empty,
      intellijPlugins := Seq.empty,
      // Settings for packaging unmanaged jar dependencies in the plugin (jar files in the `lib` project directory).
      // Without this definition of `packageFileMappings`, the unmanaged jar dependencies are ignored.
      packageMethod := PackagingMethod.DepsOnly(),
      packageFileMappings := {
        val unmanagedJars = ((Compile / unmanagedBase).value ** "*.jar").get()
        unmanagedJars.map(f => (f, s"worksheet-repl-interface/${f.getName}"))
      }
    )
    .settings(compilationCacheSettings)

lazy val structureView = newProject("structure-view", file("scala/structure-view"))
  .dependsOn(scalaImpl % "test->test;compile->compile")
  .settings(
    intellijPlugins ++= Seq(
      "com.intellij.structureView".toPlugin,
      "com.intellij.navbar".toPlugin
    ),
    libraryDependencies += Dependencies.intellijStructureViewTestFramework % Test,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.structureView"),
  )

lazy val repl = newProject("repl", file("scala/repl"))
  .dependsOn(
    scalaImpl % "test->test;compile->compile",
  )
  .settings(
    scalaVersion := Versions.scala3Version,
    Compile / scalacOptions := globalScala3ScalacOptions,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.repl"),
  )

lazy val tastyReader = Project("tasty-reader", file("scala/tasty-reader"))
  .dependsOn(scalaLanguageUtils)
  .dependsOn(scalaLanguageUtilsRt)
  .settings(projectDirectoriesSettings)
  .settings(
    name := "tasty-reader",
    idePackagePrefix := Some("org.jetbrains.plugins.scala.tasty.reader"),
    intellijMainJars := Seq.empty,
    intellijTestJars := Seq.empty,
    scalaVersion := Versions.scala3Version,
    Compile / scalacOptions := globalScala3ScalacOptions,
    libraryDependencies += Dependencies.tastyCore,
    (Compile / scalacOptions) := Seq("-deprecation", "-no-indent"),
    libraryDependencies ++= Seq(
      Dependencies.junit % Test,
      Dependencies.junitInterface % Test,
      Dependencies.jetbrainsAnnotations % Provided,
    )
  )
  .settings(compilationCacheSettings)

lazy val semanticDecompiler = Project("semantic-decompiler", file("scala/semantic-decompiler"))
  .settings(
    name := "semantic-decompiler",
    intellijMainJars := Seq.empty,
    intellijTestJars := Seq.empty,
    scalaVersion := Versions.scala3Version,
    Compile / scalacOptions := globalScala3ScalacOptions,
    libraryDependencies += Dependencies.scala3Compiler % Provided,
    packageMethod := PackagingMethod.Standalone("lib/semantic/decompiler.jar", static = true),
  )
  .settings(projectDirectoriesSettings)
  .settings(compilationCacheSettings)

lazy val scalaImpl: sbt.Project =
  newProject("scala-impl", file("scala/scala-impl"))
    .dependsOn(
      compilerShared,
      compilerSettingsDefinition,
      scalaApi,
      scalaLanguageUtils,
      scalaPsiImpl,
      editorShared,
      formattingBackend,
      dependencyManager,
      sbtApi,
      decompiler % "test->test;compile->compile",
      tastyReader % "test->test;compile->compile",
      scalatestFinders,
      runners,
      testRunners,
      testUtilsCommon % "test->test",
      testUtilsPlatform % "test->test",
      compilerTestUtils % "test->test",
    )
    .enablePlugins(BuildInfoPlugin)
    .settings(
      Compile / scalacOptions ++= Seq(
        "-no-indent",
        "-Wconf:msg=Non local returns are no longer supported:s", // I like local returns!!!
      ),
      ideExcludedDirectories := Seq(
        baseDirectory.value / "target",
        baseDirectory.value / "testdata" / "projectsForHighlightingTests" / ".ivy_cache",
        baseDirectory.value / "testdata" / "projectsForHighlightingTests" / ".coursier_cache",
        //NOTE: when updating, please also update `org.jetbrains.scalateamcity.common.Caching.highlightingPatterns`
        baseDirectory.value / "testdata" / "projectsForHighlightingTests" / "downloaded",
      ),
      //scalacOptions in Global += "-Xmacro-settings:analyze-caches",
      libraryDependencies ++= DependencyGroups.scalaCommunity,

      libraryDependencies ++= Seq(
        Dependencies.intellijTestFrameworkCore % Test,
        Dependencies.intellijTestFrameworkCommon % Test,
        Dependencies.intellijTestFramework % Test,
        Dependencies.intellijJUnit5TestFramework % Test,
        Dependencies.intellijJUnit5CodeInsightTestFramework % Test,
        Dependencies.intellijJUnit5EelTestFramework % Test,
        Dependencies.intellijJavaTestFrameworkShared % Test,
        Dependencies.intellijJavaTestFrameworkBackend % Test,
        Dependencies.intellijJavaTestFramework % Test,
        Dependencies.intellijTeamCityTestFramework % Test,
        //for ExternalSystemTestCase and ExternalSystemImportingTestCase
        Dependencies.intellijExternalSystemTestFramework % Test,
        Dependencies.slf4jApi % Test,
        //for PlatformTestUtil.newPerformanceTest
        Dependencies.intellijIdeMetricsBenchmark % Test,
        Dependencies.intellijIdeMetricsCollector % Test,
        Dependencies.intellijIdeUtilCommon % Test,
      ),
      // for dependency version completion/inspections
      libraryDependencies += Dependencies.coursierApi,
      //Add kotlin analysis Api only for the compilation stage mostly to attach sources to the project for debugging purposes
      //libraryDependencies ++= Common.KotlinAnalysisApiIdeSourcesDependencies_ProvidedScope,
      resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
      intellijPlugins ++= Seq(
        "JUnit".toPlugin,
        "com.intellij.platform.vcs".toPlugin,
        "com.intellij.scratch".toPlugin,
        "com.intellij.xml".toPlugin,
      ),
      intellijPluginJars := intellijPluginJars.value.map { case PluginJars(descriptor, root, cp) =>
        PluginJars(descriptor, root, cp.filterNot(_.getName.contains("junit-jupiter-api")))
      },
      packageMethod := PackagingMethod.PluginModule("intellij.scala.impl"),
      packageLibraryMappings := Seq(
        // "com.thesamet.scalapb" %% "scalapb-runtime" % ".*" -> None,
        // "com.thesamet.scalapb" %% "lenses" % ".*"          -> None,
        Dependencies.scalaXml               -> Some("lib/scala-xml.jar"),
        Dependencies.scalaReflect           -> Some("lib/scala-reflect.jar"),
        Dependencies.scalaParserCombinators -> Some("lib/scala-parser-combinators.jar"),
        Dependencies.scalaCollectionCompat  -> Some("lib/scala-collection-compat.jar"),
        Dependencies.scalaLibrary           -> None,
        Dependencies.scala3Library          -> None
      ),
      buildInfoPackage := "org.jetbrains.plugins.scala",
      buildInfoKeys := Seq("scala3Version" -> Versions.scala3Version),
      buildInfoOptions += BuildInfoOption.ConstantValue
    )

/**
 * Encapsulates scala.meta, so that we don't have to depend on in directly in scala-impl
 */
lazy val scalaMetaImpl: sbt.Project =
  newProject("scala-meta-impl", file("scala/scala-meta-impl"))
    .dependsOn(scalaImpl % "test->test;compile->compile")
    .settings(
      libraryDependencies ++= Seq(
        Dependencies.scalaMetaCore,
        Dependencies.scalapbRuntime
      ),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.meta.impl"),
    )

/**
 * Utilities for Kotlin-Scala interop written in Kotlin
 */
lazy val kotlinUtils: sbt.Project =
  newProjectWithKotlin("kotlin-utils", file("scala/kotlin-utils"))
    .dependsOn(scalaLanguageUtils)
    .settings(
      idePackagePrefix := Some("org.jetbrains.plugins.scala.kotlin.util"),
      packageMethod := PackagingMethod.MergeIntoOther(scalaCommunity),
    )

/**
 * Utilities which only depend on the Scala standard library and do not depend on other libraries or IntelliJ SDK
 */
lazy val scalaLanguageUtils: sbt.Project =
  newPlainScalaProject("scala-utils-language", file("scala/scala-utils-language"))
    .settings(
      packageMethod := PackagingMethod.MergeIntoOther(scalaCommunity)
    )

/**
 * Accesses `private[dynamic]` members of scalafmt-dynamic-core from its `org.scalafmt.dynamic` package.
 * Unlike reflection, this breaks the compilation if they change when we update the library.
 */
lazy val scalafmtDynamicShim: sbt.Project =
  newPlainScalaProject("scalafmt-dynamic-shim", file("scala/scalafmt-dynamic-shim"))
    .settings(
      libraryDependencies += Dependencies.scalafmtDynamicCore,
      packageMethod := PackagingMethod.MergeIntoOther(scalaCommunity)
    )

/**
 * Same as [[scalaLanguageUtils]], but utilities from this module can be used from both IntelliJ IDEA process and JPS process.
 * Keep this module as small as possible with no other dependencies
 */
lazy val scalaLanguageUtilsRt: sbt.Project =
  newPlainScalaProject("scala-utils-language-rt", file("scala/scala-utils-language-rt"))
    .withOutOfIDEAProcessSettings
    .settings(
      packageMethod := PackagingMethod.Standalone("lib/utils_rt.jar", static = true),
    )

/**
 * This module contains common test utilities for plain Scala that can be used in ANY other module/scope<br>
 * That includes modules for:
 *  - Main in-IDE plugin code
 *  - Code executed in external processes, that doesn't have access to the platform code (e.g. in JPS, worksheet, REPL, etc...)
 * It only has dependency on the plain Scala and on the JUnit test framework.
 * It doesn't have any dependencies on IntelliJ SDK entities or test framework.
 */
lazy val testUtilsCommon: sbt.Project =
  newPlainScalaProject("test-utils-common", file("scala/test-utils-common"))
    .dependsOn(scalaLanguageUtils)
    .projectWithTestsOnly

/** Repository checks that can run without the IntelliJ SDK or a packaged plugin. */
lazy val communityMetaTestsStandalone: sbt.Project =
  newStandaloneTestProject("community-meta-tests-standalone", file("scala/community-meta-tests-standalone"))
    .dependsOn(scalaLanguageUtils, testUtilsCommon % "test->test")
    .settings(
      packageMethod := PackagingMethod.Skip(),
    )

/**
 * This module contains common test utilities for modules that use IntelliJ platform
 */
lazy val testUtilsPlatform: sbt.Project =
  newProject("test-utils-platform", file("scala/test-utils-platform"))
    .projectWithTestsOnly
    .settings(
      resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
      libraryDependencies ++= Seq(
        Dependencies.intellijTestFramework % Test,
        Dependencies.intellijTestFrameworkCommon % Test,
        Dependencies.intellijTestFrameworkCore % Test
      ),
    )

/** Shared test support for IntelliJ run configuration execution and process lifecycle. */
lazy val testUtilsExecution: sbt.Project =
  newProject("test-utils-execution", file("scala/test-utils-execution"))
    .projectWithTestsOnly

lazy val compilerTestUtils: sbt.Project =
  newProject("compiler-test-utils", file("scala/compiler-test-utils"))
    .projectWithTestsOnly
    .dependsOn(
      compilerSettingsDefinition,
      testUtilsPlatform % "test->test",
    )
    .settings(
      resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
      libraryDependencies ++= Seq(
        Dependencies.intellijJavaTestFrameworkShared % Test,
        Dependencies.intellijJavaTestFrameworkBackend % Test,
        Dependencies.intellijJavaTestFramework % Test,
      )
    )

lazy val compilerSettingsDefinition: sbt.Project =
  newProject("compiler-settings-definition", file("scala/compiler-settings-definition"))

lazy val sbtImpl =
  newProject("sbt-impl", file("sbt/sbt-impl"))
    .dependsOn(
      sbtApi,
      sbtKotlinUtils,
      sbtKotlinIjPluginInterop % "test->test",
      scalaImpl % "test->test;compile->compile",
      testUtilsPlatform % "test->test",
    )
    .settings(
      intellijPlugins += "com.intellij.platform.vcs".toPlugin,
//      libraryDependencies += Dependencies.sbtStructureCore.exclude("org.scala-lang.modules", "scala-xml_3")
      packageMethod := PackagingMethod.PluginModule("intellij.scala.sbt.impl"),
    )

lazy val sbtProjectImportingTestFramework =
  newProject("sbt-project-importing-test-framework", file("sbt/sbt-project-importing-test-framework"))
    .projectWithTestsOnly
    .dependsOn(
      sbtImpl % "compile->compile;test->test",
      // this dependency is added primarily use CompileServerLauncher from sbt importing test (to shut it down)
      compilerIntegrationServerManagement % "compile->compile;test->test",
      testUtilsPlatform % "test->test",
    )

lazy val sbtProjectStructureTests =
  newProject("sbt-project-structure-tests", file("sbt/sbt-project-structure-tests"))
    .projectWithTestsOnly
    .dependsOn(
      sbtProjectImportingTestFramework % "test->test",
      sbtImpl % "compile->compile;test->test",
      testUtilsPlatform % "test->test",
    )

lazy val sbtProjectHighlightingTests =
  newProject("sbt-project-highlighting-tests", file("sbt/sbt-project-highlighting-tests"))
    .projectWithTestsOnly
    .dependsOn(
      sbtProjectImportingTestFramework % "test->test",
      sbtImpl % "compile->compile;test->test",
      testUtilsPlatform % "test->test",
    )

// A tiny JVM program used by sbt shell/runtime tests instead of launching a real sbt process.
//
// Keep it in a separate module so the mock process can stay independent of IntelliJ platform classes and from the plugin packaging graph.
// The sources are compiled in Test configuration because it is only ever launched from tests,
// while Compile contains only generated BuildInfo with the exact test-classes directory.
//
// Related code: MockSbtProcessForTests, MockSbtProcessForTestsSetup
lazy val sbtMockProcess =
  newPlainScalaProject("sbt-mock-process", file("sbt/sbt-mock-process"))
    .enablePlugins(BuildInfoPlugin)
    .settings(
      packageMethod := PackagingMethod.Skip(),
      Compile / unmanagedSourceDirectories := Nil,

      Test / sourceDirectory := baseDirectory.value / "src",
      Test / unmanagedSourceDirectories := Seq((Test / sourceDirectory).value),
      // Java 25, unlike the other out-of-IDEA-process modules (`--release 8`): on Windows, the mock reads the console
      // through the JDK's foreign function API (Java 22+). Tests run the mock on JDK 25, see MockSbtProcessForTestsSetup.
      Test / javacOptions := globalJavacOptions,

      // It looks like, even though there are no regular Scala sources in this module,
      // the `build-info` plugin generates a Scala file that requires the Scala compiler to be available.
      // Because of this, uncommenting the lines below is not possible at the moment.
//      autoScalaLibrary := false,
//      managedScalaInstance := false,
//      libraryDependencies := Nil,
//      intellijExtraJUnitTemplateLibraryDependencies := Nil,

      // Configure build-info plugin
      buildInfoPackage := "org.jetbrains.sbt.process.mock",
      buildInfoObject := "MockSbtProcessBuildInfo",
      buildInfoKeys := Seq("testClassesDirectory" -> (Test / classDirectory).value.getAbsolutePath),
      buildInfoOptions += BuildInfoOption.ConstantValue,
    )

lazy val sbtShellRuntimeTests =
  newProject("sbt-shell-runtime-tests", file("sbt/sbt-shell-runtime-tests"))
    .projectWithTestsOnly
    .dependsOn(
      sbtMockProcess % "compile->compile;test->test",
      sbtProjectImportingTestFramework % "test->test",
      sbtImpl % "compile->compile;test->test",
      testUtilsPlatform % "test->test",
    )

lazy val sbtShellBuildDelegationTests =
  newProject("sbt-shell-build-delegation-tests", file("sbt/sbt-shell-build-delegation-tests"))
    .projectWithTestsOnly
    .dependsOn(
      sbtShellRuntimeTests % "test->test",
      sbtImpl % "compile->compile;test->test",
      testUtilsPlatform % "test->test",
    )

lazy val compilerIntegration =
  newProject("compiler-integration", file("scala/compiler-integration"))
    .dependsOn(
      compilerIntegrationServerManagement % "test->test;compile->compile",
      scalaImpl % "test->test;compile->compile",
      compilerTestUtils % "test->test",
      codeInsight % "test->test;compile->compile",
      sbtImpl % "test->test;compile->compile",
      sbtProjectHighlightingTests % "test->test",
      scalaMetaImpl % "test->test;compile->compile",
      testUtilsPlatform % "test->test",
      jps,
      bsp
    )
    .settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.compiler.integration")
    )

lazy val compilerHighlighting =
  newProject("compiler-highlighting", file("scala/compiler-highlighting"))
    .dependsOn(
      compilerIntegration % "test->test;compile->compile"
    )
    .settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.compiler.highlighting")
    )

lazy val eelTunnelsUtil =
  newProjectWithKotlin("eel-tunnels-util", file("scala/eel-tunnels-util"))
    .settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.bsp")
    )

lazy val compilerIntegrationServerManagement =
  newProject("compiler-integration-server-management", file("scala/compiler-integration-server-management"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      eelTunnelsUtil,
      compilerSettingsDefinition,
    )
    .settings(
      // It's fine to merge it into the same module
      packageMethod := PackagingMethod.PluginModule("intellij.scala.compiler.serverManagement")
    )

/**
 * Kotlin adapters for the platform's suspending debugger API, which the Scala code of [[debugger]] can neither
 * implement nor call directly. Only adapters, no logic.
 */
lazy val debuggerPlatformInterop =
  newProjectWithKotlin("debugger-platform-interop", file("scala/debugger-platform-interop"))
    .settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.debugger")
    )

lazy val debugger =
  newProject("debugger", file("scala/debugger"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      compilerIntegrationServerManagement % "test->test;compile->compile",
      debuggerPlatformInterop,
    ).settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.debugger"),
      resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
      libraryDependencies += Dependencies.intellijDebuggerTestFramework % Test
    )

lazy val compileServer =
  newPlainScalaProject("compile-server", file("scala/compile-server"))
    .dependsOn(compilerShared, repackagedZinc, worksheetReplInterface)
    .withOutOfIDEAProcessSettings
    .withCompileServerClasspath
    .settings(
      packageMethod := PackagingMethod.Standalone("lib/jps/compile-server.jar", static = true),
      // compiler-interface and util-interface are excluded from the zinc assembly (see Dependencies.zinc)
      // and shipped as separate jars instead
      libraryDependencies ++= Seq(Dependencies.nailgun, Dependencies.compilerInterface, Dependencies.sbtInterface),
      packageLibraryMappings ++= Seq(
        Dependencies.nailgun -> Some("lib/jps/nailgun.jar"),
        Dependencies.compilerInterface -> Some("lib/jps/compiler-interface.jar"),
        Dependencies.sbtInterface -> Some("lib/jps/sbt-interface.jar")
      )
    )

// Compiler plugins

def compilerPluginProject(
  projectName: String,
  projectPath: File,
  scalaCompilerVersion: String,
  extraScalacOptions: Seq[String],
  packagingOutputPath: String
): sbt.Project =
  Project(projectName, projectPath)
    .disablePlugins(SbtIdeaPluginExtension)
    .settings(
      name := projectName,
      intellijPlugins := Seq.empty,
      scalaVersion := scalaCompilerVersion,
      libraryDependencies += {
        val artifact = scalaCompilerVersion match {
          case scala3 if scala3.startsWith("3.") => "org.scala-lang" %% "scala3-compiler" % scala3
          case scala2 => "org.scala-lang" % "scala-compiler" % scala2
        }
        artifact % Provided
      },
      libraryDependencies ++= Seq(
        Dependencies.jetbrainsAnnotations % Provided,
        Dependencies.junit % Test,
        Dependencies.junitInterface % Test
      ),
      Compile / scalacOptions := Seq("--release", "8") ++
        (if (scalaCompilerVersion.startsWith("3.")) Seq("-no-indent") else Nil) ++ extraScalacOptions,
      packageMethod := PackagingMethod.Standalone(packagingOutputPath),
      Test / fork := true
    )
    .settings(projectDirectoriesSettings)
    .settings(compilationCacheSettings)

lazy val scalaCompilerPlugin_2_12: sbt.Project =
  compilerPluginProject(
    projectName = "compiler-plugin-2_12",
    projectPath = file("scala/compiler-plugin/scala-2.12"),
    scalaCompilerVersion = "2.12.20",
    extraScalacOptions = Seq("-deprecation"),
    packagingOutputPath = "lib/jps/compiler-plugin-2.12.jar"
  )

lazy val scalaCompilerPlugin_2_13: sbt.Project =
  compilerPluginProject(
    projectName = "compiler-plugin-2_13",
    projectPath = file("scala/compiler-plugin/scala-2.13"),
    scalaCompilerVersion = "2.13.15",
    extraScalacOptions = Seq("-deprecation"),
    packagingOutputPath = "lib/jps/compiler-plugin-2.13.jar"
  )

lazy val scalaCompilerPlugin_3_3: sbt.Project =
  compilerPluginProject(
    projectName = "compiler-plugin-3_3",
    projectPath = file("scala/compiler-plugin/scala-3.3"),
    scalaCompilerVersion = "3.3.6",
    extraScalacOptions = Seq.empty,
    packagingOutputPath = "lib/jps/compiler-plugin-3.3.jar"
  )

lazy val scalaCompilerPluginTests: sbt.Project =
  newProject("compiler-plugin-tests", file("scala/compiler-plugin/tests"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile"
    )

lazy val compilerJps =
  newPlainScalaProject("compiler-jps", file("scala/compiler-jps"))
    .dependsOn(jps, compileServer)
    .withOutOfIDEAProcessSettings
    .withReplacedJavaRelease("8", "11") // JPS APIs use @Deprecated(forRemoval = true).
    .withJpsClasspath
    .settings(
      packageMethod := PackagingMethod.Standalone("lib/jps/compiler-jps.jar", static = true),
    )

// Assembles zinc and its transitive dependencies into a single jar.
// The classpath of this project is exactly what ends up in the jar: everything that must not be assembled is
// excluded in Dependencies.zinc, and the default sbt-idea-plugin mappings for the Scala libraries are not relied
// upon (there is no Scala library on the classpath to begin with).
lazy val repackagedZinc =
  newProject("repackagedZinc", file("target/tools/zinc"))
    .withOutOfIDEAProcessSettings
    .settings(NoSourceDirectories)
    .settings(
      packageMethod := PackagingMethod.DepsOnly("lib/jps/incremental-compiler.jar"),
      packageAssembleLibraries := true,
      packageLibraryMappings := Seq.empty,
      autoScalaLibrary := false,
      libraryDependencies += Dependencies.zinc
    )

lazy val compilerShared =
  newPlainScalaProject("compiler-shared", file("scala/compiler-shared"))
    .dependsOn(scalaLanguageUtilsRt)
    .enablePlugins(BuildInfoPlugin)
    .withOutOfIDEAProcessSettings
    .withJpsSharedClasspath
    .settings(
      packageMethod := PackagingMethod.Standalone("lib/compiler-shared.jar", static = true),
      libraryDependencies += Dependencies.sprayJson,
      packageLibraryMappings += Dependencies.sprayJson -> Some(s"lib/spray-json_3-${Versions.sprayJsonVersion}.jar")
    )
    .settings(
      buildInfoPackage := "org.jetbrains.plugins.scala.compiler.buildinfo",
      buildInfoKeys := Seq(
        "sbtVersion" -> Versions.sbtVersion,
        "zincVersion" -> Versions.zincVersion,
        "nailgunVersion" -> Versions.nailgunVersion
      ),
      buildInfoOptions += BuildInfoOption.ConstantValue
    )

lazy val jps =
  newPlainScalaProject("jps", file("scala/jps"))
    .withOutOfIDEAProcessSettings
    .withJpsClasspath
    .settings(
      packageMethod := PackagingMethod.Standalone("lib/scala-jps.jar", static = true),
      libraryDependencies += Dependencies.compilerIndicesProtocol,
      packageLibraryMappings += Dependencies.compilerIndicesProtocol -> Some(s"lib/scala-compiler-indices-protocol_3-${Versions.compilerIndicesVersion}.jar")
    )

lazy val runners: Project =
  newProject("runners", file("scala/runners"))
    .withOutOfIDEAProcessSettings
    .settings(
      packageMethod := PackagingMethod.Standalone(static = true),
      packageAdditionalProjects ++= Seq(testRunners, testRunners_spec2_2x)
    )

lazy val structuralSearch =
  newProject("structural-search", file("scala/structural-search"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      codeInsight % "test->test;compile->compile"
    )
    .settings(
      intellijPlugins ++= Seq(
        "JUnit".toPlugin,
        "com.intellij.structuralSearch".toPlugin,
      ),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.structuralSearch")
    )

lazy val testingSupport =
  newProject("testing-support", file("scala/test-integration/testing-support"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      testUtilsExecution % "test->test",
      sbtImpl % "test->test;compile->compile",
      bsp,
      structureView % "test->test;compile->compile",
      compilerIntegration % "test->test;compile->compile"
    )
    .settings(
      // Scala 3 resolves the Specs2 types in TestRunnerUtil's Java method signatures.
      libraryDependencies += provided.specs2_4x,
      intellijPlugins += "com.intellij.structureView".toPlugin,
      // TODO: ideally it should be added only in Test (IJPL-244879)
      intellijPlugins += "com.intellij.platform.serviceView".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.testingSupport")
    )

// The MUnit support requires the JUnit plugin to be installed and enabled. For this reason, MUnit support is
// contained within a separate module such that other test frameworks can be run without having the JUnit plugin
// enabled. At the moment, we do not foresee that other frameworks need to be separated into their own modules.
// This is why the module is put in a same-level directory as `testing-support` to avoid further filesystem nesting.
// If we split out more modules, we could move all of them under the `testing-support` directory, e.g.
// `testing-support/scalatest`, `testing-support/specs2`, `testing-support/munit`, etc.
lazy val testingSupportMunit = newProject("testing-support-munit", file("scala/test-integration/testing-support-munit"))
  .dependsOn(
    testingSupport % "test->test;compile->compile"
  )
  .settings(
    intellijPlugins ++= Seq(
      "JUnit".toPlugin,
      "com.intellij.structureView".toPlugin,
    ),
    packageMethod := PackagingMethod.PluginModule("intellij.scala.testingSupport.munit")
  )

/**
 * Deprecated descriptor-only compatibility modules that keep the public content module names released in 2026.3
 * (SCL-26358). Each depends on the renamed module, so third-party plugins that declare a dependency on the old name
 * still get its classes. Remove them in a later release.
 */
def compatModuleSettings(oldModuleName: String): Seq[Setting[?]] =
  NoSourceDirectories :+ (packageMethod := PackagingMethod.PluginModule(oldModuleName))

lazy val testingSupportCompat =
  newProject("testing-support-compat", file("scala/test-integration/testing-support-compat"))
    .settings(compatModuleSettings("scalaCommunity.testing-support"))

lazy val testingSupportMunitCompat =
  newProject("testing-support-munit-compat", file("scala/test-integration/testing-support-munit-compat"))
    .settings(compatModuleSettings("scalaCommunity.testing-support.munit"))

lazy val testRunners: Project =
  newProject("test-runners", file("scala/test-integration/test-runners"))
    .withOutOfIDEAProcessSettings
    .settings(
      packageMethod := PackagingMethod.MergeIntoOther(runners),
      libraryDependencies ++= DependencyGroups.testRunners
    )

lazy val testRunners_spec2_2x: Project =
  newProject("test-runners-spec2_2x", file("scala/test-integration/test-runners-spec2_2x"))
    .withOutOfIDEAProcessSettings
    .dependsOn(testRunners)
    .settings(
      packageMethod := PackagingMethod.MergeIntoOther(runners),
      libraryDependencies ++= Seq(provided.specs2_2x)
    )

lazy val scalatestFindersRootDir = file("scala/test-integration/scalatest-finders")

lazy val scalatestFinders = Project("scalatest-finders", scalatestFindersRootDir)
  .settings(
    name := "scalatest-finders",
    // NOTE: we might continue NOT using Scala in scalatestFinders just in case
    // in some future we will decide again to extract the library, so as it can be used even without scala jar
    crossPaths := false, // disable using the Scala version in output paths and artifacts
    autoScalaLibrary := false, // removes Scala dependency,
    scalacOptions := Seq(), // scala is disabled anyway, set empty options to move to a separate compiler profile (in IntelliJ model)
    javacOptions := globalJavacOptions, // finders are run in IDEA process, so using JDK 17
    packageMethod := PackagingMethod.Standalone("lib/scalatest-finders-patched.jar"),
    intellijMainJars := Nil,
    intellijTestJars := Nil,
  )
  .settings(compilationCacheSettings)

// The scalatest-finders tests are compiled with different Scala versions than the rest of the plugin,
// so they are not added to the main project test classpath. Instead, they are standalone sbt projects
// (sbt-idea-plugin is disabled, so running their tests doesn't build the plugin), which are run separately
// using the `runScalatestFindersTests` command.
def scalatestFindersTestProject(projectName: String, projectPath: File): sbt.Project =
  Project(projectName, projectPath)
    .disablePlugins(SbtIdeaPluginExtension)
    .dependsOn(scalatestFinders)
    .settings(
      name := projectName,
      intellijPlugins := Seq.empty,
      scalacOptions := Seq("-deprecation"),
      Test / fork := true
    )
    .settings(compilationCacheSettings)

// We are intentionally running these tests against this specific old version of scalatest.
//noinspection SbtDependencyVersionInspection
lazy val scalatestFindersTests_2 = scalatestFindersTestProject("scalatest-finders-tests-2", scalatestFindersRootDir / "tests-2")
  .settings(
    scalaVersion := "2.11.12",
    libraryDependencies := Seq("org.scalatest" %% "scalatest" % "2.2.6" % Test)
  )

// We are intentionally running these tests against this specific old version of scalatest.
//noinspection SbtDependencyVersionInspection
lazy val scalatestFindersTests_3_0 = scalatestFindersTestProject("scalatest-finders-tests-3_0", scalatestFindersRootDir / "tests-3_0")
  .settings(
    scalaVersion := "2.12.21",
    libraryDependencies := Seq("org.scalatest" %% "scalatest" % "3.0.9" % Test)
  )

lazy val scalatestFindersTests_3_2 = scalatestFindersTestProject("scalatest-finders-tests-3_2", scalatestFindersRootDir / "tests-3_2")
  .settings(
    scalaVersion := Versions.scala2Version,
    libraryDependencies := Seq("org.scalatest" %% "scalatest" % "3.2.20" % Test)
  )

lazy val nailgunRunners =
  newProject("nailgun", file("scala/nailgun"))
    .withOutOfIDEAProcessSettings
    .settings(
      libraryDependencies += Dependencies.nailgun,
      packageLibraryMappings += Dependencies.nailgun -> Some("lib/jps/nailgun.jar"),
      packageMethod := PackagingMethod.Standalone("lib/scala-nailgun-runner.jar", static = true)
    )

lazy val decompiler =
  newProject("decompiler", file("scala/decompiler"))
    .dependsOn(scalaLanguageUtils)
    .settings(
      libraryDependencies ++= DependencyGroups.decompiler,
      packageMethod := PackagingMethod.Standalone("lib/scalap.jar")
    )

lazy val bspJUnit =
  newProject("bsp-junit", file("bsp-builtin/bsp-junit"))
    .dependsOn(
      bsp % "compile->compile",
    )
    .settings(
      intellijPlugins += "JUnit".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.bsp.junit")
    )

lazy val bspTerminal =
  newProject("bsp-terminal", file("bsp-builtin/bsp-terminal"))
    .dependsOn(
      bsp % "compile->compile",
    )
    .settings(
      intellijPlugins ++= Seq(
        "org.jetbrains.plugins.terminal".toPlugin,
        "com.intellij.platform.vcs".toPlugin,
      ),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.bsp.terminal")
    )

lazy val bsp =
  newProject("bsp", file("bsp-builtin/bsp"))
    .enablePlugins(BuildInfoPlugin)
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      sbtImpl % "test->test;compile->compile",
      eelTunnelsUtil,
      compilerIntegrationServerManagement % "test->test;compile->compile",
      testUtilsPlatform % "test->test",
    )
    .settings(
      libraryDependencies ++= DependencyGroups.bsp,
      intellijPlugins += "com.intellij.platform.vcs".toPlugin,
      excludeDependencies += "org.scala-lang.modules" % "scala-xml_2.13",
      buildInfoPackage := "org.jetbrains.bsp.buildinfo",
      buildInfoKeys := Seq("bloopVersion" -> Versions.bloopVersion),
      buildInfoOptions += BuildInfoOption.ConstantValue,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.bsp"),
    )

lazy val bspCompat =
  newProject("bsp-compat", file("bsp-builtin/bsp-compat"))
    .settings(compatModuleSettings("scalaCommunity.bsp"))

lazy val bspIntegrationTests =
  newProject("bsp-integration-tests", file("bsp-builtin/bsp-integration-tests"))
    .projectWithTestsOnly
    .dependsOn(
      bsp % "compile->compile",
      compilerIntegration % "compile->compile;test->test",
    )

lazy val scalaCli =
  newProject("scala-cli", file("scala-cli"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      bsp % "compile->compile",
      bspIntegrationTests % "test->test",
      sbtImpl % "test->test"
    ).settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.scalaCli")
    )

// Integration with other IDEA plugins
//TODO: rename the module module and maybe base packages (check external usages)
// it actually doesn't have anything related to actual devkit integration, it doesn't depend on anything from it
// it's similar to DevKit plugin in it's purpose, but it's different.
// It just contains some internal actions required for Scala Plugin development (or other Scala-based plugins using sbt-idea-plugin)
lazy val devKitIntegration =
  newProject("devKit", file("scala/integration/devKit"))
    .dependsOn(scalaImpl, sbtImpl)
    .settings(
      packageMethod := PackagingMethod.PluginModule("intellij.scala.devkit")
    )

lazy val copyrightIntegration =
  newProject("copyright", file("scala/integration/copyright"))
    .dependsOn(
      scalaPsiImpl,
      scalaImpl % "test->test",
    )
    .settings(
      intellijPlugins += "com.intellij.copyright".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.copyright"),
      idePackagePrefix := Some("org.jetbrains.plugins.scala.copyright"),
    )

lazy val gradleIntegration =
  newProject("gradle", file("scala/integration/gradle"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      sbtImpl % "test->test;compile->compile",
      compilerTestUtils % "test->test",
      compilerIntegration % "test->test;compile->compile"
    )
    .settings(
      intellijPlugins ++= Seq(
        "com.intellij.gradle",           // required by Android
        "org.intellij.groovy",           // required by Gradle
        "com.intellij.groovy.scripting", // required by Groovy, provides `intellij.libraries.groovy`
        "com.intellij.properties",       // required by Gradle
      ).map(_.toPlugin),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.gradle")
    )

lazy val intellijBazelIntegration =
  newProject("intellij-bazel", file("scala/integration/intellij-bazel"))
    .dependsOn(scalaImpl, sbtImpl, testingSupport)
    .settings(
      intellijPlugins += "org.jetbrains.bazel::super-early-bird".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.bazel")
    )

lazy val intelliLangIntegration = newProject(
  "intelliLang",
  file("scala/integration/intellilang")
).dependsOn(
  scalaImpl % "test->test;compile->compile"
).settings(
  packageMethod := PackagingMethod.PluginModule("intellij.scala.intelliLang"),
)

lazy val languageInjectionTests =
  newProject("language-injection-tests", file("scala/integration/language-injection-tests"))
    .dependsOn(
      intelliLangIntegration % "test->test;compile->compile"
    )
    .settings(
      // Note: these plugins are added to access JSON and SQL languages in tests.
      // Without them being available in the classpath, the language injection logic won't find the languages.
      // Database plugin descriptors also require Navbar and Grid plugin content modules to load SQL parser definitions.
      intellijPlugins ++= Seq(
        "com.intellij.modules.json".toPlugin,
        "com.intellij.navbar".toPlugin,
        "com.intellij.grid".toPlugin,
        "com.intellij.database".toPlugin,
        "com.intellij.database.basic".toPlugin,
      ),
    )

lazy val markdownIntegration =
  newProject("markdown", file("scala/integration/markdown"))
    .dependsOn(scalaApi)
    .settings(
      idePackagePrefix := Some("org.jetbrains.plugins.scala.markdown"),
      intellijPlugins += "org.intellij.plugins.markdown".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.markdown"),
    )

lazy val mavenIntegration =
  newProject("maven", file("scala/integration/maven"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      testingSupport,
      sbtImpl % "test->test;compile->compile",
      compilerIntegration % "test->test;compile->compile"
    )
    .settings(
      intellijPlugins ++= Seq(
        "org.jetbrains.idea.maven",
        "intellij.java.aetherDependencyResolver.plugin" // required for Maven (IJPL-35276)
      ).map(_.toPlugin),
      libraryDependencies ++= Seq(
        Dependencies.intellijMavenTestFramework % Test,
        Dependencies.intellijEelJavaTestFramework % Test
      ),
      resolvers += Versions.IntellijTestFrameworkArtifactsResolver,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.maven")
    )

lazy val i18nIntegration =
  newProject("i18n", file("scala/integration/i18n"))
    .dependsOn(scalaImpl % "test->test;compile->compile")
    .settings(
      intellijPlugins ++= Seq(
        "com.intellij.java-i18n".toPlugin,
        "com.intellij.properties".toPlugin,
      ),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.i18n")
    )

lazy val propertiesIntegration =
  newProject("properties", file("scala/integration/properties"))
    .dependsOn(
      scalaImpl % "test->test;compile->compile",
      sbtImpl
    ).settings(
      intellijPlugins += "com.intellij.properties".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.properties")
    )

lazy val javaDecompilerIntegration =
  newProject("java-decompiler", file("scala/integration/java-decompiler"))
    .dependsOn(
      scalaPsiImpl,
      scalaImpl % "test->test",
    )
    .settings(
      intellijPlugins += "org.jetbrains.java.decompiler".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.javaDecompiler")
    )

lazy val scalastyleIntegration = newProject("scalastyle", file("scala/integration/scalastyle"))
  .dependsOn(scalaImpl)
  .settings(
    libraryDependencies += Dependencies.scalastyle,
    packageMethod := PackagingMethod.PluginModule("intellij.scala.scalastyle"),
  )

//Integration with:
// - Build-in spellchecker (see com.intellij.spellchecker package)
// - Grazie plugin (more advanced spell + grammar checker)
lazy val textAnalysis =
  newProject("textAnalysis", file("scala/integration/textAnalysis"))
    .dependsOn(
      textAnalysisTestFramework % "test->test",
      scalaImpl % "test->test;compile->compile",
      intelliLangIntegration //uses logic related to parsing interpolated strings
    )
    .settings(
      intellijPlugins ++= Seq(
        "tanvd.grazi".toPlugin
      ),
      //Language packs needed at runtime to run tests
      resolvers ++= Seq(
        DependencyResolvers.IntelliJDependencies,
        DependencyResolvers.Grazie
      ),
      libraryDependencies ++= Seq(
        //languagetool-core is available in the platform, exclude it to avoid some strange runtime errors in tests
        ("org.jetbrains.intellij.deps.languagetool" % "language-ru" % Versions.LanguageToolVersion % Test).exclude("org.jetbrains.intellij.deps.languagetool", "languagetool-core"),
        ("org.jetbrains.intellij.deps.languagetool" % "language-de" % Versions.LanguageToolVersion % Test).exclude("org.jetbrains.intellij.deps.languagetool", "languagetool-core"),
        ("org.jetbrains.intellij.deps.languagetool" % "language-it" % Versions.LanguageToolVersion % Test).exclude("org.jetbrains.intellij.deps.languagetool", "languagetool-core"),
        // notTransitive is very important, otherwise the libraries bring in an old version of kotlin-stdlib which results in missing methods at runtime
        ("ai.grazie.spell" % "hunspell-ru" % Versions.HunspellDictionaryVersion % Test).notTransitive(),
        ("ai.grazie.spell" % "hunspell-de" % Versions.HunspellDictionaryVersion % Test).notTransitive()
      ),
      packageMethod := PackagingMethod.PluginModule("intellij.scala.textAnalysis"),
    )

// Contains Kotlin code for tests. Has to be a separate module as mixed Scala/Kotlin compilation is not supported
lazy val textAnalysisTestFramework =
  newProjectWithKotlin("textAnalyses-test-framework", file("scala/integration/textAnalysis/test-framework"))
    .projectWithTestsOnly
    .dependsOn(
      testUtilsPlatform % "test->test",
    )
    .settings(
      intellijPlugins += "tanvd.grazi".toPlugin
    )

lazy val featuresTrainerIntegration =
  newProject("features-trainer", file("scala/integration/features-trainer"))
    .dependsOn(
      scalaPsiImpl,
    )
    .settings(
      intellijPlugins += "training".toPlugin,
      packageMethod := PackagingMethod.PluginModule("intellij.scala.featuresTrainer")
    )

// Utility projects

lazy val runtimeDependencies = project.in(file("target/tools/runtime-dependencies"))
  .enablePlugins(DynamicDependenciesFetcher, LocalRepoPackager)
  .settings(NoSourceDirectories)
  .settings(
    name := "runtimeDependencies",
    crossPaths := false,
    autoScalaLibrary := false,
    resolvers += Classpaths.sbtPluginReleases,
    ideSkipProject := true,
    packageMethod := PackagingMethod.DepsOnly(),
    dynamicDependencies := Seq(
      // Package a Java 8 compatible standard library specifically for the code running in the Scala Compile Server
      binaryDep("org.scala-lang", "scala-library", Versions.scala2Version) -> "lib/jps/compile-server-scala-library.jar",
      binaryDep("org.scala-lang", "scala3-library_3", Versions.compileServerScala3Version) -> "lib/jps/compile-server-scala3-library_3.jar",

      binaryDep("org.scala-sbt", "sbt-launch", Versions.sbtVersion) -> "launcher/sbt-launch.jar",

      sourceDep("org.scala-sbt", "compiler-bridge", "2.10", Versions.zincVersion) -> "lib/jps/compiler-bridge-sources_2.10.jar",
      sourceDep("org.scala-sbt", "compiler-bridge", "2.11", Versions.zincVersion) -> "lib/jps/compiler-bridge-sources_2.11.jar",
      sourceDep("org.scala-sbt", "compiler-bridge", "2.12", Versions.zincVersion) -> "lib/jps/compiler-bridge-sources_2.12.jar",
      sourceDep("org.scala-sbt", "compiler-bridge", "2.13", Versions.zincVersion) -> "lib/jps/compiler-bridge-sources_2.13.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.0.2") -> "lib/jps/scala3-sbt-bridge_3.0.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.1.3") -> "lib/jps/scala3-sbt-bridge_3.1.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.2.2") -> "lib/jps/scala3-sbt-bridge_3.2.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.3.1") -> "lib/jps/scala3-sbt-bridge_3.3.1.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.3.3") -> "lib/jps/scala3-sbt-bridge_3.3.jar",
      binaryDep("org.scala-lang", "scala3-sbt-bridge", "3.4.0") -> "lib/jps/scala3-sbt-bridge_3.4.jar",

      binaryDep("org.scala-sbt.rt", "java9-rt-export", Versions.java9rtExportVersion) -> "java9-rt-export/java9-rt-export.jar",
    ),
    localRepoDependencies := List(
      Dependencies.structureExtractor_0_13,
      Dependencies.structureExtractor_1_0,
      Dependencies.structureExtractor_1_3,
      Dependencies.structureExtractor_2,

      sbtDep("org.jetbrains.scala", "sbt-idea-shell", Versions.sbtIdeaShellVersion, Versions.Sbt.binary_0_13),
      sbtDep("org.jetbrains.scala", "sbt-idea-shell", Versions.sbtIdeaShellVersion, Versions.Sbt.binary_1_0),
      sbtDep("org.jetbrains.scala", "sbt-idea-shell", Versions.sbtIdeaShellVersion, Versions.Sbt.binary_2),

      // SCL-22858 compiler bytecode indices are disabled in sbt shell
      // sbtDep("org.jetbrains.scala", "sbt-idea-compiler-indices", Versions.compilerIndicesVersion, Versions.Sbt.binary_0_13),
      // sbtDep("org.jetbrains.scala", "sbt-idea-compiler-indices", Versions.compilerIndicesVersion, Versions.Sbt.binary_1_0)
    ),
    update := {
      dynamicDependenciesUpdate.value
      localRepoUpdate.value
      update.value
    },
    packageFileMappings ++= {
      localRepoUpdate.value.map { case (src, trg) =>
        val targetPath = Path.of("repo").resolve(trg)
        src.toFile -> targetPath.toString
      } ++
      dynamicDependenciesUpdate.value.map { case (src, trg) =>
        src.toFile -> trg.toString
      }
    }
  )
  .settings(compilationCacheSettings)

/**
 * Elaborates a given Scala source file, SCL-26370
 *
 * Usage: elaborate Example.scala
 *
 * Given Example.scala, generates:
 *   Example-compiler.scala
 *   Example-plugin.scala
 *   Example.diff
 *
 * @see tools/elaborate, ElaborateCodeAction
 */
Global / commands += Command.args("elaborate", "Usage: elaborate <Example.scala>") { (state, args) =>
  args match {
    case Seq(sourceFile) =>
      val state2 = Project.extract(state).appendWithSession(Seq(Test / javaOptions += s"-Dsource.file=$sourceFile"), state)
      "testOnly org.jetbrains.plugins.scala.semantic.ElaborateCommand" :: state2
    case _ =>
      state.log.error("Usage: elaborate <Example.scala>")
      state.fail
  }
}

//lazy val jmhBenchmarks =
//  newProject("benchmarks", file("scala/benchmarks"))
//    .dependsOn(scalaImpl % "test->test")
//    .enablePlugins(JmhPlugin)

////////////////////////////////////////////
//
// Testing keys and settings
//
////////////////////////////////////////////

// Test category commands.
import Common.TestCategory.*

/**
 * Runs regular, special, and fast category commands with optional test-class bucketing.
 * JUnitTestCommands.runTestOnly documents the shared environment validation, category/tag
 * and class-filter composition, dependency-test discovery, and temporary settings lifecycle.
 * Category commands supply only their selection rules; they do not invoke TeamCity retry filtering.
 */
def runTestCategoryCommand(
  name: String,
  description: String,
  includeCategories: Seq[String],
  excludeCategories: Seq[String],
  selection: TestClassSelection
): Command =
  Command.args(name, description) { (state, _) =>
    JUnitTestCommands.runTestOnly(state, selection, includeCategories, excludeCategories)
  }

def runRegularTestCategoryCommand(name: String, category: String): Command = runTestCategoryCommand(
  name = name,
  description = s"Run the $category test category",
  includeCategories = Seq(category),
  excludeCategories = specialCategories,
  selection = TestClassSelection.All
)

Global / commands ++= Seq(
  ("runFileSetTests", fileSetTests),
  ("runCompilationTestsZinc", compilationTestsZinc),
  ("runCompilationTestsIDEA", compilationTestsIDEA),
  ("runCompilerHighlightingTests", compilerHighlightingTests),
  ("runCompletionTests", completionTests),
  ("runEditorTests", editorTests),
  ("runSlowTests", slowTests),
  ("runSlowTests2", slowTests2),
  ("runDebuggerTests", debuggerTests),
  ("runDebuggerEvaluationTests", debuggerEvaluationTests),
  ("runScalacTests", scalacTests),
  ("runTypeInferenceTests", typecheckerTests),
  ("runTestingSupportTests", testingSupportTests),
  ("runTextToTextTests", textToTextTests),
  ("runWorksheetEvaluationTests", worksheetEvaluationTests),
  ("runHighlightingTests", highlightingTests),
  ("runBundleGroupingTests", bundleGroupingTests)
).map((runRegularTestCategoryCommand _).tupled)

// Special categories commands NightlyTests and FlakyTests

def runSpecialTestCategoryCommand(name: String, displayName: String, category: String): Command = {
  val catSeq = Seq(category)
  runTestCategoryCommand(
    name = name,
    description = s"Run the $displayName test category",
    includeCategories = catSeq,
    excludeCategories = specialCategories.diff(catSeq),
    selection = TestClassSelection.All
  )
}

Global / commands ++= Seq(
  ("runNightlyTests", "NightlyTests", randomTypingTests),
  ("runFlakyTests", "FlakyTests", flakyTests),
  ("runSemanticTests", "SemanticTests", semanticTestsCategory),
  ("runProjectHighlightingTests", "ProjectHighlightingTests", projectHighlightingTests)
).map((runSpecialTestCategoryCommand _).tupled)

lazy val categoriesToExclude = List(
  fileSetTests,
  compilationTestsZinc,
  compilationTestsIDEA,
  compilerHighlightingTests,
  completionTests,
  editorTests,
  slowTests,
  slowTests2,
  debuggerTests,
  debuggerEvaluationTests,
  scalacTests,
  typecheckerTests,
  testingSupportTests,
  textToTextTests,
  highlightingTests,
  worksheetEvaluationTests
) ++ specialCategories

def runFastTestsCommand(name: String, selection: TestClassSelection): Command = runTestCategoryCommand(
  name = name,
  description = "",
  includeCategories = Seq.empty,
  excludeCategories = categoriesToExclude,
  selection = selection
)

Global / commands ++= Seq(
  ("runFastTests", TestClassSelection.All),
  ("runFastTestsComIntelliJ", TestClassSelection.Matching("com.intellij.*")),
  ("runFastTestsOrgJetbrains", TestClassSelection.Matching("org.jetbrains.*")),
  ("runFastTestsScala", TestClassSelection.Matching("scala.*"))
).map((runFastTestsCommand _).tupled)

// Scalatest finders tests command definitions.
addCommandAlias("runScalatestFindersTests-2", "scalatest-finders-tests-2/test")
addCommandAlias("runScalatestFindersTests-3_0", "scalatest-finders-tests-3_0/test")
addCommandAlias("runScalatestFindersTests-3_2", "scalatest-finders-tests-3_2/test")
addCommandAlias("runScalatestFindersTests", "runScalatestFindersTests-2; runScalatestFindersTests-3_0; runScalatestFindersTests-3_2")

// Compiler plugin tests command definitions.
addCommandAlias("runCompilerPluginTests-2_12", "compiler-plugin-2_12/testOnly -- -v -s -a +c +q")
addCommandAlias("runCompilerPluginTests-2_13", "compiler-plugin-2_13/testOnly -- -v -s -a +c +q")
addCommandAlias("runCompilerPluginTests-3_3", "compiler-plugin-3_3/testOnly -- -v -s -a +c +q")
addCommandAlias("runCompilerPluginTests", "runCompilerPluginTests-2_12; runCompilerPluginTests-2_13; runCompilerPluginTests-3_3; runScalatestFindersTests")

// Tests that run in separate projects outside the main plugin test run.
addCommandAlias("runStandaloneTestsCommunity", "runCompilerPluginTests")

// Keep this class selection aligned with the BundleGroupingTests category.
addCommandAlias(
  "runBundleGroupingTestsStandaloneCommunity",
  "community-meta-tests-standalone / Test / testOnly org.jetbrains.plugins.scala.internal.bundle.ScalaBundleGroupingTest"
)
