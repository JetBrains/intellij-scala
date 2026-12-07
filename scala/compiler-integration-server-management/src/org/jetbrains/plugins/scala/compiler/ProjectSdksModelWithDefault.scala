package org.jetbrains.plugins.scala.compiler

import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.impl.ProjectJdkImpl
import com.intellij.openapi.projectRoots.{JavaSdk, ProjectJdkTable, Sdk}
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel
import com.intellij.openapi.util.Disposer
import org.jetbrains.plugins.scala.settings.ScalaCompileServerSettings

import scala.jdk.CollectionConverters.*

private class ProjectSdksModelWithDefault extends ProjectSdksModel {
  class DefaultSdk(homePath: String, versionString: String)
    extends ProjectJdkImpl("Recommended JDK", JavaSdk.getInstance(), homePath, versionString) {

    override def clone(): ProjectJdkImpl = new DefaultSdk(homePath, versionString)
  }


  override def reset(project: Project): Unit = {
    super.reset(project)
    val sdk = CompileServerLauncher.defaultSdk(project)
    val defaultSdk = new DefaultSdk(sdk.getHomePath, sdk.getVersionString)
    addSdk(defaultSdk)
  }

  /**
   * Like `ProjectSdksModel.disposeUIResources`, which disposes the editable copies of the SDKs, with two differences:
   *  - The copy of a JDK added from the combo box is kept: `SdkUtils.addJdkIfNotExists` registers that copy itself
   *    in [[ProjectJdkTable]], so the IDE uses it now.
   *  - The original [[DefaultSdk]] is disposed too: it is not in the table, so nothing else disposes it.
   */
  override def disposeUIResources(): Unit = {
    val sdks = getProjectSdks
    val jdksInTable = ProjectJdkTable.getInstance.getAllJdks
    sdks.values.removeIf(sdk => jdksInTable.exists(_ eq sdk))
    val defaultSdks = sdks.keySet.asScala.collect { case sdk: DefaultSdk => sdk }.toList
    super.disposeUIResources()
    defaultSdks.foreach(Disposer.dispose(_))
  }

  def isDefault(sdk: Sdk): Boolean = sdk.isInstanceOf[DefaultSdk]

  def sdkFrom(settings: ScalaCompileServerSettings): Sdk = {
    if (settings.USE_DEFAULT_SDK) getSdks.find(isDefault).orNull
    else if (settings.COMPILE_SERVER_SDK == null) null
    else ProjectJdkTable.getInstance.findJdk(settings.COMPILE_SERVER_SDK)
  }
}
