# Keeping ROOTs issues useful

The issue tracker is for work on the software. It is not an owner-verification log, a member directory, or a place to store personal information. For vulnerabilities, follow [SECURITY.md](../SECURITY.md).

## Classify first, then choose work

Use a small set of overlapping labels, rather than making every issue fit a single category:

| Label | Meaning |
| --- | --- |
| bug | Reproducible behavior differs from intended behavior |
| improvement | Small change to an existing feature |
| enhancement | New capability that needs a demonstrated user need |
| good first issue | Bounded problem, named starting point and testable outcome |
| no scala | Contributor can complete the work without Scala |
| nontechnical | Documentation, design notes or usability testing |
| accessibility | Keyboard, screen reader, touch or readable interface |
| privacy | Non-sensitive work to improve consent or public projection; vulnerabilities go to private reporting |
| ci | Build, automated test or contributor checks |
| needs reproduction | Not yet reproducible |
| help wanted | Maintainer welcomes an external contribution |

Existing default GitHub labels remain available. Do not label a ticket good first issue simply because it is small; give it a clear entry point and an objective completion check.

## Lifecycle

1. Search existing issues; close true duplicates with a pointer to the original.
2. Confirm a bug using fictional data, or make the proposed need concrete. Apply the appropriate labels. Ask for a minimal reproduction when necessary.
3. A small improvement may be claimed in a comment. Discuss broad changes first; don't treat an assigned ticket as a guarantee of a merge.
4. Open one focused PR linked to the issue. Include AI disclosure and evidence of testing under [AI_POLICY.md](../AI_POLICY.md). A draft is fine while verification is incomplete.
5. Run the automated checks and review the actual diff; CodeRabbit is an additional reviewer, not the authority on approval. Close an issue only when the fix is merged or a clear decision is recorded.
6. If an issue stalls, remove the assignee after checking with them rather than shaming them. Prioritize real user outcomes over activity counts.

Inspired by [Lichess's labels](https://github.com/lichess-org/lila/labels) and [contribution guide](https://github.com/lichess-org/lila/blob/master/CONTRIBUTING.md). The process is intentionally smaller than Lila's production-scale setup. Add more categories only when the tracker grows enough to need them.
