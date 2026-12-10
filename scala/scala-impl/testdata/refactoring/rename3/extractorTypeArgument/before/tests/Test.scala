class /*caret*/A
object Id {
  def unapply[T](s: String): Option[T] = ???
}
def test(s: String) = s match {
  case Id[/*caret*/A](id) => id
}
