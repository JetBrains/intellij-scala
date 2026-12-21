package org.jetbrains.plugins.scala
package compiler

import com.intellij.openapi.Disposable
import com.intellij.openapi.projectRoots.impl.ProjectJdkImpl
import com.intellij.openapi.projectRoots.{JavaSdk, Sdk}
import com.intellij.openapi.util.{CheckedDisposable, Disposer}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.project.external.SdkUtils
import org.junit.Assert.{assertFalse, assertNotNull, assertTrue}
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

import scala.jdk.CollectionConverters.*

/**
 * Checks what the SDK model of the Scala Compile Server settings page disposes when the page is closed, SCL-26599.
 */
@RunWith(classOf[JUnit4])
class ProjectSdksModelWithDefaultTest extends ScalaLightCodeInsightFixtureTestCase {
  import ProjectSdksModelWithDefaultTest.*

  override protected def supportedIn(version: ScalaVersion): Boolean = version == ScalaVersion.Latest.Scala_3

  @Test
  def disposesTheCopyOfAJdkFromTheTable(): Unit = withDisposedModel { disposal =>
    assertTrue("The copy of a JDK from the table must be disposed", disposal.tableJdkCopy.isDisposed)
    assertFalse("The JDK in the table must not be disposed", disposal.tableJdk.isDisposed)
  }

  @Test
  def keepsTheCopyOfAJdkAddedFromTheComboBox(): Unit = withDisposedModel { disposal =>
    assertFalse("The copy that the combo box registered in the table must not be disposed", disposal.addedJdkCopy.isDisposed)
  }

  @Test
  def disposesTheRecommendedJdk(): Unit = withDisposedModel { disposal =>
    assertTrue("The original of the recommended JDK must be disposed", disposal.defaultSdk.isDisposed)
    assertTrue("The copy of the recommended JDK must be disposed", disposal.defaultSdkCopy.isDisposed)
  }

  @Test
  def isNotInitializedAfterDisposal(): Unit = withDisposedModel { disposal =>
    assertFalse("The next reset must load the SDKs again", disposal.model.isInitialized)
  }

  /**
   * Loads the model with a JDK from the table, adds a JDK the way the combo box does, and disposes the model.
   * Removes both JDKs from the table afterwards.
   */
  private def withDisposedModel(assertions: Disposal => Unit): Unit = {
    val homePath = System.getProperty("java.home")
    val tableJdk = ProjectJdkImpl("SCL-26599 table JDK", JavaSdk.getInstance, homePath, null)
    // The combo box creates such an original for a new JDK; the model keeps it as the key of the editable copy.
    val addedJdk = ProjectJdkImpl("SCL-26599 added JDK", JavaSdk.getInstance, homePath, null)
    val model = ProjectSdksModelWithDefault()
    var addedJdkCopy: Sdk = null
    try {
      SdkUtils.addJdkIfNotExists(tableJdk)
      model.reset(getProject)
      // The model hands its editable copy to the callback, and the callback of the page registers that copy in the table.
      model.doAdd(addedJdk, copy => {
        addedJdkCopy = copy
        SdkUtils.addJdkIfNotExists(copy)
      })
      val (defaultSdk, defaultSdkCopy) = model.getProjectSdks.asScala
        .collectFirst { case (original: model.DefaultSdk, copy) => (original, copy) }
        .getOrElse(throw AssertionError("The model must contain the recommended JDK"))
      val disposal = Disposal(
        tableJdk = tracking(tableJdk, "the JDK in the table"),
        tableJdkCopy = tracking(model.getProjectSdks.get(tableJdk), "the copy of the JDK in the table"),
        addedJdkCopy = tracking(addedJdkCopy, "the copy of the added JDK"),
        defaultSdk = tracking(defaultSdk, "the original of the recommended JDK"),
        defaultSdkCopy = tracking(defaultSdkCopy, "the copy of the recommended JDK"),
        model = model,
      )

      model.disposeUIResources()

      assertions(disposal)
    } finally {
      model.disposeUIResources()
      if addedJdkCopy != null then SdkUtils.removeJdkIfRegistered(addedJdkCopy)
      SdkUtils.removeJdkIfRegistered(tableJdk)
      Disposer.dispose(addedJdk)
    }
  }

}

object ProjectSdksModelWithDefaultTest {
  private final case class Disposal(tableJdk: CheckedDisposable,
                                    tableJdkCopy: CheckedDisposable,
                                    addedJdkCopy: CheckedDisposable,
                                    defaultSdk: CheckedDisposable,
                                    defaultSdkCopy: CheckedDisposable,
                                    model: ProjectSdksModelWithDefault)

  /**
   * A child disposable that is disposed together with `sdk`.
   * `Disposer.isDisposed` is not reliable for this: it forgets disposed objects on some events, e.g., a major GC.
   */
  private def tracking(sdk: Sdk, description: String): CheckedDisposable = {
    assertNotNull(s"Missing $description", sdk)
    val tracker = Disposer.newCheckedDisposable(description)
    Disposer.register(sdk.asInstanceOf[Disposable], tracker)
    tracker
  }
}
