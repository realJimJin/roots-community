# ROOTs · Greater Boston

ROOTs helps neighbors find Asian-owned businesses and local institutions, check why a place was included and take a useful next step. Phase 1 is a local Scala 3 application under [AGPL-3.0-or-later](COPYING.md). A fictional sample works without an account. Private pilot data requires an invitation. No paid API, tracking script or device location is needed.

## Try it

Use JDK 21 and Scala CLI 1.8.1. If you already have the source, run the last line from the project root. The first build downloads the compiler, SQLite JDBC and ujson. Python is optional for running the application.

```sh
git clone https://github.com/realJimJin/roots-community.git
cd roots-community
scala-cli run scala --server=false --jvm system -- serve
```

Open [the sample view](http://127.0.0.1:8000/sample). Choose **Chess club**, search, open the Cambridge pin and follow it to the list. All eleven examples are fictional. They never enter SQLite, the review queue or the JSON export. On a fresh database, the [directory](http://127.0.0.1:8000/) starts empty. Choose **Suggest a place** to send a local entry for review. Stop with Ctrl+C. For startup errors or a clean disposable database, see [clean-start troubleshooting](CONTRIBUTING.md#clean-start-troubleshooting).

Filter by **How to visit** to find walk-in venues, appointments, scheduled sessions, delivery, mobile services or online options. Delivery, mobile and online results identify the town served without exposing a work address. The map is a locally drawn schematic. Only reviewed public locations with confirmed coordinates get pins. All results remain available in the list, including when JavaScript is off. A street map link sends the public address to OpenStreetMap when selected.

## Run a private pilot

Use the [pilot guide](docs/pilot.md) to enroll a separate, empty database and sign in locally. One-time invitations require no participant profile. Business listings need a returned code from a verified business channel, permission for the specific use, and approval by two different reviewer credentials. Reviewers must check ownership evidence and authority independently. Clubs and credit unions use official institutional evidence.

## Review and export

In a second terminal at the same project root, inspect the default queue.

```sh
scala-cli run scala --server=false --jvm system -- review-summary
scala-cli run scala --server=false --jvm system -- queue
```

The [operator guide](docs/operator.md) covers local commands. Use the [verification playbook](docs/verification.md) for evidence. Business ownership needs explicit evidence. Standard chess clubs, credit unions and other organizations use official sources and carry no ownership claim. Approval is manual. The `export` command and [JSON endpoint](http://127.0.0.1:8000/export.json) use the same visibility rules as the list and map, with an additional permission check for pilot exports.

The ordinary preview is unauthenticated. Enroll a separate file with `pilot-init` before adding real records. Use a trusted machine and keep it on loopback. Use the default `data/roots.sqlite` for synthetic tests. Pass `--db PATH` before a command for a separate operator database. Back up older databases and check their permissions before opening them. The first connection upgrades older schemas in place. On POSIX the Scala CLI entry point creates new database files with owner-only access. Keep real intake, evidence, backups and private notes outside Git.

## Build and test

[Scala settings](scala/project.scala) pin the compiler and application dependencies. The application uses the JDK HTTP server, server-rendered HTML, a local CSS and JavaScript interface, and SQLite. The earlier Python prototype remains a compatibility reference. [Lichess engineering notes](docs/lichess-engineering.md) explain the choices.

```sh
sh tools/check.sh
```

See [CONTRIBUTING.md](CONTRIBUTING.md) to run the cross-runtime and Chromium tests. Keep this local until network security, permissions, verified listings and real-device accessibility have been checked.

## Contribute

ROOTs welcomes small, useful contributions: code, documentation, accessibility testing, and thoughtful feedback. Start with [Issues](https://github.com/realJimJin/roots-community/issues) and [CONTRIBUTING.md](CONTRIBUTING.md). Read the [AI policy](AI_POLICY.md), [security policy](SECURITY.md), and [community conduct](CODE_OF_CONDUCT.md). This project has been developed with AI assistance, and human review remains essential. No private pilot data is required to contribute.

## Source and data

The [source notice](http://127.0.0.1:8000/source) in the Scala preview offers the runnable application source with the [GNU Affero General Public License](LICENSE). Review the [full release procedure](docs/source-release.md) for the development kit with tests. Source licensing and permission to share directory data are separate. Never distribute the private repository history, research, operator database or review evidence with the software.
