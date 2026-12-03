package org.jetbrains.plugins.scala.worksheet

import javax.swing.Icon
import org.jetbrains.plugins.scala.finder.FileTypeWithIsolatedDeclarations
import org.jetbrains.plugins.scala.{LanguageFileTypeBase, ScalaFileType}

object WorksheetFileType
  extends LanguageFileTypeBase(WorksheetLanguage.INSTANCE)
    with FileTypeWithIsolatedDeclarations {

  override def getDefaultExtension = "sc"

  // TODO worksheet logo
  override def getIcon: Icon = ScalaFileType.INSTANCE.getIcon

  // Registers the Scala 3 dialect together with the file type (`Language.findLanguageByID` finds only instantiated
  // languages). In Remote Development the backend sends the language substitution of worksheets by id, and the frontend
  // instantiates the file type, but nothing else would instantiate the dialect: the files would be parsed as plain text.
  // See also ScalaLanguage and SbtFileType
  locally(WorksheetLanguage3.INSTANCE)
}