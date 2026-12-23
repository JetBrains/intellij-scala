package annotation

trait DeprecatedName {
  def string(@deprecatedName("old") current: Int): Unit

  def stringAndSince(@deprecatedName("old", "1.0") current: Int): Unit

  def symbol(@deprecatedName(Symbol("old")) current: Int): Unit

  def symbolAndSince(@deprecatedName(Symbol("old"), "1.0") current: Int): Unit

  def several(@deprecatedName("first") @deprecatedName(Symbol("old")) current: Int): Unit

  def omitted(@deprecatedName current: Int): Unit
}