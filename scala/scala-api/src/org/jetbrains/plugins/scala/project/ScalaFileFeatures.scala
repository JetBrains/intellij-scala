package org.jetbrains.plugins.scala.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiFile
import org.jetbrains.annotations.{ApiStatus, TestOnly}

/**
 * The features that apply to a file: the [[ScalaParsingFeatures]] for lexing, parsing and highlighting,
 * and the [[ScalaFeatures]] for PSI.
 *
 * They come from the project model (the file's module, or what the project model stores for the file's location),
 * which is backend data, so the language layer only knows this interface. Without an implementation (on a frontend in
 * split mode) they are the features the backend sent for the file (see [[ScalaFileFeaturesSync]]); until they arrive,
 * or if the backend sent none, there are no file features, and callers fall back to the features of the file's language.
 */
@ApiStatus.Internal
trait ScalaFileFeatures {
  /**
   * For lexing and parsing: the features of the file's module, or else those stored for the file's location
   * (e.g. for library sources, see `ScalaFeaturePusher`)
   */
  def features(file: PsiFile): Option[ScalaParsingFeatures]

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
      case null    => SyncedFileFeatures
      case service => service
    }

  /**
   * Not a service on the frontend: frontend modules are loaded in the monolith too,
   * where the project model implementation is registered.
   *
   * The backend sends only [[ScalaFileFeatures.features]], so the other features are as without compiler options here
   * (see [[ScalaFeatures.ofParsingFeatures]]).
   */
  private[project] object SyncedFileFeatures extends ScalaFileFeatures {
    override def features(file: PsiFile): Option[ScalaParsingFeatures] =
      ScalaFileFeaturesSync.syncedData(file).flatMap(_.features)

    override def moduleFeatures(file: PsiFile): Option[ScalaFeatures] =
      features(file).map(ScalaFeatures.ofParsingFeatures)
  }
}
