class B
object Id {
  def unapply[T](s: String): Option[T] = ???
}
def test(s: String) = s match {
  case Id[B](id) => id
}
