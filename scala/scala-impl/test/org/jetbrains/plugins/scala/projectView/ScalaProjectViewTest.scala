package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.impl.nodes.{ProjectViewProjectNode, PsiDirectoryNode}
import com.intellij.ide.util.treeView.{AbstractTreeNode, AbstractTreeStructure}
import com.intellij.openapi.roots.{ModuleRootManager, ModuleRootModificationUtil}
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.projectView.BaseProjectViewTestCase
import com.intellij.psi.{PsiDirectory, PsiFile}
import com.intellij.testFramework.IndexingTestUtil
import org.jetbrains.plugins.scala.{ScalaVersion, SlowTests2}
import org.jetbrains.plugins.scala.base.ScalaSdkOwner
import org.jetbrains.plugins.scala.base.libraryLoaders.{LibraryLoader, ScalaSDKLoader}
import org.jetbrains.plugins.scala.extensions.{IterableOnceExt, inWriteAction}
import org.jetbrains.plugins.scala.util.TestUtils
import org.junit.Assert.{assertEquals, fail}
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

import scala.jdk.CollectionConverters.CollectionHasAsScala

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
    val structure = super.getProjectTreeStructure

    val rootNode = structure.getRootElement.asInstanceOf[ProjectViewProjectNode]
    val rootChildren = rootNode.getChildren.asScala.toSeq

    //there should be two children in the root - sources and "external libraries"
    val contentRootNode = rootChildren.iterator.findByType[PsiDirectoryNode] match {
      case Some(dir) if ModuleRootManager.getInstance(getModule).getContentRoots.contains(dir.getValue.getVirtualFile) =>
        dir
      case _ =>
        fail(
          s"""Can't find content root node. Available nodes:
             |${rootChildren.map(_.toTestString(null)).mkString("\n")}""".stripMargin
        ).asInstanceOf[Nothing]
    }

    assertStructureEqual(
      contentRootNode.getValue,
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
    val structure = super.getProjectTreeStructure
    structure.setShowMembers(false)
    val contentRoot = contentRootOf(structure)

    assertEquals(
      Seq(
        "KafkaBuffer",
        "ScalaCompanionsFileNode: trait Decoder",
        "ScalaFile: ClusterMetadata.scala"
      ).sorted.mkString("\n"),
      childNodes(structure, contentRoot).map(_.toTestString(null)).sorted.mkString("\n")
    )
    assertNoProjectViewCycle(structure, contentRoot)
    childNodes(structure, contentRoot).foreach { child =>
      assertEquals(s"${child.toTestString(null)} should be a leaf when members are hidden", 0, childNodes(structure, child).size)
    }

    structure.setShowMembers(true)
    assertNoProjectViewCycle(structure, contentRoot)
    val byText = childNodes(structure, contentRoot).map(node => node.toTestString(null) -> node).toMap

    val decoder = byText.getOrElse("ScalaFile: Decoder.scala", fail("Decoder.scala was not a file node with members shown").asInstanceOf[Nothing])
    assertEquals(Seq("Decoder", "Decoder"), childNodes(structure, decoder).map(_.toTestString(null)))

    val cluster = byText.getOrElse("ScalaFile: ClusterMetadata.scala", fail("ClusterMetadata.scala was not a file node").asInstanceOf[Nothing])
    assertEquals(
      Seq("ClusterMetadata", "PartitionMetadata", "TopicMetadata"),
      childNodes(structure, cluster).map(_.toTestString(null)).sorted
    )

    val buffer = byText.getOrElse("KafkaBuffer", fail("KafkaBuffer was not a single type node").asInstanceOf[Nothing])
    assertEquals(0, childNodes(structure, buffer).size)
  }

  private def contentRootOf(structure: AbstractTreeStructure): PsiDirectoryNode = {
    val rootNode = structure.getRootElement.asInstanceOf[ProjectViewProjectNode]
    val rootChildren = childNodes(structure, rootNode)
    rootChildren.iterator.findByType[PsiDirectoryNode] match {
      case Some(dir) if ModuleRootManager.getInstance(getModule).getContentRoots.contains(dir.getValue.getVirtualFile) =>
        dir
      case _ =>
        fail(
          s"""Can't find content root node. Available nodes:
             |${rootChildren.map(_.toTestString(null)).mkString("\n")}""".stripMargin
        ).asInstanceOf[Nothing]
    }
  }

  private def childNodes(structure: AbstractTreeStructure, node: AnyRef): Seq[AbstractTreeNode[_]] =
    structure.getChildElements(node).collect { case child: AbstractTreeNode[_] => child }.toSeq

  private def assertNoProjectViewCycle(structure: AbstractTreeStructure, root: AbstractTreeNode[_]): Unit = {
    def walk(node: AbstractTreeNode[_], ancestors: List[VirtualFile], depth: Int): Unit = {
      if (depth > 12) fail(s"project view deeper than 12 at ${node.toTestString(null)}")
      val text = String.valueOf(node.toTestString(null))
      if (text.contains("$class")) fail(s"synthetic facade in project view: $text")
      val file = node.getValue match {
        case psiFile: PsiFile => Option(psiFile.getVirtualFile)
        case directory: PsiDirectory => Option(directory.getVirtualFile)
        case _ => None
      }
      file.foreach { virtualFile =>
        if (ancestors.contains(virtualFile)) fail(s"virtual file repeats: ${virtualFile.getName} via $text")
      }
      val next = file.fold(ancestors)(_ :: ancestors)
      childNodes(structure, node).foreach(child => walk(child, next, depth + 1))
    }
    walk(root, Nil, 0)
  }
}