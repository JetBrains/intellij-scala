package org.jetbrains.bsp.protocol.session

import ch.epfl.scala.bsp4j.{BspConnectionDetails, BuildClientCapabilities, InitializeBuildParams}
import com.google.gson.{Gson, JsonArray, JsonObject}
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import org.jetbrains.bsp.*
import org.jetbrains.bsp.protocol.BspConnectionConfig
import org.jetbrains.bsp.protocol.session.BspSession.Builder
import org.jetbrains.bsp.settings.BspProjectSettings
import org.jetbrains.bsp.settings.BspProjectSettings.BspServerConfig
import org.jetbrains.plugins.scala.build.BuildReporter
import org.jetbrains.plugins.scala.components.ScalaPluginVersionVerifier

import java.net.URI
import java.nio.file.Path
import scala.jdk.CollectionConverters.*

object BspServerConnector {
  sealed abstract class BspConnectionMethod
  /** The file and connection details selected when the IDE launches a BSP process. */
  final case class ProcessBsp(file: Path, details: BspConnectionDetails) extends BspConnectionMethod

  case class BspCapabilities(languageIds: List[String])

  /**
   * Chooses how to launch the BSP server of the workspace for the configured server.
   * In AutoConfig, the connection files of the workspace come first, then Bloop.
   *
   * @param project the open project of the workspace. Bloop uses its JDK.
   */
  private[protocol] def forConfig(
    base: Path,
    serverConfig: BspServerConfig,
    project: Option[Project]
  )(using EelDescriptor): Either[BspError, BspServerConnector] = {
    val bloopEnabled = BspUtil.bloopConfigDir(base).isDefined

    // TODO supported languages should be extendable
    val supportedLanguages = List("scala","java")
    val capabilities = BspCapabilities(supportedLanguages)
    val compilerOutputDir = BspUtil.compilerOutputDirFromConfig(base)
      .getOrElse(base.resolve("out"))

    serverConfig match {
      case BspProjectSettings.AutoConfig =>
        // only use workspace configs for auto-detection, system configs might not be applicable
        val connectionDetails = BspConnectionConfig.workspaceBspConfigs(base)
        val configuredMethods = connectionDetails.map { case (file, details) => ProcessBsp(file, details) }
        if (connectionDetails.nonEmpty)
          Right(new GenericConnector(base, compilerOutputDir, capabilities, configuredMethods))
        else if (bloopEnabled)
          configureBloopLauncherIfJdkExists(base, project, compilerOutputDir, capabilities)
        else
          Left(BspInvalidAutoConfigError(base))

      case BspProjectSettings.BloopConfig =>
        if (bloopEnabled)
          configureBloopLauncherIfJdkExists(base, project, compilerOutputDir, capabilities)
        else
          Left(BspErrorMessage(s"Bloop is not configured for BSP workspace in $base"))

      case BspProjectSettings.BspConfigFile(path) =>
        BspConnectionConfig.readConnectionFile(path)(using new Gson)
          .map { details =>
            val method = ProcessBsp(path, details)
            new GenericConnector(base, compilerOutputDir, capabilities, List(method))
          }.toEither.left
          .map(cause => BspConnectionFileError(path, cause))
    }
  }

  /** Returns the Bloop launcher for the local or remote machine, or an error if the project has no JDK. */
  private def configureBloopLauncherIfJdkExists(
    base: Path,
    project: Option[Project],
    compilerOutputDir: Path,
    capabilities: BspCapabilities
  )(using eelDescriptor: EelDescriptor): Either[BspError, BloopLauncherConnectorBase] =
    BspJdkUtil.findOrCreateBestJdkForProject(project, eelDescriptor) match {
      case Some(jdk) =>
        val connector =
          if eelDescriptor == LocalEelDescriptor.INSTANCE then
            BloopLocalLauncherConnector(base, compilerOutputDir, capabilities, jdk)
          else
            BloopRemoteLauncherConnector(base, compilerOutputDir, capabilities, jdk, eelDescriptor)
        Right(connector)
      case None => Left(BspNoJdkConfiguredError)
    }

  private[session] def createInitializeBuildParams(rootUri: URI, compilerOutput: URI, capabilities: BspCapabilities) = {
    val buildClientCapabilities = new BuildClientCapabilities(capabilities.languageIds.asJava)
    val pluginVersion = ScalaPluginVersionVerifier.getPluginVersion.map(_.presentation).getOrElse("N/A")
    val dataJson = new JsonObject()
    dataJson.addProperty("clientClassesRootDir", compilerOutput.toString)
    dataJson.add("supportedScalaVersions", new JsonArray()) // shouldn't need this, but bloop may not parse the data correctly otherwise
    val initializeBuildParams = new InitializeBuildParams("IntelliJ-BSP", pluginVersion, "2.0", rootUri.toString, buildClientCapabilities)
    initializeBuildParams.setData(dataJson)

    initializeBuildParams
  }
}

abstract class BspServerConnector {
  /**
    * Connect to a bsp server with one of the given methods.
    * @return a BspError if no compatible method is found.
    */
  def connect(using reporter: BuildReporter, indicator: Option[ProgressIndicator]): Either[BspError, Builder]
}

