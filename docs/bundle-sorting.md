# Message bundle sorting

Scala plugin message bundles group entries under `### <path>` headers identifying files that use their keys. The bundle
sorter updates these groups after code or resource changes. The same process applies to Community and Ultimate modules.

## Check the bundles

Follow the [build guidance](building.md) for prerequisites, checkout roots, and sbt sessions. From the full Scala plugin
checkout root, run:

```bash
sbt --client ";project scalaUltimate; runBundleSortingTests"
```

This selects both sorting tests:

- `ScalaBundleSortingTest` for Community bundles
- `ScalaUltimateBundleSortingTest` for Ultimate bundles

For lightweight checks, use the standalone aliases:

- `sbt --client "runBundleSortingTestsStandaloneAll"`: Community and Ultimate, from the full checkout root.
- `sbt --client "runBundleSortingTestsStandaloneUltimate"`: Ultimate only, from the full checkout root.
- `sbt --client "runBundleSortingTestsStandaloneCommunity"`: Community only, from either checkout root.

The aliases explicitly select the current classes; update them if more classes are added to the bundle-sorting category.

In a standalone Community checkout, the original category command is:

```bash
sbt --client ";project scalaCommunity; runBundleSortingTests"
```

Check that the intended test classes and parameterized cases actually ran; a successful command with no matching tests
does not validate the bundles.

Both sorting tests check that:

- Entries have a path header.
- Entries outside `### <unused>` have a detected usage in the file named by their header.

They do not:

- Compare the file with the sorter's output.
- Verify the ordering of entries.
- Check for missing bundle keys.

The separate coverage tests check that bundle files are registered for sorting:

- `ScalaBundleCoverageTest` for Community bundles
- `ScalaUltimateBundleCoverageTest` for Ultimate bundles

These tests are not selected by `runBundleSortingTests`. The sorter main methods also run the corresponding coverage
checks; these checks can fail after bundle files have already been rewritten.

To check registration without running the sorter, select both coverage tests from the full checkout root:

```bash
sbt --client ";project scalaUltimate; testOnly org.jetbrains.plugins.scala.internal.bundle.ScalaBundleCoverageTest org.jetbrains.plugins.scala.internal.bundle.ScalaUltimateBundleCoverageTest"
```

In a standalone Community checkout, select only `ScalaBundleCoverageTest` from `scalaCommunity`.

## Fix a sorting failure

1. In IntelliJ IDEA, use the gutter Run action on the sorter's `main` method with the test classpath:
   - In the full checkout, run `ScalaUltimateBundleSorting.main`. It sorts Community bundles first, then Ultimate bundles.
   - In a standalone Community checkout, run `ScalaBundleSorting.main`.
2. Review the resulting changes. The sorter:
   - Rewrites registered bundle files.
   - Moves entries to usage-based path groups.
   - Places keys with no detected usage under `### <unused>` without deleting them.
3. Rerun the sorting tests above and check the coverage-test failure, if any. Include the intended bundle changes with
   the code that required them.

Usage detection is a text search for specific literal-key patterns, not a complete analysis of all possible usages. It
may miss:

- Dynamically constructed keys.
- Usages outside the configured modules.

Investigate unexpected moves to `### <unused>` before accepting them, and do not assume an entry is safe to remove merely
because the sorter did not find its usage.

## Register bundles and usages

Bundle registrations are listed in:

- `ScalaBundleSorting.allModuleInfos` for Community bundles
- `ScalaUltimateBundleSorting.allUltimateModuleInfos` for Ultimate bundles

When a coverage test reports an unregistered or nonexistent bundle, update the appropriate list. Each
`ModuleWithBundleInfo` identifies:

- The module root.
- The bundle path relative to its `resources/messages` directory.

Add `extraUsageModules` when other modules' sources or resources use its keys. Check the coverage test's exclusions
before adding a deliberately excluded bundle.

The Community implementation and tests are in:

- [`ScalaBundleSorting.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleSorting.scala)
- [`ScalaBundleSortingTest.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleSortingTest.scala)
- [`ScalaBundleCoverageTest.scala`](../scala/community-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/ScalaBundleCoverageTest.scala)

The corresponding Ultimate classes are under `ultimate-meta-tests-standalone/test/org/jetbrains/plugins/scala/internal/bundle/` in the
full checkout.
