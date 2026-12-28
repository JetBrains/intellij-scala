import org.jetbrains.sbtidea.Keys.*
import org.jetbrains.sbtidea.PluginJars
import sbt.*

/**
 * Gives the bundled plugins of the IntelliJ SDK without a version the build number of the IDE.
 *
 * Since IJPL-265275, the installer builds no longer write the version into the descriptor of a bundled plugin:
 * the IDE gives such a plugin its own build number at run time. sbt-idea-plugin uses the descriptor's version as the
 * revision of the plugin's module ID in `intellijPluginJarsClasspath` and `intellijExtraRuntimePluginsJarsInTestsClasspath`,
 * which fails on an empty revision ("Revision cannot be empty").
 *
 * Remove this plugin once sbt-idea-plugin handles bundled plugins without a version itself (SCL-26720).
 */
object BundledPluginVersions extends AutoPlugin {
  override def requires: Plugins = SbtIdeaPluginExtension
  override def trigger: PluginTrigger = allRequirements

  override def projectSettings: Seq[Setting[?]] = Seq(
    intellijPluginJars :=
      withDefaultVersion(intellijPluginJars.value, (ThisBuild / productInfo).value.buildNumber),
    intellijExtraRuntimePluginsJarsInTests :=
      withDefaultVersion(intellijExtraRuntimePluginsJarsInTests.value, (ThisBuild / productInfo).value.buildNumber),
  )

  private def withDefaultVersion(plugins: Seq[PluginJars], buildNumber: String): Seq[PluginJars] =
    plugins.map { jars =>
      if (jars.descriptor.version.trim.nonEmpty) jars
      else jars.copy(descriptor = jars.descriptor.copy(version = buildNumber))
    }
}
