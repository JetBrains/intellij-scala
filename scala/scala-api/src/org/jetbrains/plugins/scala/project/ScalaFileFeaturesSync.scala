package org.jetbrains.plugins.scala.project

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LightVirtualFile
import kotlin.jvm.internal.Reflection
import kotlin.reflect.KType
import kotlinx.serialization.json.{JsonElement, JsonElementKt, JsonNull, JsonObject, JsonPrimitive}
import org.jetbrains.annotations.ApiStatus

import scala.jdk.CollectionConverters._

/**
 * How [[ScalaFileFeatures]] of a file are synchronized from the backend to the frontend in split mode:
 * `ScalaFileFeaturesDataProvider` (a `virtualFileCustomDataProvider` on the backend) sends them,
 * `ScalaFileFeaturesDataConsumer` (a `virtualFileCustomDataConsumer` on the frontend) stores them for that project and file,
 * and [[ScalaFileFeatures.instance]] reads them where there is no project model.
 *
 * The data is sent as a JSON object, see [[Data.toJson]].
 */
@ApiStatus.Internal
object ScalaFileFeaturesSync {

  val Id: String = "virtualFileScalaFeatures"

  /** The platform (de)serializes the data with the serializer of this type */
  def DataType: KType = Reflection.typeOf(classOf[JsonObject])

  /** @param features the [[ScalaFileFeatures.features]] of the file on the backend */
  final case class Data(features: Option[SerializableScalaParsingFeatures]) {
    def toJson: JsonObject = {
      val encoded: JsonElement = features match {
        case Some(f) => JsonElementKt.JsonPrimitive(f.serializeToInt)
        case None    => JsonNull.INSTANCE
      }
      new JsonObject(Map[String, JsonElement](Data.FeaturesKey -> encoded).asJava)
    }
  }

  object Data {
    val Empty: Data = Data(None)

    private val FeaturesKey = "features"

    /** Lenient, for backends of other plugin versions: unknown keys are ignored, missing or invalid values are `None` */
    def fromJson(json: JsonObject): Data = {
      val features = json.get(FeaturesKey) match {
        case p: JsonPrimitive => Option(JsonElementKt.getIntOrNull(p)).map(bits => SerializableScalaParsingFeatures.deserializeFromInt(bits.intValue))
        case _                => None
      }
      Data(features)
    }
  }

  @Service(Array(Service.Level.PROJECT))
  private final class Store {
    val files = ConcurrentCollectionFactory.createConcurrentWeakMap[VirtualFile, Data]()
  }

  /** @return whether the data changed */
  def setSyncedData(project: Project, file: VirtualFile, data: Data): Boolean =
    if (data == Data.Empty) {
      // Keep a cleared entry for an editor that is still loading with the previous features.
      val store = project.getServiceIfCreated(classOf[Store])
      store != null && Option(store.files.replace(file, data)).exists(_ != data)
    } else project.getService(classOf[Store]).files.put(file, data) != data

  def syncedData(project: Project, file: VirtualFile): Option[Data] =
    Option(project.getServiceIfCreated(classOf[Store])).flatMap(store => Option(store.files.get(file)))

  def syncedData(file: PsiFile): Option[Data] =
    Option(file.getOriginalFile.getViewProvider.getVirtualFile)
      .map(originalOfLightFile)
      .flatMap(syncedData(file.getProject, _))

  /** E.g. a copy of the file for completion */
  private def originalOfLightFile(file: VirtualFile): VirtualFile = file match {
    case light: LightVirtualFile if light.getOriginalFile != null => light.getOriginalFile
    case _                                                        => file
  }
}
