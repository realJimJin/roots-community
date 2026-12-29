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

## Localization contributions

Before translating the interface, agree on a small glossary. The Scala preview is authoritative: [labels and controls](scala/Views.scala) and [category, resource and visit values](scala/Domain.scala). Review the fictional `/sample` route rather than a private directory.

| Current English labels | Meaning to preserve |
| --- | --- |
| Search; Category; Town; Type; How to visit | Search text, service category, municipality, resource class and primary access method are distinct filters. |
| All categories; All towns; All types; All options; Clear filters; Clear all filters | These mean unrestricted filtering or resetting selections, not deleting records. |
| Food & drink; Groceries; Fitness; Healthcare; Professional services; Retail; Education; Banking & credit unions; Chess & recreation; Home & design; Home improvement; Technology; Other | Use one label consistently for each service category. Home design and home improvement remain separate. |
| Business; Credit union; Chess club; Organization or bank | Resource types describe different evidence requirements. Chess club refers to standard international chess. |
| Community organization; Financial institution | List-card labels for organizations; neither implies Asian ownership. |
| Walk in; By appointment; Scheduled sessions; Delivery; Comes to you; Online | Primary access modes, not guarantees of hours or availability. An unknown mode stays unspecified. |
| Delivers to; Serves; Available in | Service-town wording for address-free delivery, mobile and online listings, respectively. Do not imply a walk-in destination. |
| List; Map; Both; List only; Fit results; Zoom in; Zoom out; Close map detail | Keep the same accessible names/meaning as the corresponding controls. A list-only result does not have a reviewed map pin. |
| Sample view; Sample only; No matching places | Sample content is fictional. An empty filtered result means the filters found no matches, not that the town lacks a service. |
| Ownership evidence; Organization source; Request correction or removal | In a reviewed directory, business ownership needs explicit current evidence and permission; community resources have an official source, not an ethnic-ownership claim. A request is not an immediate change. |

Before asking for localization review:

- Keep the English category and town filter values, resource-type and visit-mode keys, IDs, form field names and URLs stable; preserve the existing matching and export behavior. Translate interface labels, not stored names, public addresses, evidence or permission decisions. Localized search is a separate design question.
- Have a fluent human reviewer check the glossary and terminology in context, including the distinction between a business and community resource. Have an independent reviewer check the same fictional flows and resolve disagreements before release. Record locale, version and remaining questions; disclose AI assistance.
- Check the page language attribute, visible controls and accessible names (including the skip link, map pin and map controls), text expansion on a narrow screen, keyboard focus and the list-only route with JavaScript disabled. Check zero, one and multiple result counts and resetting filters.
- Keep private invitation codes, reviewer notes and correction payloads out of screenshots, translations and external tools. Do not translate a private pilot by copying its data. Use synthetic examples from a disposable database, as described in [the verification playbook](docs/verification.md).

A first language pilot could propose Simplified Chinese for the fictional sample, its filters, results and map/list controls only. Agree on the glossary and bilingual human review before implementation; keep intake, authenticated pages and storage/API changes out of that proposal. No language or translated ownership claim is approved by this checklist.

## Before asking for review

- Describe the change, include commands and outcomes, and call out skipped checks or remaining risks. Use synthetic examples in tests, screenshots and bug reports.
- Keep submissions, databases, operator notes and real identifying details out of Git. Preserve the [evidence standards](docs/verification.md), corrections, expiry and withdrawal behavior across the list, map and JSON export.
- Include only material you can contribute under [AGPL-3.0-or-later](LICENSE). Retain applicable attribution and read [COPYING.md](COPYING.md). The project license covers software. Listing data requires separate permission.
- For new build inputs, assets or tests, update the explicit file list in `tools/source_release.py`. Include any files needed to run the Scala application in `ApplicationFiles` in `scala/Main.scala` as well. Check both archives using the [source release procedure](docs/source-release.md). Keep internal materials and Git history private.

The maintainer reviews a separate source snapshot before any approved public release. Do not publish a development checkout, send pilot information to external tools or contact businesses as part of a contribution.

Contributions are welcome regardless of whether you use AI tools. Disclose assistance, understand the changes, and verify them yourself. Inspired by [Lichess's contribution guidance](https://github.com/lichess-org/lila/blob/master/CONTRIBUTING.md) and [Thibault's writing on limiting features](https://lichess.org/@/thibault/blog/we-dont-want-all-the-features/q3nOzv4n).
