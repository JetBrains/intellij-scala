package org.jetbrains.plugins.scala.testingSupport

import com.intellij.codeInsight.CodeInsightUtil
import com.intellij.ide.fileTemplates.{FileTemplate, FileTemplateManager, FileTemplateUtil}
import com.intellij.java.JavaBundle
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.psi.*
import com.intellij.refactoring.util.classMembers.MemberInfo
import com.intellij.testIntegration.createTest.{CreateTestDialog, TestGenerator}
import com.intellij.util.IncorrectOperationException
import org.jetbrains.plugins.scala.ScalaLanguage
import org.jetbrains.plugins.scala.actions.ScalaFileTemplateUtil
import org.jetbrains.plugins.scala.extensions.*
import org.jetbrains.plugins.scala.lang.formatting.ScalaFormatterUtil
import org.jetbrains.plugins.scala.lang.parser.parsing.statements.Def
import org.jetbrains.plugins.scala.lang.psi.ElementScope
import org.jetbrains.plugins.scala.lang.psi.api.base.ScStableCodeReference
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScPatternDefinition
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScTemplateBody
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.refactoring.extractTrait.ExtractSuperUtil
import org.jetbrains.plugins.scala.testingSupport.test.scalatest.ScalaTestUtil
import org.jetbrains.plugins.scala.testingSupport.test.utest.UTestTestFramework
import org.jetbrains.plugins.scala.testingSupport.test.{AbstractTestFramework, TestConfigurationUtil}
import org.jetbrains.plugins.scala.util.MultilineStringUtil

import java.util.Properties
import scala.jdk.CollectionConverters.*

/**
 * @see [[org.jetbrains.plugins.scala.testingSupport.ScalaTestCreator]]
 * @note The class is indirectly tested in org.jetbrains.plugins.scala.testingSupport.ScalaTestCreatorInSbtProjectsTest
 * @todo cover the whole functionality with tests
 */
class ScalaTestGenerator extends TestGenerator {

  import ScalaTestGenerator.*

  override def generateTest(project: Project, dialog: CreateTestDialog): PsiElement = {
    postponeFormattingWithin(project) {
      inWriteAction {
        try {
          val file: PsiFile = generateTestInternal(project, dialog)
          file
        } catch {
          case _: IncorrectOperationException =>
            invokeLater {
              val message = JavaBundle.message("intention.error.cannot.create.class.message", dialog.getClassName)
              val title = JavaBundle.message("intention.error.cannot.create.class.title")
              Messages.showErrorDialog(project, message, title)
            }
            null
        }
      }
    }
  }

  override def toString: String = ScalaLanguage.INSTANCE.getDisplayName

  private def createTestFileFromTemplate(dialog: CreateTestDialog, project: Project): PsiFile = {
    //copy-paste from JavaTestGenerator
    val templateName = dialog.getSelectedTestFrameworkDescriptor match {
      case f: AbstractTestFramework => f.testFileTemplateName(dialog)
      case _ => ScalaFileTemplateUtil.SCALA_CLASS
    }
    val fileTemplate = FileTemplateManager.getInstance(project).getCodeTemplate(templateName)
    val defaultProperties = FileTemplateManager.getInstance(project).getDefaultProperties
    val properties = new Properties(defaultProperties)
    properties.setProperty(FileTemplate.ATTRIBUTE_NAME, dialog.getClassName)
    val targetClass = dialog.getTargetClass
    if (targetClass != null && targetClass.isValid)
      properties.setProperty(FileTemplate.ATTRIBUTE_CLASS_NAME, targetClass.getQualifiedName)
    try {
      val createdElement = FileTemplateUtil.createFromTemplate(fileTemplate, dialog.getClassName, properties, dialog.getTargetDirectory)
      createdElement match {
        case file: PsiFile => file
        case _ => null
      }
    }
    catch {
      case c: ControlFlowException => throw c
      case _: Exception => null
    }
  }

  private def generateTestInternal(project: Project, dialog: CreateTestDialog): PsiFile = {
    IdeDocumentHistory.getInstance(project).includeCurrentPlaceAsChangePlace()

    val file = createTestFileFromTemplate(dialog, project)
    if (file == null)
      return file

    val typeDefinition = file.depthFirst().filterByType[ScTypeDefinition].next()

    // Add missing import for the base test class name
    val testSuperClassName = dialog.getSuperClassName
    if (testSuperClassName != null) {
      val psiClass = ElementScope(project).getCachedClass(testSuperClassName)
      addSuperClassIfMissing(typeDefinition, psiClass, testSuperClassName)
    }

    val positionElement = typeDefinition.extendsBlock.templateBody.map(_.getFirstChild).getOrElse(typeDefinition)
    CodeInsightUtil.positionCursor(project, file, positionElement)

    addTestMethods(
      typeDefinition,
      dialog.getSelectedMethods.asScala.toSeq,
      dialog.shouldGeneratedBefore,
      dialog.shouldGeneratedAfter,
      dialog.getClassName
    )
    file
  }

  private def addSuperClassIfMissing(typeDefinition: ScTypeDefinition, psiClass: Option[PsiClass], fqName: String): Unit = {
    val extendsBlock = typeDefinition.extendsBlock

    // If the file template already contains a base test class, don't add it
    if (extendsBlock.templateParents.nonEmpty)
      return

    def addExtendsRef(refName: String): PsiElement = {
      val (extendsToken, classParents) = ScalaPsiFactory.inFileContext(typeDefinition).createTemplateParents(refName)
      val extendsAdded = extendsBlock.addBefore(extendsToken, extendsBlock.getFirstChild)
      val res = extendsBlock.addAfter(classParents, extendsAdded)
      extendsBlock.addBefore(ScalaPsiFactory.inFileContext(extendsAdded).createWhitespace(), res)
      res
    }

    psiClass match {
      case Some(cls) =>
        val classParents = addExtendsRef(cls.name)
        classParents.depthFirst().filterByType[ScStableCodeReference].next().bindToElement(cls)
      case None =>
        addExtendsRef(fqName)
    }
  }

  private def addTestMethods(
    typeDef: ScTypeDefinition,
    methods: Seq[MemberInfo],
    generateBefore: Boolean,
    generateAfter: Boolean,
    className: String
  ): Unit = {
    val body = typeDef.extendsBlock.templateBody match {
      case Some(body) => body
      case None => return
    }

    import ScalaTestUtil.*
    import TestConfigurationUtil.isInheritor

    if (isFeatureSpecOld(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFeatureSpecMethods(methods, body)
    } else if (isFeatureSpecNew(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFeatureSpecMethods(methods, body, useUpperCase = true)
    } else if (isFlatSpec(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFlatSpecMethods(methods, body, className)
    } else if (isFreeSpec(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFreeSpecMethods(methods, body)
    } else if (isFunSpec(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFunSpecMethods(methods, body, className)
    } else if (isFunSuite(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestFunSuiteMethods(methods, body)
    } else if (isPropSpec(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestPropSpecMethods(methods, body)
    } else if (isWorldSpec(typeDef)) {
      generateScalaTestBeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addScalaTestWordSpecMethods(methods, body, className)
    } else if (isInheritor(typeDef, "org.specs2.specification.script.SpecificationLike")) {
      generateSpecs2BeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      generateSpecs2ScriptSpecificationMethods(methods, body, className, typeDef)
    } else if (isInheritor(typeDef, "org.specs2.SpecificationLike")) {
      generateSpecs2BeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      addSpecs2SpecificationMethods(methods, body, className)
    } else if (isInheritor(typeDef, "org.specs2.mutable.SpecificationLike")) {
      generateSpecs2BeforeAndAfter(generateBefore, generateAfter, typeDef, body)
      generateSpecs2MutableSpecificationMethods(methods, body, className)
    } else if (isInheritor(typeDef, UTestTestFramework.BaseTestSuiteFqn)) {
      generateUTestMethods(methods, body)
    }
  }
}

object ScalaTestGenerator {

  private def withAnnotation(annotation: String, typeDef: ScTypeDefinition, body: ScTemplateBody)
                            (generateMethods: PsiElement => Unit)
                            (implicit elementScope: ElementScope): Unit =
    elementScope.getCachedClass(annotation) match {
      case Some(clazz: ScTypeDefinition) =>
        ExtractSuperUtil.addExtendsTo(typeDef, clazz)
        generateMethods(body.getLastChild)
      case _ =>
    }

  private def generateScalaTestBeforeAndAfter(generateBefore: Boolean, generateAfter: Boolean,
                                              typeDef: ScTypeDefinition, body: ScTemplateBody): Unit = {
    import typeDef.{elementScope, projectContext}

    if (!generateBefore && !generateAfter) return

    withAnnotation("org.scalatest.BeforeAndAfterEach", typeDef, body) { closingBrace =>
      if (generateBefore) {
        body.addBefore(ScalaPsiFactory.inFileContext(typeDef).createMethod("override def beforeEach(): Unit = {\n\n}"), closingBrace)
        body.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
      }
      if (generateAfter) {
        body.addBefore(ScalaPsiFactory.inFileContext(typeDef).createMethod("override def afterEach(): Unit = {\n\n}"), closingBrace)
        body.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
      }
    }
  }

  private def generateSpecs2BeforeAndAfter(generateBefore: Boolean, generateAfter: Boolean,
                                           typeDef: ScTypeDefinition, body: ScTemplateBody): Unit = {
    import typeDef.{elementScope, projectContext}

    if (generateBefore) {
      withAnnotation("org.specs2.specification.BeforeEach", typeDef, body) { last =>
        body.addBefore(ScalaPsiFactory.inFileContext(typeDef).createMethod("override protected def before: Any = {\n\n}"), last)
        body.addBefore(ScalaPsiFactory.detached.createNewLine(), last)
      }
    }
    if (generateAfter) {
      withAnnotation("org.specs2.specification.AfterEach", typeDef, body) { last =>
        body.addBefore(ScalaPsiFactory.inFileContext(typeDef).createMethod("override protected def after: Any = {\n\n}"), last)
        body.addBefore(ScalaPsiFactory.detached.createNewLine(), last)
      }
    }
  }

  /** @param useUpperCase from ScalaTest 3.1.0 changelog:<br>
   *                     `Changed feature to Feature and scenario to Scenario in FeatureSpec.` */
  private def addScalaTestFeatureSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, useUpperCase: Boolean = false): Unit = {
    import templateBody.projectContext

    val scenario = if (useUpperCase) "Scenario" else "scenario"
    val feature = if (useUpperCase) "Feature" else "feature"

    if (methods.nonEmpty) {
      val methodStrings = methods.map(m => s"$scenario (${m.nameQuoted}){\n\n}\n")
      val methodsConcat = methodStrings.mkString("\n")
      val result =
        s"""$feature("Methods tests") {
           |$methodsConcat}""".stripMargin
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), templateBody.getLastChild)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), templateBody.getLastChild)
    }
  }

  private def addScalaTestFlatSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val closingBrace = templateBody.getLastChild
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(s"behavior of ${className.quoted}"), closingBrace)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine("\n\n"), closingBrace)
      val results = methods.map(m => s"it should ${m.nameQuoted} in {\n\n}")
      results.map(ScalaPsiFactory.inFileContext(templateBody).createExpression(_)).foreach(expr => {
        templateBody.addBefore(expr, closingBrace)
        templateBody.addBefore(ScalaPsiFactory.detached.createNewLine("\n\n"), closingBrace)
      })
    }
  }

  private def addScalaTestFreeSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val methodStrings = methods.map(m => s"${m.nameQuoted} in {\n\n}\n")
      val methodsConcat = methodStrings.mkString("\n")
      val result =
        s""""Methods tests" - {
           |$methodsConcat}""".stripMargin
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), templateBody.getLastChild)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), templateBody.getLastChild)
    }
  }

  private def addScalaTestFunSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val methodStrings = methods.map(m => s"it(${("should " + m.name).quoted}) {\n\n}\n")
      val methodsConcat  = methodStrings.mkString("\n")
      val result = s"describe(${className.quoted}) {\n$methodsConcat}"
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), templateBody.getLastChild)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), templateBody.getLastChild)
    }
  }

  private def addScalaTestFunSuiteMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val closingBrace = templateBody.getLastChild
      val results = methods.map(m => s"test(${("test" + m.name.capitalize).quoted}) {\n\n}")
      results.map(ScalaPsiFactory.inFileContext(templateBody).createExpression(_)).foreach(expr => {
        templateBody.addBefore(expr, closingBrace)
        templateBody.addBefore(ScalaPsiFactory.detached.createNewLine("\n\n"), closingBrace)
      })
    }
  }

  private def addScalaTestPropSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val closingBrace = templateBody.getLastChild
      val results = methods.map(m => s"property(${(m.name + " property").quoted}){\n\n}")
      results.map(ScalaPsiFactory.inFileContext(templateBody).createExpression(_)).foreach(expr => {
        templateBody.addBefore(expr, closingBrace)
        templateBody.addBefore(ScalaPsiFactory.detached.createNewLine("\n\n"), closingBrace)
      })
    }
  }

  private def addScalaTestWordSpecMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val methodsStrings = methods.map(m => s"${m.nameQuoted} in {\n\n}\n")
      val methodsConcat = methodsStrings.mkString("\n")
      val result = s"${className.quoted} should {\n$methodsConcat}"
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), templateBody.getLastChild)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), templateBody.getLastChild)
    }
  }

  private def addSpecs2SpecificationMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String): Unit = {
    import templateBody.projectContext

    val testNames = methods.map("test" + _.name.capitalize)
    val normalIndent = ScalaFormatterUtil.getNormalIndentString(projectContext)
    val doubleIndent = normalIndent + normalIndent

    val checkMethodsString =
      if (methods.nonEmpty) {
        val testNamesConcat = testNames.map(testName => doubleIndent + testName + " $" + testName).mkString("\n")
        s"\n${normalIndent}Methods of $className should pass tests:\n$testNamesConcat"
      }
      else ""
    val closingBrace = templateBody.getLastChild
    val qqq = MultilineStringUtil.MultilineQuotes
    templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createMethod(s"def is = s2$qqq$checkMethodsString\n$normalIndent$qqq"), closingBrace)
    templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
    testNames.map { testName =>
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createMethod(s"def $testName = ok"), closingBrace)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
    }
  }

  private def generateSpecs2ScriptSpecificationMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String, typeDef: ScTypeDefinition): Unit = {
    import templateBody.{elementScope, projectContext}

    withAnnotation("org.specs2.specification.Groups", typeDef, templateBody) { closingBrace =>
      val testNames = methods.map("test" + _.name.capitalize)
      val normalIndent = ScalaFormatterUtil.getNormalIndentString(projectContext)
      val doubleIndent = normalIndent + normalIndent
      val checkMethodsString =
        if (methods.nonEmpty) {
          val testNamesConcat = testNames.map(doubleIndent + "+ " + _).mkString("\n")
          s"\n${normalIndent}Methods of $className should pass tests:\n$testNamesConcat"
        }
        else ""

      val qqq = MultilineStringUtil.MultilineQuotes
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createMethod(s"def is = s2$qqq$checkMethodsString\n$doubleIndent$qqq"), closingBrace)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
      if (methods.nonEmpty) {
        val testNamesConcat = testNames.map("eg := ok //" + _).mkString("\n")
        val result = s"${className.quoted} - new group {\n$testNamesConcat\n}"
        templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), closingBrace)
        templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), closingBrace)
      }
    }
  }

  private def generateSpecs2MutableSpecificationMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody, className: String): Unit = {
    import templateBody.projectContext

    if (methods.nonEmpty) {
      val methodStrings = methods.map(m => s"${m.nameQuoted} in {\nok\n}\n")
      val methodsConcat = methodStrings.mkString("\n")
      val result = s"${className.quoted} should {\n$methodsConcat}"
      templateBody.addBefore(ScalaPsiFactory.inFileContext(templateBody).createExpression(result), templateBody.getLastChild)
      templateBody.addBefore(ScalaPsiFactory.detached.createNewLine(), templateBody.getLastChild)
    }
  }

  private def generateUTestMethods(methods: Seq[MemberInfo], templateBody: ScTemplateBody): Unit = {
    val methodsBodyText = if (methods.isEmpty)
      ""
    else {
      // NOTE 1: the indent will be adjusted according to the actual the code style by the platform after a test file is created
      // NOTE 2: only the latest syntax is supported (the ancient syntax with dash is explicitly not supported to simplify maintenance)
      val testsForMethods = methods.map(m => s"""  test(\"${m.name}\") {}""")
      s"${testsForMethods.mkString("\n\n")}"
    }

    val testsValDefinitionText =
      s"""override val tests: Tests = Tests {
         |$methodsBodyText
         |}""".stripMargin
    val testsValDefinition = ScalaPsiFactory.inContext(templateBody).parseElement[ScPatternDefinition](testsValDefinitionText)(Def.parse(using _))
    templateBody.addBefore(testsValDefinition, templateBody.getLastChild)
  }

  private implicit class StringOps(private val str: String) extends AnyVal {
    def quoted: String = "\"" + str + "\""
  }

  private implicit class MemberInfoOps(private val info: MemberInfo) extends AnyVal {
    def name: String = info.getMember.getName
    def nameQuoted: String = info.name.quoted
  }
}
