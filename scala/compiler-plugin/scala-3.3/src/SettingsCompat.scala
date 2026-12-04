import dotty.tools.dotc.config.AllScalaSettings
import dotty.tools.dotc.core.Contexts.Context

/**
 * Exists as a compatibility layer for accessing [[Context.settings]], which has different binary signatures in
 * different versions of Scala.
 */
private object SettingsCompat {
  private val settingsMethod = classOf[Context].getMethod("settings")

  /**
   * Prior to Scala 3.10.2, `ScalaSettings` is an abstract class, which [[Context.settings]] returns.
   * In Scala 3.10.2 and later, `ScalaSettings` is an object together with a type alias for its singleton type,
   * so the erased return type of [[Context.settings]] is the class of that object.
   *
   * In all versions, the settings implement [[AllScalaSettings]], so the settings are accessed through that trait.
   *
   * @see [[https://github.com/scala/scala3/pull/27005 Scala 3 compiler change]] for the change which introduced this.
   */
  def settings(using ctx: Context): AllScalaSettings =
    settingsMethod.invoke(ctx).asInstanceOf[AllScalaSettings]
}
