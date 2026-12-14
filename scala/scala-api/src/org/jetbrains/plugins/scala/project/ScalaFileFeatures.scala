package org.jetbrains.plugins.scala.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.{ApiStatus, TestOnly}

/**
 * The [[ScalaFeatures]] that apply to a file, for lexing, parsing and highlighting.
 *
 * They come from the project model (the file's module, or what the project model stores for the file's location),
 * which is backend data, so the language layer only knows this interface. Without an implementation (e.g. on a
 * frontend) there are no file features, and callers fall back to the features of the file's language.
 */
@ApiStatus.Internal
trait ScalaFileFeatures {
  /**
   * For lexing and parsing: the features of the file's module, or else those stored for the file's location
   * (e.g. for library sources, see `ScalaFeaturePusher`)
   */
  def features(file: PsiFile): Option[ScalaFeatures]

  /**
   * For PSI (resolve, types, synthetic elements): the features of the file's module only.
   * The features stored for a location are meant for parsing sources, e.g. they enable capture checking for the
   * sources of any Scala 3 library, so they don't apply here.
   */
  def moduleFeatures(file: PsiFile): Option[ScalaFeatures]
}

object ScalaFileFeatures {

  // TODO: this is a dirty hack to suppress skipping features check in unit tests
  //  ideally we shouldn't check for `isUnitTestMode`, we should fix expected test data in all affected tests
  @TestOnly
  var enableFeaturesCheckInTests = false

  def instance: ScalaFileFeatures =
    ApplicationManager.getApplication.getService(classOf[ScalaFileFeatures]) match {
      case null    => NoFileFeatures
      case service => service
    }

  private object NoFileFeatures extends ScalaFileFeatures {
    override def features(file: PsiFile): Option[ScalaFeatures] = None

    override def moduleFeatures(file: PsiFile): Option[ScalaFeatures] = None
  }
}
