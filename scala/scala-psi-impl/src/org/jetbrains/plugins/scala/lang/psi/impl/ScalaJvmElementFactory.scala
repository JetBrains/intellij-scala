package org.jetbrains.plugins.scala.lang.psi.impl

import com.intellij.openapi.project.Project
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi._
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.IncorrectOperationException
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.lexer.ScalaIdentifiers.isIdentifier
import org.jetbrains.plugins.scala.project.ProjectContext

import java.{util => ju}

//noinspection NotImplementedCode
final class ScalaJvmElementFactory(project: Project) extends JVMElementFactory {

  override def createDocCommentFromText(text: String): PsiDocComment = ???

  override def isValidClassName(name: String): Boolean = isIdentifier(name)

  override def isValidMethodName(name: String): Boolean = isIdentifier(name)

  override def isValidParameterName(name: String): Boolean = isIdentifier(name)

  override def isValidFieldName(name: String): Boolean = isIdentifier(name)

  override def isValidLocalVariableName(name: String): Boolean = isIdentifier(name)

  override def createConstructor(name: String, context: PsiElement): PsiMethod = ???

  override def createParameter(name: String, `type`: PsiType, context: PsiElement): PsiParameter = ???

  override def createClass(name: String): PsiClass = throw new IncorrectOperationException

  override def createInterface(name: String): PsiClass = throw new IncorrectOperationException

  override def createEnum(name: String): PsiClass = throw new IncorrectOperationException

  override def createField(name: String, `type`: PsiType): PsiField = throw new IncorrectOperationException

  override def createMethod(name: String, returnType: PsiType): PsiMethod = throw new IncorrectOperationException

  override def createMethod(name: String, returnType: PsiType, context: PsiElement): PsiMethod = throw new IncorrectOperationException

  override def createConstructor(): PsiMethod =
    ScalaPsiFactory.detached(using project).createMethod("""def this() {
        |this()
        |}""".stripMargin)

  override def createConstructor(name: String): PsiMethod = createConstructor()

  override def createClassInitializer(): PsiClassInitializer = throw new IncorrectOperationException

  override def createParameter(name: String, `type`: PsiType): PsiParameter = {
    implicit val context: ProjectContext = project
    val typeText = `type`.toScType().canonicalText
    ScalaPsiFactory.detached.createParameter(s"$name: $typeText")
  }

  override def createParameterList(names: Array[String], types: Array[PsiType]): PsiParameterList = throw new IncorrectOperationException

  override def createMethodFromText(text: String, context: PsiElement): PsiMethod = throw new IncorrectOperationException

  override def createAnnotationFromText(annotationText: String, context: PsiElement): PsiAnnotation = throw new IncorrectOperationException

  override def createReferenceElementByType(`type`: PsiClassType): PsiElement = ???

  override def createTypeParameterList(): PsiTypeParameterList = ???

  override def createTypeParameter(name: String, superTypes: Array[PsiClassType]): PsiTypeParameter = ???

  override def createType(aClass: PsiClass): PsiClassType = ???

  override def createAnnotationType(name: String): PsiClass = ???

  override def createType(resolve: PsiClass, substitutor: PsiSubstitutor): PsiClassType = ???

  override def createType(resolve: PsiClass, substitutor: PsiSubstitutor, languageLevel: LanguageLevel): PsiClassType = ???

  override def createType(aClass: PsiClass, parameters: PsiType): PsiClassType = ???

  override def createRawSubstitutor(owner: PsiTypeParameterListOwner): PsiSubstitutor = ???

  override def createSubstitutor(map: ju.Map[PsiTypeParameter, PsiType]): PsiSubstitutor = ???

  override def createPrimitiveType(text: String): PsiPrimitiveType = ???

  override def createTypeByFQClassName(qName: String): PsiClassType = ???

  override def createTypeByFQClassName(qName: String, resolveScope: GlobalSearchScope): PsiClassType = ???

  override def createType(aClass: PsiClass, parameters: PsiType*): PsiClassType = ???

  override def createExpressionFromText(text: String, context: PsiElement): PsiElement =
    Option(context).fold(ScalaPsiFactory.detached(using project))(ScalaPsiFactory.inContext).createExpression(text)
}
