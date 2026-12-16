package org.jetbrains.plugins.scala.project

import kotlinx.serialization.SerializersKt
import kotlinx.serialization.json.{Json, JsonElementKt, JsonObject}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.project.ScalaFileFeaturesSync.Data
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScalaFileFeaturesSyncTest {

  /** Like the platform, see `BackendVirtualFileExtrasSynchronizer` and `ThinClientVirtualFileExtrasSynchronizer` */
  private def send(data: Data): String =
    Json.Default.encodeToString(SerializersKt.serializer(ScalaFileFeaturesSync.DataType), data.toJson)

  private def receive(payload: String): Data =
    Data.fromJson(Json.Default.decodeFromString(SerializersKt.serializer(ScalaFileFeaturesSync.DataType), payload).asInstanceOf[JsonObject])

  @Test
  def features(): Unit = {
    val allFeatures = Seq(
      ScalaFeatures.defaultScala2,
      ScalaFeatures.defaultScala3,
      ScalaFeatures.`-Xsource:3 in 2.12.15 or 2.13.7`,
      ScalaFeatures.custom(
        ScalaVersion.Latest.Scala_3,
        hasNoIndentFlag = true,
        hasSourceFutureFlag = true,
        hasPreviewFlag = true,
        hasCaptureCheckingEnabled = true,
      ),
    )
    for (data <- Data.Empty +: allFeatures.map(features => Data(Some(features)))) {
      assertEquals(data, receive(send(data)))
    }
  }

  @Test
  def psiContextFeatures(): Unit = {
    val features = ScalaFeatures.defaultScala3
    assertEquals(Data(Some(features)), receive(send(Data(Some(ScalaFeatures.PsiContextFeatures(null, features))))))
  }

  @Test
  def payload(): Unit = {
    val features = ScalaFeatures.defaultScala3
    assertEquals(s"""{"features":${features.serializeToInt}}""", send(Data(Some(features))))
    assertEquals("""{"features":null}""", send(Data.Empty))
  }

  /** E.g. the data was sent by a different version of the plugin */
  @Test
  def lenientDecoding(): Unit = {
    def decode(json: String): Data = Data.fromJson(JsonElementKt.getJsonObject(Json.Default.parseToJsonElement(json)))

    val features = ScalaFeatures.defaultScala3
    assertEquals(Data.Empty, decode("{}"))
    assertEquals(Data(Some(features)), decode(s"""{"features":${features.serializeToInt},"unknown":{"a":1}}"""))
    assertEquals(Data.Empty, decode("""{"features":"abc"}"""))
    assertEquals(Data.Empty, decode("""{"features":[]}"""))
  }
}
