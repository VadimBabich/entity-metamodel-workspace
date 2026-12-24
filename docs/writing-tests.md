# Writing tests

The steps and commands for adding, changing or removing a test here, for people and AI tools
alike. The rules a test must meet are in `AGENTS.md`, "Code style", under **Tests**, and ArchUnit
enforces most of them in `TestRulesArchitectureTest`; this file does not repeat them, and where
the two differ, `AGENTS.md` wins.

A test is kept when it fails for a defect no other test here catches. Any other test costs run
time on every pull request and protects nothing.

## Steps

1. **Find what already tests the behaviour.** Search `workspace-app/src/test/java` for the
   class, method, operation, problem type or message under change, and
   `deploy/compose/smoke-test.sh` when the behaviour shows only in the running stack. Read each
   test found and the helpers it uses: the `support` package, and in a feature package every
   class whose name ends in neither `Test` nor `IT`.

2. **Make the smallest change that closes the gap.** Take the first that applies:
   1. No test. An existing test already fails when this behaviour breaks; name it in the
      report. Never for a bug fix: the bug passed the existing tests.
   2. A case added to an existing parameterized test: the setup, the call and the kind of
      assertion are the same, and only the data differs.
   3. A changed expectation: the requirement changed, so the existing assertion is wrong.
   4. A new test in the class that already tests this unit.
   5. A new class, when no class tests this unit.

3. **Give a new test the cheapest kind that can see the failure.**
   - A unit test, `*Test`, the default: no Spring context, no database, everything in the
     test's own JVM. Also for a rule about the code itself (ArchUnit) or about a committed
     file, such as the contract, a dashboard or the compose images.
   - An integration test, `*IT`: the failure shows only with the application's Spring context
     or a real PostgreSQL, such as SQL, a migration, row security, a lock, a transaction, the
     filter chain or the wire format. It carries `@WorkspaceIntegrationTest` and takes the
     context and the database it is given; it starts neither.
   - A check in `deploy/compose/smoke-test.sh`: the failure shows only in the running stack,
     with Keycloak's own tokens, the packaged image, Prometheus or Grafana.

   A stand-in that cannot show the defect, such as a mocked executor for a query whose SQL is
   the change, is not a cheaper test but one that cannot fail.

4. **Reuse the fixtures and helpers found in step 1.** Add a shared one to `support` when a
   second test class needs it. The integration tests run in three JVMs, each with one context
   and one database that its classes use one after another: a test seeds what it needs through
   `FixtureDatabase`, whose seeding deletes every row first, and expects nothing a test before
   it left. It keeps nothing in static fields or the context that a later test could see.

5. **Show that the test catches the failure.**
   - Written before the code: see it fail for the reason the change removes. Of a
     parameterized test, the new case fails and the others pass.
   - Written after the code, or passing on its first run: break the behaviour in the code
     under test (invert the condition, return another value, drop the call, change the SQL).
     Then run the new test and every test found in step 1, named in `-Dtest` and `-Dit.test`
     (Commands), and after them the rest: `./mvnw -B test` for the unit tests, and for the
     integration tests the integration command without `-Dit.test` and with `-Dtest` naming a
     unit class that still passes. A plain `./mvnw -B verify` does not do here: a failing unit
     test ends the build before any integration test runs.
     - Only the new test fails: keep it.
     - An existing test fails too: the new test is a duplicate; delete it. If it is the
       cheaper of the two, ask before it replaces the existing one.
     - The new test passes: it does not check what it claims; correct or delete it.

     Undo the break, confirm with `git diff` that nothing of it is left, and run
     `./mvnw -B verify`.
   - Holding a lock, racing two requests, or depending on timing or order: run it several
     times. One failure means the test is not ready.

   For changed Java lines PIT can make the breaks instead of a break by hand: run it for the
   classes the change adds or edits. It runs the unit and the integration tests against each
   mutant, after a full `verify` that must pass. A mutant that survives in a changed line is a
   break no test catches; kill it with a test or say in the report why it cannot matter. PIT
   does not mutate SQL, migrations, the contract or configuration, and JaCoCo's report shows
   only which lines ran, not which are checked. For those the break by hand is the only
   evidence; say that rather than guess.

## Removing a test or making the run faster

The suite must catch afterwards every defect it catches today. Evidence decides, not how
similar two tests look.

1. **Measure.** After `./mvnw -B verify`, each class's time is the `time` attribute in
   `workspace-app/target/surefire-reports/TEST-*.xml` and `failsafe-reports/TEST-*.xml`; the CI
   job summary lists the ten slowest. Start with the slowest classes. A gain smaller than the
   difference between two runs of the unchanged suite is not a gain.

2. **Record what the candidate catches, before changing it.** Run PIT for the classes it
   reaches and copy the report out of `target/`. For what PIT does not mutate (step 5 above),
   make the breaks by hand and note which tests fail for each.

3. **Take the first change that applies.**
   1. Fold tests whose setup, call and kind of assertion are the same into one parameterized
      test.
   2. Replace an integration test by a unit test, when the failure shows without the Spring
      context and PostgreSQL (step 3 above).
   3. Delete a test, when for every mutant and break it catches a test that stays fails too.

   Never to save time: `@Disabled`, a weaker assertion, a mock in place of what the test is
   about, a changed `it.forks` or `it.context-budget`, or a deleted ArchUnit rule.

4. **Show that nothing was lost.** Run PIT for the same classes again: every mutant killed
   before is killed now. Repeat each break by hand: a test still fails. Then `./mvnw -B verify`.

The report adds each class's time before and after, the killed mutants before and after, and
for each removed test the test that now catches its breaks.

## Commands

Docker must run for anything that reaches the integration tests.

- One unit test class, or one method of it:
  `./mvnw -B test -Dtest='ItemNameTest' -Dsurefire.failIfNoSpecifiedTests=false`, with
  `-Dtest='ItemNameTest#aMethod'` for the method. The property is needed because the modules
  without tests fail the filter.
- One integration test class:

  ```bash
  ./mvnw -B verify -Dit.test='ItemRenameIT' -Dit.forks=1 \
    -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
  ```

  The unit tests run first, all of them, and `ContextBudgetCheck` last. One fork starts one
  PostgreSQL and one store instead of three of each. Add `-Dtest='ItemNameTest'` to run only that unit class first:
  the way to reach an integration test while a break makes another unit test fail.
- A failure's values are in the console and in `workspace-app/target/surefire-reports`
  (unit) or `workspace-app/target/failsafe-reports` (integration). A class with a
  `@DisplayName` is listed in the console under that name, not its class name.
- Mutation testing of named classes:
  `./mvnw -B -Ppit verify -DtargetClasses=<class>,<class>`, fully qualified; the report is in
  `workspace-app/target/pit-reports`. Without the property it mutates the whole application.
- Everything, before hand-over: `./mvnw -B verify`. If `deploy/compose/` or the smoke test
  changed: `./mvnw -B package -DskipTests && deploy/compose/smoke-test.sh`, then
  `deploy/compose/perf-smoke.sh`.

## Report

In the hand-over, and under "How it was checked" in the pull request:

- each test added or changed: the behaviour it covers, its kind (unit, integration, smoke) and
  the break or mutant that made it fail;
- each behaviour left without a new test, and the existing test that covers it;
- for an integration test or a smoke check: why a cheaper kind cannot see the failure.

## Ask the person

Before:

- adding a dependency, a second configuration of the integration tests (it raises
  `it.context-budget`: one more context and container in every fork), or a container other
  than the shared PostgreSQL and the shared store;
- deleting or weakening an existing test or ArchUnit rule, other than a duplicate this change
  added;
- changing code only to make it testable, beyond what the task asked for;
- writing a test whose expected result the requirement does not give; do not copy the code's
  current output into the assertion;
- setting a mutation or coverage threshold: coverage is reported, never gated, and PIT has no
  threshold yet.
