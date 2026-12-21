package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.{ProjectViewNode, TreeStructureProvider}
import com.intellij.ide.projectView.impl.ClassesTreeStructureProvider
import com.intellij.ide.projectView.impl.ClassesTreeStructureProvider.PsiClassOwnerTreeNode
import com.intellij.ide.projectView.impl.ProjectViewFileNestingService
import com.intellij.ide.projectView.impl.ProjectViewFileNestingService.NestingRule
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.projectView.BaseProjectViewTestCase
import com.intellij.psi.PsiElement
import com.intellij.testFramework.{IndexingTestUtil, PlatformTestUtil}
import org.jetbrains.plugins.scala.{ScalaVersion, SlowTests2}
import org.jetbrains.plugins.scala.base.ScalaSdkOwner
import org.jetbrains.plugins.scala.base.libraryLoaders.{LibraryLoader, ScalaSDKLoader}
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.util.TestUtils
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertTrue}
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

import scala.jdk.CollectionConverters._

/** Exercises Scala file presentation, member visibility, and File Nesting in the platform Project View fixture. */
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

  /** Verifies which declarations stand in for their files when Show Members is disabled. */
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

  /**
   * Checks that the registered provider order produces a finite Scala tree and that reversing the providers
   * still keeps Java's file wrappers free of duplicate file nodes and synthetic members.
   */
  @Test
  def noRecursiveNesting(): Unit = {
    val (javaProvider, scalaProvider) = javaAndScalaProviders()
    val contentRoot = new PsiDirectoryNode(getProject, getContentDirectory, myStructure)

    // With the registered order, Scala controls the file presentation.
    myStructure.setShowMembers(false)
    assertTreeRows(
      contentRoot,
      """PsiDirectory: noRecursiveNesting
        | ScalaFile: ClusterMetadata.scala
        | KafkaBuffer
        | ScalaCompanionsFileNode: trait Decoder""".stripMargin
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

  /**
   * Verifies that File Nesting keeps Scala files under each parent node with Show Members both enabled and disabled.
   * The single-class parent uses the rule from [[https://youtrack.jetbrains.com/issue/SCL-20262 SCL-20262]].
   */
  @Test
  def fileNesting(): Unit = {
    val nesting = ProjectViewFileNestingService.getInstance()
    val originalRules = nesting.getRules.asScala.toList.asJava
    nesting.setRules(java.util.List.of(
      new NestingRule("Class.scala", "Trait.scala"),
      new NestingRule(".scala", ".generated.scala")
    ))
    try {
      val contentRoot = new PsiDirectoryNode(getProject, getContentDirectory, myStructure)
      val examples = Seq(
        ("MyClass.scala", "MyTrait.scala", Seq("Inner")),
        ("Companions.scala", "Companions.generated.scala", Seq("Companions", "Companions")),
        ("Multiple.scala", "Multiple.generated.scala", Seq("First", "Second"))
      )

      for (showMembers <- Seq(false, true)) {
        myStructure.setShowMembers(showMembers)
        val parents = childNodes(contentRoot).map(_.asInstanceOf[ProjectViewNode[?]])
        assertEquals("Only the parent files belong at the directory level", examples.size, parents.size)

        for ((parentName, nestedName, members) <- examples)
          assertNestedFile(parents, parentName, nestedName, if (showMembers) members else Seq.empty)
      }
    } finally nesting.setRules(originalRules)
  }

  /**
   * Checks that the source node is expandable, retains the grouped sibling file, and shows the expected Scala members.
   *
   * @param parents the nodes immediately under the fixture directory
   * @param parentName the file name that matches the parent suffix of the File Nesting rule
   * @param nestedName the sibling file name that matches the child suffix of the rule
   * @param visibleMembers the expected member labels for the current Show Members setting
   */
  private def assertNestedFile(
    parents: Seq[ProjectViewNode[?]],
    parentName: String,
    nestedName: String,
    visibleMembers: Seq[String]
  ): Unit = {
    val parentFile = getContentDirectory.findFile(parentName)
    val nestedFile = getContentDirectory.findFile(nestedName)
    val parentsForFile = parents.filter(_.contains(parentFile.getVirtualFile))
    assertEquals(s"Expected a single parent for $parentName", 1, parentsForFile.size)
    val parent = parentsForFile.head
    assertFalse(s"$parentName must be expandable", parent.isAlwaysLeaf)

    val (nestedNodes, memberNodes) = childNodes(parent).partition(_.getValue match {
      case element: PsiElement => element.getContainingFile == nestedFile
      case _ => false
    })
    assertEquals(s"Expected a single node for $nestedName under $parentName", 1, nestedNodes.size)
    assertTrue(s"$parentName must contain $nestedName", parent.contains(nestedFile.getVirtualFile))
    assertEquals(
      s"Members of $parentName with Show Members = ${myStructure.isShowMembers}",
      visibleMembers.sorted,
      memberNodes.map(_.toTestString(myPrintInfo)).sorted
    )
  }

  /**
   * Verifies that the registered Scala provider runs after the Java class provider.
   *
   * @return the Java provider followed by the Scala provider, so the test can also run them in reverse
   */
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

  /**
   * Compares printed Project View rows, stopping after the first possible extra row so a cycle cannot stall the test.
   *
   * @param root the first node of the subtree to print
   * @param expected the expected rows in platform sort order
   */
  private def assertTreeRows(root: Node, expected: String): Unit = {
    val maxRowCount = expected.linesIterator.size + 1
    val actual = PlatformTestUtil.print(
      myStructure, root, 0, PlatformTestUtil.createComparator(myPrintInfo), maxRowCount, ' ', myPrintInfo
    )
    assertEquals(expected, actual.toString.trim)
  }

  /**
   * Verifies that Java wrapped a fixture file and that the wrapper has no children when Show Members is disabled.
   *
   * @param parent the directory that should contain the wrapper
   * @param fileName the name of the wrapped fixture file
   */
  private def assertJavaFileNodeIsLeaf(parent: Node, fileName: String): Unit = {
    val node = fileNode(parent, fileName)
    assertTrue(s"Expected Java to wrap $fileName", node.isInstanceOf[PsiClassOwnerTreeNode])
    assertEquals(s"$fileName should be a leaf when members are hidden", Seq.empty[String], childNames(node))
  }

  /**
   * Checks that only source declarations are shown under the two files used to reproduce the cycle.
   *
   * @param contentRoot the node representing the fixture directory
   */
  private def assertVisibleFileMembers(contentRoot: Node): Unit = {
    assertEquals("Decoder.scala members", Seq("Decoder", "Decoder"), childNames(fileNode(contentRoot, "Decoder.scala")))
    assertEquals(
      "ClusterMetadata.scala members",
      Seq("ClusterMetadata", "PartitionMetadata", "TopicMetadata"),
      childNames(fileNode(contentRoot, "ClusterMetadata.scala"))
    )
  }

  /**
   * Locates a unique child node by the PSI file it represents.
   *
   * @param parent the node whose immediate children are searched
   * @param fileName the fixture file name relative to the content directory
   * @return the sole child representing that fixture file
   */
  private def fileNode(parent: Node, fileName: String): Node = {
    val file = getContentDirectory.findFile(fileName)
    assertNotNull(s"Missing fixture file $fileName", file)
    val nodes = childNodes(parent).filter(_.getValue == file)
    assertEquals(s"Expected a single node for $fileName", 1, nodes.size)
    nodes.head
  }

  /**
   * Reads the immediate children through the fixture so the registered providers are applied.
   *
   * @param parent the node to expand
   * @return the resulting Project View child nodes
   */
  private def childNodes(parent: Node): Seq[Node] =
    myStructure.getChildElements(parent).map(_.asInstanceOf[Node]).toSeq

  /**
   * Reads child labels for comparisons that are independent of the order returned by providers.
   *
   * @param parent the node to expand
   * @return the sorted test presentation strings of its immediate children
   */
  private def childNames(parent: Node): Seq[String] =
    childNodes(parent).map(_.toTestString(myPrintInfo)).sorted
}
