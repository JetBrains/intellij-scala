[![official JetBrains project](http://jb.gg/badges/official.svg)](https://confluence.jetbrains.com/display/ALL/JetBrains+on+GitHub)
[![Pull Request Build & Test](https://github.com/JetBrains/intellij-scala/actions/workflows/build.yml/badge.svg)](https://github.com/JetBrains/intellij-scala/actions/workflows/build.yml)
[![Discord](https://badgen.net/badge/icon/discord?icon=discord&label)](https://discord.gg/aUKpZzeHCK)

# Scala Plugin for IntelliJ IDEA

The plugin adds support for the Scala language to [IntelliJ IDEA](https://www.jetbrains.com/idea/). \
It enables multiple features such as:
 - Coding assistance (highlighting, completion, formatting, refactorings, code inspection etc.)
 - Navigation, search, information about types and implicits
 - Integration with build tools: SBT, Maven, Gradle, BSP
 - Testing frameworks support (ScalaTest, MUnit, Specs2, uTest)
 - Scala debugger and worksheets
 - And many more!

(note that HOCON support was moved to a [separate plugin](https://plugins.jetbrains.com/plugin/10481-hocon))

## General information

- [The landing page for Scala Plugin](https://www.jetbrains.com/scala/)

- [Scala Plugin at JetBrains Marketplace](https://plugins.jetbrains.com/plugin/1347-scala)

- For release notes and articles about new features, please visit our [blog](https://blog.jetbrains.com/scala/)

- For more detailed information about how to use this plugin and its features, please
  use [IntelliJ IDEA online help](https://www.jetbrains.com/idea/help/scala.html)

### Social media

- If you have any question about the Scala plugin, we'd be glad to answer it in our 
[discord channel](https://discord.gg/aUKpZzeHCK)

- You can also follow us on [X/Twitter](https://x.com/IntelliJScala) and [BlueSky](https://bsky.app/profile/scala.intellijidea.com)

### Reporting issues
If you found a bug, please report it on our [issue tracker](https://youtrack.jetbrains.com/issues/SCL#newissue)

### Contributing
Please see [CONTRIBUTING.md](CONTRIBUTING.md)

## Setting up the project

### Prerequisites
In order to take part in Scala plugin development, you need:

1. IntelliJ IDEA 2022.3 or higher with a compatible version of Scala plugin
2. The JDK specified in the [shared build prerequisites](docs/building.md#jdk)
3. (optional but **recommended**) \
   Enable [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html) in IDEA to get access to helpful internal actions and debug information

### Setup

1. Clone this repository to your computer

  ```
  $ git clone https://github.com/JetBrains/intellij-scala.git
  ```

2. Open IntelliJ IDEA. From the Welcome screen or `File` menu, click `Open`, and point to
the directory where you cloned the Scala plugin sources. It will be automatically imported as a sbt project.

3. In the next step, select the JDK from the [shared build prerequisites](docs/building.md#jdk) as project JDK
   (create it from an installed JDK if necessary).

4. Select the `scalaCommunity` run configuration and select the `Run` or `Debug` button to build and start a
development version of IDEA with the Scala plugin.

## Running the Plugin

### Debugging mode

The easiest way to try your changes is typically to launch the `scalaCommunity` run configuration which is created
when you set up the project as described above.
Under the hood it will launch IntelliJ IDEA with pre-installed Scala Plugin, built from sources.

### As a standalone plugin

To run and distribute a modified version of the plugin in a regular IntelliJ instance, you need to package it.

1. on the sbt shell, run `packageArtifactZip`. This will output the generated plugin zip location
   (typically into `<project directory>/target/scala-plugin.zip`).
2. In IntelliJ, open Preferences, section Plugins, choose "Install plugin from disk..." and navigate to the scala-plugin.zip
3. Restart IntelliJ

## Running the Tests

Before running tests, follow the [shared build guidance](docs/building.md) for prerequisites, build roots,
project selection, and sbt session behavior.

For message bundle checks and fixes, see the [bundle grouping and normalization guide](docs/bundle-sorting.md).

The sbt `test` and `testOnly` tasks automatically package the plugin as needed.
Category commands such as `runFastTests` and `runTypeInferenceTests` use
`testOnly`, so a separate `packageArtifact` command is not required before
these test commands.

To run the fast-test category in the sbt shell:

    > runFastTests

The "fast tests" can take over an hour. To get a quick feedback on project health, run only the type inference tests:

    > runTypeInferenceTests

### Running a single test / test class with testOnly
Ordinary plugin platform tests use the main project's combined test classpath.
Run `testOnly <test name>` from the main project selected above, without a
subproject prefix. Specialized test commands, such as the compiler-plugin
test aliases, use their own project scopes.

For example:

    > testOnly org.jetbrains.plugins.scala.annotator.Scala3HighlightingTestsMix

After a run, check that the intended tests actually executed. A command can
finish successfully with zero tests when its selector matches nothing.

### GitHub Actions build

The pull-request workflow runs for changes targeting supported release branches. It builds the
Community sources and runs the JUnit 5 bundle, typechecker, and fast-test tiers. The full test
suite isn't run to avoid really long build times.
Maintainers can also dispatch those checks manually for a selected branch; they are not triggered
by direct pushes.

The nightly inspection-sanity workflow runs daily only after a recent default-branch change, or
when started manually. It builds the Community sources and runs `GeneralInspectionSanityTest`; it
does not repeat the pull-request or full test suite.

The pull-request workflow installs older test JDKs alongside the
[required build JDK](docs/building.md#jdk), which is the final JDK entry and
the `JAVA_HOME` used to run sbt. The nightly workflow uses the same build JDK.
`GitHubWorkflowPolicyTest` in `ultimate-meta-tests-standalone` keeps these
defaults aligned with this project's JDK requirement. The test is not available
in the Community repository mirrored to GitHub; it runs as part of the Ultimate
repository's regular test suite.

## Common problems
1. **Error `object BuildInfo is already defined ...` during compilation of the project** \
   BuildInfo is an sbt plugin that exposes some of the sbt build metadata to the main project. We use it to forward some dependencies versions from the build sources to main project sources. Sometimes during import this generated source root is added to the `bsp` and `sbt-impl` modules multiple times. Make sure it's only included once by removing duplicates. This can be done in `File > Project Structure...`.

2. **Can't browse IntelliJ Platform sources** \
   When loading Scala Plugin project in sbt, the IntelliJ platform is downloaded to `<home>/.ScalaPluginIC/sdk/<sdk version>/`.
   IntelliJ platform sources should be automatically attached after project has been imported and indices have been built. \
   However, sometimes this doesn't happen and the sources are not attached. As a result you see decompiled code when opening a Platform API class. \
   **Solution:** \
   Invoke "Attach Intellij Sources" action (you need to enable [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html) to access this action
3. After building the project you see git local changes in `ImportsPanel.java` (or similar files). All `IdeBorderFactory.PlainSmallWithIndent` are replaced with `BorderFactory` \
**Solution**: enable [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html). \
UI Designer uses different border class in internal mode, see `com.intellij.uiDesigner.make.FormSourceCodeGenerator#borderFactoryClassName`
4. **Unexpected local git changes in `uiDesigner.xml` or other files in .idea directory** \
      It may happen due to disable [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html) or by enabling it after/during setup. \
      The solution to this problem might be to revert these changes, enable [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html) (if it has not already been done) and restart IntelliJ.
5. **The Scala plugin is not loaded when running the `scalaCommunity` / `scalaUltimate` Run Configuration.**\
  Unfortunately, there can be multiple reasons for this, like an improperly packaged plugin which cannot be loaded by IDEA at runtime. Check the list of project modules in `File > Project Structure...` and make sure that they don't have a name that starts with `scala.<module name>` (e.g. `scala.structure-view`). This is a bug in the sbt import process. If there are modules like this, then remove all modules from the project (in the same Project Structure window) and reimport the project `<sbt tab> > Reload All sbt Projects`.
  **TLDR**:
   1. Open `File | Project Structure`
   2. Select "Modules"
   3. Remove all modules except `-build` modules (they have special icon with sbt) and except root modules like (scalaCommunity or scalaUltimate)
   4. Click "Ok"
   5. Remove `target` directory in the project root (the one that contains `plugin/Scala` directory)
   6. Reload the project structure
   7. It should be fixed now! Run the main run configuration (`scalaCommunity` or `scalaUltimate`)

## Improving performance
- **Ensure there's enough memory** \
  To view the current memory usage, right-click the status bar and enable *Memory Indicator* (or *Find Action* "CPU and Memory Live Charts"). If necessary, use *Help | Change Memory Settings* to increase the maximum heap size.
- **Make code highlighting-friendly** \
  In the same way code has runtime performance, code has compile-time performance. "The laws of highlighting," just as the laws of physics, are real and should be respected for highlighting to be efficient. Please see the guidelines for [how to make code highlighting-friendly](https://blog.jetbrains.com/scala/2026/05/07/how-to-make-code-highlighting-friendly/).
- **Try *Incremental Highlighting*** \
  When using the *Built-in* highlighting, you can enable *Settings | Languages | Scala | Editor | Highlighting Mode | Incremental* to [highlight only what's visible](https://blog.jetbrains.com/scala/2026/04/21/incremental-highlighting/). (Double-press `Esc` to analyze the entire file.) This helps reduce CPU, RAM, and battery use, especially in large complex files, and also increase responsiveness.
- **Use *Compiler* highlighting without inspections** \
  Using *Settings | Languages | Scala | Editor | Highlighting Mode: Compiler* helps with false errors in complex code, but in normal cases it's usually slower and consumes more resources. However, if you also *Disable built-in inspections*, this can help with CPU, RAM, and battery use in cases challenging for the built-in type inference.
- **Use *Built-in* highlighting if the code doesn't compile** \
  If the code doesn't compile cleanly, the *Compiler* highlighting is particularly inefficient. In such a case, try the *Built-in* highlighting, possibly with *Incremental* highlighting. (If there are false positives, you can disable the *Type-aware* option.)
- **Capture CPU and memory snapshots** \
  Sometimes, performance issues are inherent and depend on the code. Other times, the cause is an inefficiency in the algorithms. Follow the guidelines for [reporting performance problems](https://intellij-support.jetbrains.com/hc/en-us/articles/207241235-Reporting-performance-problems) to capture CPU and memory snapshots and post them to the [issue tracker](https://youtrack.jetbrains.com/issues/SCL#newissue), which can help us diagnose and fix the issue.
- **Profile the plugin** \
  You can use a Java profiler, such as YourKit. Besides, there is a "Scala plugin profiler" tool window to track invocations of methods with `@Cached*` or `@Measure` annotations (from `org.jetbrains.plugins.scala.macroAnnotations` package) in real time. The tool window is available in [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html) or if `-Dinternal.profiler.tracing=true` is passed to IDEA using [custom VM options](https://www.jetbrains.com/help/idea/tuning-the-ide.html#procedure-jvm-options)
- **Get in touch** \
  If you have any questions, we'd be glad to answer them in the [Scala plugin discord channel](https://discord.gg/aUKpZzeHCK).

## Other
### Generating test coverage reports

You might want to generate a test coverage report for a given package. It can be done by running for example the following:
```
sbt "project scala-impl;set coverageEnabled := true;project scalaCommunity;testOnly org.jetbrains.plugins.scala.codeInspection.declarationRedundancy.*;scala-impl/coverageReport"
```
Close to the very tail of the output of this command you will find a line that gives you the location of the generated report, for example:
```
[info] Written HTML coverage report [/Users/alice/intellij-scala/scala/scala-impl/target/scala-2.13/scoverage-report/index.html]
```
Note that in order to continue working from IntelliJ IDEA again you need to perform Build > Rebuild Project.

### Lexers and parsers

See [our dedicated lexer/parser README](./scala/scala-impl/src/org/jetbrains/plugins/scala/lang/README.md).
