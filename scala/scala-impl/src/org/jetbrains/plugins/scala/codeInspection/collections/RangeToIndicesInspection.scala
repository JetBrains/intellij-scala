package org.jetbrains.plugins.scala.codeInspection.collections

import org.jetbrains.plugins.scala.codeInspection.ScalaInspectionBundle
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression

import scala.collection.immutable.ArraySeq

class RangeToIndicesInspection extends OperationOnCollectionInspection {
  override def possibleSimplificationTypes: ArraySeq[SimplificationType] = ArraySeq(RangeToIndices, UntilToIndices, ToToIndices)
}

object RangeToIndices extends SimplificationType {
  override def hint: String = ScalaInspectionBundle.message("hint.replace.with.indices")
  //noinspection ScalaExtractStringToBundle
  override def description: String = "Range(0, seq.size)"

  // Extracts calls to scala.collection.immutable.Range.apply in explicit and synthetic call forms.
  private val RangeApply: Qualified =
    new Qualified(
      _ == "apply",
      canMatchSyntheticApplyArguments = {
        // Range(0, xs.size) and Range((0), xs.length) pass this shape check after parentheses are stripped.
        // Range(1, xs.size) and Range(0, xs.size, 2) fail on the start value or argument count.
        case Seq(literal("0"), _) => true
        case _ => false
      }
    ).from(ArraySeq("scala.collection.immutable.Range"))

  override def getSimplification(expr: ScExpression): Option[Simplification] = expr match {
    // TODO infix notation?
    case RangeApply(_, literal("0"), `.sizeOrLength`(qual)) if isSeq(qual) || isArray(qual) =>
      toIndicesSimplification(expr, qual)
    case _ => None
  }

  def toIndicesSimplification(expr: ScExpression, qual: ScExpression): Some[Simplification] = {
    Some(replace(expr)
      .withText(invocationText(qual, "indices"))
      .withHint(ScalaInspectionBundle.message("hint.replace.with.indices.with.preview", qual.getText))
      .highlightAll
    )
  }
}

object UntilToIndices extends SimplificationType {
  //noinspection ScalaExtractStringToBundle
  override def hint: String = "0 until seq.size"

  private val `.until` = invocation("until").from(ArraySeq("scala.runtime.RichInt"))

  override def getSimplification(expr: ScExpression): Option[Simplification] = expr match {
    // TODO infix notation?
    case literal("0")`.until`(`.sizeOrLength`(qual))  if isSeq(qual) || isArray(qual) =>
      RangeToIndices.toIndicesSimplification(expr, qual)
    case _ => None
  }

}

object ToToIndices extends SimplificationType {
  //noinspection ScalaExtractStringToBundle
  override def hint: String = "0 to (seq.size - 1)"

  private val `.to` = invocation("to").from(ArraySeq("scala.runtime.RichInt"))

  override def getSimplification(expr: ScExpression): Option[Simplification] = expr match {
    case literal("0")`.to`(`.sizeOrLength`(qual) `-` literal("1"))  if isSeq(qual) || isArray(qual) =>
      RangeToIndices.toIndicesSimplification(expr, qual)
    case _ => None
  }
}
