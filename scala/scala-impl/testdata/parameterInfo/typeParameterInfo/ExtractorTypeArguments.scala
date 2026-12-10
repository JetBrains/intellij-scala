object Extract {
  def unapply[A, B](s: String): Option[(A, B)] = ???
}
def test(s: String) = s match {
  case Extract[Int, Str<caret>ing](a, b) => b
}
//TEXT: A, B, STRIKEOUT: false