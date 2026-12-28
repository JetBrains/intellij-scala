package org.jetbrains.plugins.scala.project

import com.intellij.concurrency.ConcurrentCollectionFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.CoroutinesKt.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileTypes.{FileTypeEvent, FileTypeListener, FileTypeManager}
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.{ModuleRootEvent, ModuleRootListener}
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.{VFileEvent, VFileMoveEvent, VFilePropertyChangeEvent}
import com.intellij.openapi.vfs.{VfsUtilCore, VirtualFile, VirtualFileCustomDataProvider, VirtualFileManager}
import kotlin.coroutines.Continuation
import kotlin.jvm.functions.{Function0, Function2}
import kotlin.reflect.KType
import kotlinx.coroutines.flow.{Flow, FlowKt, StateFlowKt}
import kotlinx.serialization.json.JsonObject
import org.jetbrains.plugins.scala.ScalaFileType

import java.util.concurrent.atomic.AtomicLong
import scala.jdk.CollectionConverters._

/**
 * Sends [[ScalaFileFeatures]] of `.scala` files to the frontend in split mode, so that the frontend lexes, parses and
 * highlights them with the module's Scala features instead of the defaults of the file's language.
 * (Worksheets, sbt files and Play templates take their features from elsewhere, see SCL-26609.)
 *
 * The platform collects the values while the file's document is synchronized with a client.
 * Like `JavaLangLevelVirtualFileCustomDataProvider`, it sends the current value, and then the new value (if it changed)
 * when the compiler settings, pushed file properties or module ownership change.
 *
 * @see [[ScalaFileFeaturesSync]]
 */
final class ScalaFileFeaturesDataProvider extends VirtualFileCustomDataProvider[JsonObject] {

  override def getId: String = ScalaFileFeaturesSync.Id

  override def getDataType: KType = ScalaFileFeaturesSync.DataType

  override def getValues(project: Project, virtualFile: VirtualFile): Flow[JsonObject] = {
    val changes = project.getService(classOf[ScalaFileFeaturesDataProvider.FileChanges]).watch(virtualFile)
    val computeOnChange = new Function2[java.lang.Long, Continuation[? >: JsonObject], AnyRef] {
      override def invoke(revision: java.lang.Long, continuation: Continuation[? >: JsonObject]): AnyRef =
        readAction(new Function0[JsonObject] {
          override def invoke(): JsonObject =
            if (changes.checkFileType()) computeValue(project, virtualFile)
            else ScalaFileFeaturesDataProvider.EmptyPayload
        }, continuation)
    }
    FlowKt.distinctUntilChanged(FlowKt.map[java.lang.Long, JsonObject](changes.revisions, computeOnChange))
  }

  private def computeValue(project: Project, virtualFile: VirtualFile): JsonObject = {
    val psiFile =
      if (project.isDisposed) null
      else VirtualFileCustomDataProvider.Companion.getPsiFileSafe(virtualFile, project)
    val data =
      if (psiFile == null) ScalaFileFeaturesSync.Data.Empty
      else ScalaFileFeaturesSync.Data(ScalaFileFeatures.instance.features(psiFile).map(_.onlyParsingFeatures))
    data.toJson
  }
}

private object ScalaFileFeaturesDataProvider {
  private val EmptyPayload = ScalaFileFeaturesSync.Data.Empty.toJson

  private final class WatchedFile(val file: VirtualFile) {
    val revisions = StateFlowKt.MutableStateFlow(java.lang.Long.valueOf(0L))
    @volatile private var scalaFile = false

    def isScalaFile: Boolean = scalaFile

    def checkFileType(): Boolean = {
      scalaFile = file.isValid && file.getFileType == ScalaFileType.INSTANCE
      scalaFile
    }
  }

  /** Share subscriptions across the project's synchronized documents. Each collected flow holds its watch alive. */
  @Service(Array(Service.Level.PROJECT))
  private final class FileChanges(project: Project) extends Disposable
    with ScalaFileFeaturesListener with ModuleRootListener with BulkFileListenerBackgroundable with FileTypeListener {

    private val files = ConcurrentCollectionFactory.createConcurrentWeakKeyWeakValueMap[VirtualFile, WatchedFile]()
    private val revision = new AtomicLong()
    private val connection = project.getMessageBus.connect(this)
    connection.subscribe(ScalaFileFeaturesListener.Topic, this)
    connection.subscribe(ModuleRootListener.TOPIC, this)
    connection.subscribe(VirtualFileManager.VFS_CHANGES_BG, this)
    connection.subscribe(FileTypeManager.TOPIC, this)

    def watch(file: VirtualFile): WatchedFile =
      files.computeIfAbsent(file, new WatchedFile(_))

    private def changed(watched: WatchedFile): Unit =
      watched.revisions.setValue(revision.incrementAndGet())

    override def pushedFeaturesChanged(file: VirtualFile): Unit =
      Option(files.get(file)).foreach(changed)

    override def compilerSettingsChanged(): Unit =
      files.values().asScala.iterator.filter(_.isScalaFile).foreach(changed)

    override def rootsChanged(event: ModuleRootEvent): Unit = compilerSettingsChanged()

    override def fileTypesChanged(event: FileTypeEvent): Unit = files.values().forEach(changed)

    override def after(events: java.util.List[? <: VFileEvent]): Unit =
      events.asScala.foreach {
        case rename: VFilePropertyChangeEvent if rename.isRename =>
          Option(files.get(rename.getFile)).foreach(changed)
        case move: VFileMoveEvent if move.getFile.isDirectory =>
          files.values().forEach { watched =>
            if (watched.isScalaFile && VfsUtilCore.isAncestor(move.getFile, watched.file, false)) changed(watched)
          }
        case move: VFileMoveEvent => Option(files.get(move.getFile)).foreach(changed)
        case _ =>
      }

    override def dispose(): Unit = ()
  }
}
