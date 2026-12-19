---
name: tests-cleanup
description: >
  Removes redundant tests and shortens the test run without losing a defect the suite catches:
  measures the slowest classes, shows by PIT or a break by hand what each candidate catches,
  and proposes a merge, a cheaper kind of test or a deletion. Use when someone asks to speed
  up the tests or the build, to find duplicate or redundant tests, or to shrink the suite. It
  proposes; it changes tests only when the person approves the proposal.
argument-hint: "[a test class or package; defaults to the slowest classes of the last run]"
allowed-tools: Bash(./mvnw *)
---

# Tests cleanup

A reduction task, not a test-writing task. Follow `docs/writing-tests.md`, "Removing a test or
making the run faster", in full, and its "Ask the person".

Scope: $ARGUMENTS. If empty, the ten slowest classes of the last `./mvnw -B verify`.

## Permissions

- Breaks code under test only to see which tests fail, and undoes every break before reporting.
- Edits tests and their helpers under `workspace-app/src/test`, and only what the person approved.
- Never changes main code, an ArchUnit rule, `it.forks`, `it.context-budget` or a threshold.
- Never commits; the `commit` skill does, when the person asks.

## Done

First the proposal, after steps 1 and 2: for each candidate what it catches, the evidence, the
change and the time it should save. Stop there until the person approves. After the change:
that section's report, `git diff` shows nothing of a break, and the `verify` skill passes.
