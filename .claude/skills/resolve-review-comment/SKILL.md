---
name: resolve-review-comment
description: >
  Weighs a code review comment, from a person or an automated reviewer, against evidence and
  answers it with a verdict, the risk and the smallest safe fix. Use when someone pastes or
  links a review of this repository's code and asks what is right in it or how to answer it.
  It proposes; it changes code only when the person asks for the fix.
argument-hint: "[the review text, or a pull request number or link]"
metadata:
  authority: read-only
---

# Resolve review comment

A review is a list of claims, and a claim is settled by evidence, not by who made it or how
sure it sounds. The rules a claim is measured against are `AGENTS.md` and the documents it
names under `docs/`; where a review and they differ, they win until the person decides
otherwise.

## When

A review, a single comment or a list of findings about this repository arrives. Not for
reviewing a diff nobody has commented on.

## Inputs

The review text, and the commit or pull request it reviewed. If it names no commit, check
whether the code it quotes still exists before judging it.

## Permissions

- Reads code, history, CI results and documentation; runs tests and commands that change no
  tracked file. A probe that needs a changed file is undone, and `git status` shows it.
- Edits nothing on its own. Fixing is separate work, started only by the person's request.
- Posts no reply to the pull request; the answer goes to the person.

## Steps

1. Split the review into single claims, each with its location.
2. For each claim, look for a decision already made on the point: `docs/architecture.md`, the
   comment at the location, and the message of the commit that wrote the code
   (`git log -S'<text>' -- <path>`). A claim against a recorded decision is not thereby
   incorrect, but the answer quotes the decision and its reason.
3. Collect evidence: read the code the claim names, run a reproduction, and read the cited
   documentation at its source. Quote what you ran and its result. Reproductions here:
   - a unit or integration test that reaches the line, by `docs/writing-tests.md`;
   - for a claim about a query, its `sqlPreview` and the plan PostgreSQL chooses for it;
   - for "no test catches this", PIT on the class, or the break by hand;
   - for a claim about a rule, the ArchUnit test or guard script that enforces it.
4. Give each claim one verdict: **valid**, **partially valid** or **incorrect**. A claim that
   could neither be reproduced nor ruled out gets no verdict yet: leave it open as
   "insufficient evidence". An unreproduced claim is not an incorrect one.
5. State the risk if it stays as it is, and the smallest fix that closes it. Name a larger
   redesign separately, as optional.
6. Stop here unless the person asked for the fix ("apply", "fix", "go ahead").
7. When asked: for a change in behaviour, first write a test that fails on the current code;
   for a documentation-only correction, no test is needed. A change to an operation starts in
   `workspace.yaml`, by the `contract-first` skill. Make the fix, then run the `verify` skill
   before reporting. When the person also asks for a commit, the fix is folded into the commit
   it corrects, by the `commit` skill.

## Completion evidence

One answer per claim, in this order: Review Verdict, Risk, Fix Strategy, Refactored Code (only
the changed block), Why This Is Better. Each verdict carries its evidence: the command or test
and its result, or the file and method read. List the claims left as insufficient evidence
and what would settle them. After a fix, add the `verify` report.

## Ask the person

- before implementing anything the review proposes, unless they already asked for the fix;
- when a fix would change the contract in `workspace.yaml`, a merged migration, an ArchUnit
  rule, a guard or hook, the integration tests' context budget, or repository settings;
- when the review disagrees with `AGENTS.md`, a document under `docs/` or a recorded decision.
