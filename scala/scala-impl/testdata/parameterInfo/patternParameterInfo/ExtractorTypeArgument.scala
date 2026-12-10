object Extract {
  def unapply[T](x: T): Option[T] = ???
}
def test(s: String) = s match {
  case Extract[Any](<caret>x) => x
}
//TEXT: Any, STRIKEOUT: false