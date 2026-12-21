package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.impl.ClassesTreeStructureProvider
import com.intellij.ide.projectView.impl.ClassesTreeStructureProvider.PsiClassOwnerTreeNode
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.projectView.BaseProjectViewTestCase
import com.intellij.testFramework.{IndexingTestUtil, PlatformTestUtil}
import org.jetbrains.plugins.scala.{ScalaVersion, SlowTests2}
import org.jetbrains.plugins.scala.base.ScalaSdkOwner
import org.jetbrains.plugins.scala.base.libraryLoaders.{LibraryLoader, ScalaSDKLoader}
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.util.TestUtils
import org.junit.Assert.{assertEquals, assertNotNull, assertTrue}
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

import scala.jdk.CollectionConverters._

@RunWith(classOf[JUnit4])
@Category(Array(classOf[SlowTests2]))
//TODO: review projectView subsystem and cover it with more tests
class ScalaProjectViewTest extends BaseProjectViewTestCase with ScalaSdkOwner {

  ////////////////////
  override def getTestDataPath: String = TestUtils.getTestDataPath

  override def getTestPath: String = "/projectView/scala3"
  ////////////////////

  override protected def supportedIn(version: ScalaVersion): Boolean = version == ScalaVersion.Latest.Scala_3

  override def librariesLoaders: Seq[LibraryLoader] = Seq(ScalaSDKLoader())

  override def setUp(): Unit = {
    super.setUp()

    setUpLibraries(getModule)

    //add source root, it's required in order project view tests work properly (in order Scala SDK is detected correctly)
    inWriteAction {
      ModuleRootModificationUtil.modifyModel(getModule, model => {
        val contentEntry = model.getContentEntries.head
        contentEntry.addSourceFolder(contentEntry.getFile, false)
        true
      })
    }

    IndexingTestUtil.waitUntilIndexesAreReady(getProject)
  }

  @Test
  def fileIcons(): Unit = {
    assertStructureEqual(
      getContentDirectory,
      """PsiDirectory: fileIcons
        | PsiDirectory: mix
        |  ScalaFile: ClassAndAnotherClass.scala
        |  ScalaFile: ClassAndAnotherFun.scala
        |  ScalaFile: ClassAndAnotherTrait.scala
        |  ScalaFile: Companions_WithOtherTopLevelDefinitions.scala
        |  ScalaFile: Companions_WithOtherTypeDefinitions.scala
        |  ScalaFile: SingleClassInFile_DifferentFileName.scala
        |  ScalaFile: singleTopLevelFunction.scala
        |  ScalaFile: singleTopLevelType.scala
        |  ScalaFile: singleTopLevelValue.scala
        | PsiDirectory: well_defined_entities
        |  ScalaFile: Companions_TypeAliasWithObject.scala
        |  ScTypeAliasDeclaration: SingleAbstractTypeInFile
        |  ScTypeAliasDefinition: SingleOpaqueTypeInFile
        |  ScalaCompanionsFileNode: class Companions_ClassWithObject
        |  ScalaCompanionsFileNode: enum Companions_EnumWithObject
        |  ScalaCompanionsFileNode: trait Companions_TraitWithObject
        |  ScalaCompanionsFileNode: type Companions_AbstractTypeWithObject
        |  ScalaCompanionsFileNode: type Companions_OpaqueTypeWithObject
        |  SingleCaseClassInFile
        |  SingleCaseObjectInFile
        |  SingleClassInFile
        |  SingleEnumInFile
        |  SingleObjectInFile
        |  SingleTraitInFile
        |  ScalaFile: SingleTypeAliasInFile.scala
        |""".stripMargin,
      100
    )
  }

  @Test
  def noRecursiveNesting(): Unit = {
    val (javaProvider, scalaProvider) = javaAndScalaProviders()
    val contentRoot = new PsiDirectoryNode(getProject, getContentDirectory, myStructure)

    // With the registered order, Scala controls the file presentation.
    myStructure.setShowMembers(false)
    assertTreeRows(
      contentRoot,
      """PsiDirectory: noRecursiveNesting
        | KafkaBuffer
        | ScalaCompanionsFileNode: trait Decoder
        | ScalaFile: ClusterMetadata.scala""".stripMargin
    )

    myStructure.setShowMembers(true)
    assertVisibleFileMembers(contentRoot)

    // Run Java last to recreate the file wrappers that could nest a Scala file under itself.
    myStructure.setProviders(scalaProvider, javaProvider)
    myStructure.setShowMembers(false)
    assertJavaFileNodeIsLeaf(contentRoot, "Decoder.scala")
    assertJavaFileNodeIsLeaf(contentRoot, "ClusterMetadata.scala")

    myStructure.setShowMembers(true)
    assertVisibleFileMembers(contentRoot)
  }

  private def javaAndScalaProviders(): (TreeStructureProvider, TreeStructureProvider) = {
    val providers = myStructure.getProviders.asScala.toSeq
    val javaIndex = providers.indexWhere(_.isInstanceOf[ClassesTreeStructureProvider])
    val scalaIndex = providers.indexWhere(_.isInstanceOf[ScalaTreeStructureProvider])
    assertTrue(
      s"Scala must run after Java in the Project View. Providers: ${providers.map(_.getClass.getSimpleName).mkString(", ")}",
      javaIndex >= 0 && scalaIndex > javaIndex
    )
    (providers(javaIndex), providers(scalaIndex))
  }

  private def assertTreeRows(root: Node, expected: String): Unit = {
    // The first extra row is enough to fail the comparison, even when the tree has a cycle.
    val maxRowCount = expected.linesIterator.size + 1
    val actual = PlatformTestUtil.print(
      myStructure, root, 0, PlatformTestUtil.createComparator(myPrintInfo), maxRowCount, ' ', myPrintInfo
    )
    assertEquals(expected, actual.toString.trim)
  }

  private def assertJavaFileNodeIsLeaf(parent: Node, fileName: String): Unit = {
    val node = fileNode(parent, fileName)
    assertTrue(s"Expected Java to wrap $fileName", node.isInstanceOf[PsiClassOwnerTreeNode])
    assertEquals(s"$fileName should be a leaf when members are hidden", Seq.empty[String], childNames(node))
  }

  private def assertVisibleFileMembers(contentRoot: Node): Unit = {
    assertEquals("Decoder.scala members", Seq("Decoder", "Decoder"), childNames(fileNode(contentRoot, "Decoder.scala")))
    assertEquals(
      "ClusterMetadata.scala members",
      Seq("ClusterMetadata", "PartitionMetadata", "TopicMetadata"),
      childNames(fileNode(contentRoot, "ClusterMetadata.scala"))
    )
  }

  private def fileNode(parent: Node, fileName: String): Node = {
    val file = getContentDirectory.findFile(fileName)
    assertNotNull(s"Missing fixture file $fileName", file)
    val nodes = childNodes(parent).filter(_.getValue == file)
    assertEquals(s"Expected a single node for $fileName", 1, nodes.size)
    nodes.head
  }

  private def childNodes(parent: Node): Seq[Node] =
    myStructure.getChildElements(parent).map(_.asInstanceOf[Node]).toSeq

  private def childNames(parent: Node): Seq[String] =
    childNodes(parent).map(_.toTestString(myPrintInfo)).sorted
}
