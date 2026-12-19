---
name: writing-tests
description: >
  Adds or changes a test the way this repository requires: finds what already tests the
  behaviour, makes the smallest change that closes the gap, picks the cheapest kind of test
  that can see the failure, and proves by a break or a PIT mutant that the test fails. Use
  whenever a test is added, changed or deleted, a bug is fixed, or someone asks whether a
  behaviour is tested.
argument-hint: "[the behaviour, class or change to test]"
allowed-tools: Bash(./mvnw *)
---

# Writing tests

Follow `docs/writing-tests.md` in full: its Steps, Commands, Report and "Ask the person". When a
person only asks what tests a behaviour, stop after its step 1 and report what was found.

## Permissions

- Edits tests and their helpers under `workspace-app/src/test`, and
  `deploy/compose/smoke-test.sh` for a smoke check.
- Breaks code under test only for step 5, and undoes every break before reporting.
- Changes main code only as far as the task itself asked for.
- Never commits; the `commit` skill does, when the person asks.

## Done

`git diff` shows nothing of a break, and the `verify` skill passes. The report adds, for each test,
the command that showed it failing and the one that showed it passing, with their results, and says
which of these was not run, and why: the break, PIT, the whole suite, the smoke test.
