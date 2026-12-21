/**
 * A top-level case class whose generated companion must stay out of the Project View.
 *
 * @param id the sample partition identifier
 */
case class PartitionMetadata(
  id: Int
)

/**
 * A second top-level case class in the same source file.
 *
 * @param name the sample topic name
 */
case class TopicMetadata(
  name: String
)

/** The same-named object in a file that also contains unrelated top-level definitions. */
object ClusterMetadata
