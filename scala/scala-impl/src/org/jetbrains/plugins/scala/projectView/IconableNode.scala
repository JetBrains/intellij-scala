package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.treeView.ValidateableNode
import com.intellij.openapi.util.Iconable

/** A Project View node that provides its own icon when its presentation is updated. */
private[projectView] trait IconableNode extends ValidateableNode with Iconable {

  final def setIcon(data: PresentationData): Unit = {
    data.setIcon(getIcon(0))
  }
}
