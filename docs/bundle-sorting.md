# Message bundle grouping and normalization

Scala plugin message bundles group entries under `### <path>` headers identifying files that use their keys. The bundle
normalizer updates these groups after code or resource changes. The same process applies to Community and Ultimate modules.

## Check the bundles

Follow the [build guidance](building.md) for prerequisites, checkout roots, and sbt sessions. From the full Scala plugin
checkout root, run:

```bash
sbt --client ";project scalaUltimate; runBundleGroupingTests"
```

This selects both grouping tests:

- `ScalaBundleGroupingTest` for Community bundles
- `ScalaUltimateBundleGroupingTest` for Ultimate bundles

For lightweight checks, use the standalone aliases:

- `sbt --client "runBundleGroupingTestsStandaloneAll"`: Community and Ultimate, from the full checkout root.
- `sbt --client "runBundleGroupingTestsStandaloneUltimate"`: Ultimate only, from the full checkout root.
- `sbt --client "runBundleGroupingTestsStandaloneCommunity"`: Community only, from either checkout root.

The aliases explicitly select the current classes; update them if more classes are added to the `BundleGroupingTests` category.

In a standalone Community checkout, run the category command from the Community root:

```bash
sbt --client ";project scalaCommunity; runBundleGroupingTests"
```

Check that the intended test classes and parameterized cases actually ran; a successful command with no matching tests
does not validate the bundles.

Both grouping tests check that:

- Entries have a path header.
- Entries outside `### <unused>` have a detected usage in the file named by their header.

They do not:

- Compare the file with the normalizer's output.
- Verify the ordering of entries.
- Check for missing bundle keys.

The separate coverage tests check that bundle files are registered for normalization:

- `ScalaBundleCoverageTest` for Community bundles
- `ScalaUltimateBundleCoverageTest` for Ultimate bundles

These tests are not selected by `runBundleGroupingTests`. The normalizer entry points also run the corresponding coverage
checks; these checks can fail after bundle files have already been rewritten.

To check registration without running the normalizer, select both coverage tests from the full checkout root:

```bash
sbt --client ";project scalaUltimate; testOnly org.jetbrains.plugins.scala.internal.bundle.ScalaBundleCoverageTest org.jetbrains.plugins.scala.internal.bundle.ScalaUltimateBundleCoverageTest"
```

In a standalone Community checkout, select only `ScalaBundleCoverageTest` from `scalaCommunity`.

## Fix a grouping failure

1. Run the normalizer from the root of the checkout you want to update.

   From the full checkout, this normalizes Community and Ultimate bundles.

   ```bash
   sbt --client "ultimate-meta-tests-standalone/Test/runMain org.jetbrains.plugins.scala.internal.bundle.ScalaUltimateBundleNormalizer"
   ```

   From a standalone Community checkout, run the Community normalizer.

   ```bash
   sbt --client "community-meta-tests-standalone/Test/runMain org.jetbrains.plugins.scala.internal.bundle.ScalaBundleNormalizer"
   ```

   In IntelliJ IDEA, you can also use the gutter Run action for the corresponding `main` method with the test classpath.
2. Review the resulting changes. The normalizer:
   - Rewrites registered bundle files.
   - Moves entries to usage-based path groups.
   - Orders the groups by path and preserves the order of entries in each group.
   - Places keys with no detected usage under `### <unused>` without deleting them.
3. Rerun the grouping tests above and check the coverage-test failure, if any. Include the intended bundle changes with
   the code that required them.

Usage detection is a text search for specific literal-key patterns, not a complete analysis of all possible usages. It
may miss:

- Dynamically constructed keys.
- Usages outside the configured modules.

Investigate unexpected moves to `### <unused>` before accepting them, and do not assume an entry is safe to remove merely
because the normalizer did not find its usage.

## Register bundles and usages

Bundle registrations are listed in:

- `ScalaBundleNormalizer.allModuleInfos` for Community bundles
- `ScalaUltimateBundleNormalizer.allUltimateModuleInfos` for Ultimate bundles

When a coverage test reports an unregistered or nonexistent bundle, update the appropriate list. Each
`ModuleWithBundleInfo` identifies:

- The module root.
- The bundle path relative to its `resources/messages` directory.

Add `extraUsageModules` when other modules' sources or resources use its keys. Check the coverage test's exclusions
before adding a deliberately excluded bundle.

The Community implementation and tests are in:

- [`ScalaBundleNormalizer.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleNormalizer.scala)
- [`ScalaBundleGroupingTest.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleGroupingTest.scala)
- [`ScalaBundleCoverageTest.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleCoverageTest.scala)

The corresponding Ultimate classes are under `ultimate-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/` in the
full checkout.
