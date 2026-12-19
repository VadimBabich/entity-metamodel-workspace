---
name: sonar-check
description: >
  Runs a local SonarQube scan of this repository in a throwaway Docker container and verifies
  each finding. Use when someone asks to run Sonar, SonarQube or a static-analysis scan of the
  whole code base. Runs only when asked: it starts a container and downloads an image of about
  1 GB on first use. Fixes findings only when the person asks for that too.
disable-model-invocation: true
allowed-tools: Bash(deploy/sonar/sonar-scan.sh), Bash(docker info*), Bash(docker ps -a --filter name=workspace-sonar-scan*)
---

# Sonar check

`deploy/sonar/sonar-scan.sh` does the deterministic work: it starts SonarQube, replaces the
default password, compiles the modules and analyses them through the Maven scanner, writes
`target/sonar/report.json` and removes its container and volumes, also after a failure. This
skill decides what each finding means.

## When

Only when a person asks for a Sonar or SonarQube scan. Not part of the `verify` skill or CI.

## Inputs

None. Docker must be running; `curl` and `python3` must be on `PATH`. The first run downloads
the image and the scanner plugin pinned in `deploy/sonar/sonar-scan.sh`. A run takes about
three minutes.

## Permissions

- Starts one local container published on 127.0.0.1 only, on a port Docker chooses.
- Compiles into the modules' `target/` and writes `target/sonar/`, which Git ignores.
- Edits source only when the person asked for fixes.
- Never pushes, comments on a pull request, deletes images or changes repository settings.

## Steps

1. Run `docker info`. If it fails, stop and report "Sonar not run: Docker is unavailable".
2. Run exactly `deploy/sonar/sonar-scan.sh`. Do not change the command or start SonarQube by
   hand.
3. Read the exit status: 0 no findings, 1 findings, 2 the scan could not run, also when its
   container could not be removed. For 2, report the failed step from its `NOT RUN` line;
   retry once at most. When the line says the container was left behind, the report is still
   complete; read it, and name the leftover container.
4. Read `target/sonar/report.json`. `analysedFiles` says what was examined: report a count
   that fell since the last scan, or a language missing from it, before any finding.
5. For each entry of `issues` and `hotspots`, open its location and decide whether it is real.
   Reproduce it where you can, for example with a unit test that reaches the reported line. A
   suspected false positive is reported with the rule, the location and why; never suppress it
   yourself.
6. Confirm the cleanup: `docker ps -a --filter name=workspace-sonar-scan` lists nothing.
7. Report and stop, unless the person asked for fixes as well.

When the person asked for fixes:

8. Fix each real finding, following the code style in `AGENTS.md`. A fix that changes
   behaviour gets a failing test first, by `docs/writing-tests.md`; one that does not is
   covered by the existing tests and the next scan. An approved exception is
   `// NOSONAR <rule>: <reason>` on the reported line, never `@SuppressWarnings`.
9. Run the `verify` skill, then the step 2 command again until it reports no findings other
   than approved exceptions.

## Completion evidence

Report, separating passed, failed and not run:

- each command with its exit status, and the last run's `analysedFiles` and measures;
- each finding with its rule, location and verdict, and, after fixes, the fix or the reason
  it stays;
- after fixes, the `verify` report;
- the cleanup check.

## Ask the person

- before the first image download on a metered or restricted network;
- for every suspected false positive, and before any `// NOSONAR`;
- when a fix would change behaviour, the contract in `workspace.yaml` or a migration that has
  been merged. Generated code is never edited: fix its source or report the finding.

## Not covered

Sonar here is SonarQube Community Build 26.12 with its default profile "Sonar way core". It
analyses the hand-written Java, main and test (263 rules), the four `pom.xml` (20), the
`Dockerfile` (18), the documentation page and its script, and the k6 script. Rules of the
larger profiles are not checked, so report a clean run as clean under these profiles.

- `application.yaml` is read, but the YAML profile holds no rule.
- Not analysed at all: the SQL migrations, the OpenAPI document, `compose.yaml` and the other
  files of the stack, the workflows, the shell scripts (shellcheck and actionlint check the
  last two) and the code generated under `target/`.
- No coverage is imported; JaCoCo reports it in the build.
- The quality gate judges new code against an earlier analysis, and a throwaway server has
  none. The findings decide, not the gate's `OK`.
