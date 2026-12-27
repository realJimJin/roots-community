# Contributing to ROOTs

Start with one local discovery task. Describe who needs it, what they can do afterward and how to verify the improvement. A small bug fix with a synthetic regression test is welcome. Keep changes on an isolated branch.

## Find a way to help

Check [open issues](https://github.com/realJimJin/roots-community/issues) for existing reports. Choose a small reproducible bug, improve an explanation, or suggest a measurable usability improvement. You do not need to know Scala to test keyboard navigation, improve documentation or review fictional examples. For larger changes, ask whether the change is useful before investing substantial effort.

Read our [AI policy](AI_POLICY.md), [community conduct](CODE_OF_CONDUCT.md), and [security policy](SECURITY.md). Please use the GitHub issue and pull request templates. See [how we triage issues](docs/triage.md). Keep security concerns out of public issues.

## Run and test

Use JDK 21, Scala CLI 1.8.1, Python 3.12+ and Git. Run commands from the repository root. Scala 3 is the primary application. [scala/project.scala](scala/project.scala) pins the compiler and dependencies. The first build downloads dependencies. Python provides the compatibility reference, tests and release tooling.

```sh
scala-cli run scala --server=false --jvm system -- serve --port 8000
```

Open [the synthetic examples](http://127.0.0.1:8000/sample) on your computer. Keep the server on loopback. Stop it with Ctrl+C.

The shortest path is one command with Scala CLI and JDK 21. Choose the level your change needs.

| Command | What runs | Additional tools |
| --- | --- | --- |
| `sh tools/check.sh` | Native Scala tests with fake dates and disposable fixtures | None |
| `sh tools/check.sh --full` | Scala, migrations, credential boundaries, real loopback HTTP and source packaging | Python 3.12+ and Git |
| `sh tools/check.sh --browser` | All of the above plus Chromium, touch and JavaScript-disabled flows | Python Playwright and Chromium, optionally `CHROMIUM_PATH` |

The script compiles the application and passes its classpath to the integration tests. Direct Python discovery without `ROOTS_SCALA_CP` skips Scala integration. Use [the pilot guide](docs/pilot.md) only with a disposable file for manual experiments.

## Useful first changes

- Reproduce a discovery problem using `/sample`. Write down the exact filter, screen width, expected result and observed result. Avoid real names or private screenshots.
- To change who can read a route, start in `tests/PilotWeb.test.scala`. Show both the intended access and the denied case. Keep the access decision independent of the database.
- To change approval behavior, first write an example in `tests/OwnerReview.test.scala`. Check map, list and export separately. Never require a contributor to obtain pilot credentials or a copy of a real directory.
- Keep pull requests focused on one user-visible problem. Explain any cost to operators, what an older database will do and how to undo the change. Discuss large additions before implementing them.

## Before asking for review

- Describe the change, include commands and outcomes, and call out skipped checks or remaining risks. Use synthetic examples in tests, screenshots and bug reports.
- Keep submissions, databases, operator notes and real identifying details out of Git. Preserve the [evidence standards](docs/verification.md), corrections, expiry and withdrawal behavior across the list, map and JSON export.
- Include only material you can contribute under [AGPL-3.0-or-later](LICENSE). Retain applicable attribution and read [COPYING.md](COPYING.md). The project license covers software. Listing data requires separate permission.
- For new build inputs, assets or tests, update the explicit file list in `tools/source_release.py`. Include any files needed to run the Scala application in `ApplicationFiles` in `scala/Main.scala` as well. Check both archives using the [source release procedure](docs/source-release.md). Keep internal materials and Git history private.

The maintainer reviews a separate source snapshot before any approved public release. Do not publish a development checkout, send pilot information to external tools or contact businesses as part of a contribution.

Contributions are welcome regardless of whether you use AI tools. Disclose assistance, understand the changes, and verify them yourself. Inspired by [Lichess's contribution guidance](https://github.com/lichess-org/lila/blob/master/CONTRIBUTING.md) and [Thibault's writing on limiting features](https://lichess.org/@/thibault/blog/we-dont-want-all-the-features/q3nOzv4n).
