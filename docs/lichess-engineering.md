# How Lichess grew and what ROOTs can use

Research reviewed 27 December 2026. The first two sections describe Lichess. The last section proposes choices for ROOTs.

## What Thibault Duplessis actually chose

Duplessis started Lichess as a hobby in 2010. The first site let players move pieces before it could even enforce legal moves. He opened the source and volunteers gradually joined development and administration. The [project history](https://lichess.org/about) documents this sequence and the role of donations. His [retired codebase](https://github.com/ornicar/lichess-old) records an earlier PHP 5.3, Symfony2 and jQuery implementation.

In a [2017 answer on Haskell and Scala](https://www.reddit.com/r/chess/comments/7fnc3b/comment/dqdd89f/), Duplessis explained why a small team needed help from the compiler as the application grew. He valued strong typing and functional programming to control mutable state and side effects. He saw similar strengths in Haskell. Access to the Java ecosystem through the JVM tipped his choice toward Scala. This explains a decision for Lichess. It leaves room for other projects to weigh their own constraints.

In the [same AMA](https://www.reddit.com/r/chess/comments/7fnc3b/i_started_lichessorg_as_a_hobby_side_project_ama/), he described an early advantage for a site with few simultaneous visitors. A person could immediately play the computer without registering or waiting for an opponent. He also credited luck. The useful question for ROOTs is what the first visitor can accomplish alone.

## How the system fits together

The [Lila README](https://github.com/lichess-org/lila#readme) and [official source inventory](https://lichess.org/source) describe the following division of work.

| Responsibility | Lichess implementation |
| --- | --- |
| Chess rules | ScalaChess isolates pure game logic from HTTP, persistence and rendering. |
| Web application | Scala 3, Liplay (a modified Play 2.8), ScalaTags templates, Futures and Pekko Streams. |
| Browser | TypeScript, Snabbdom and SCSS. Chessground implements the interactive board. |
| Live games | A separate WebSocket service communicates through Redis. |
| Game history and search | MongoDB stores games. Elasticsearch indexes them. |
| Analysis | Stockfish runs on a distributed pool of donated compute. |

Duplessis [explained the Scala 3 migration](https://lichess.org/forum/lichess-feedback/upgrading-lichess-to-scala3) in terms of long-term maintenance, performance and extensibility. His [blog index](https://lichess.org/@/thibault/blog) records a temporary return to Scala 2 in December 2022. Its July 2023 entry on feature selection asks whether extra code earns its maintenance cost. Lila's [licensing notes](https://github.com/lichess-org/lila/blob/master/COPYING.md) specify AGPL-3.0-or-later by default and list exceptions.

## Applying this to Phase 1

1. **Give one visitor a complete task.** Someone looking for standard chess should be able to find a club, check its official source and open the venue details without an account or an active social network. A club can qualify as a community resource without an ownership claim.
2. **Start Scala 3 at the trust boundary.** Model business ownership evidence and organization evidence as different types. Give the visibility function an explicit review state and date. Its only successful output should be an allowlisted public record shared by the list, map and export. A reviewer still checks the source and permission.
3. **Keep migration reversible.** Use synthetic examples to compare Scala with the existing Python behavior on the expiry boundary, withdrawal, missing evidence and private fields. Investigate every difference. Retain the working implementation until the replacement passes the same end-to-end checks.
4. **Keep operations small.** Aim for one deployable application and SQLite through the pilot. Add a search service only if measured search quality or latency warrants it. A directory visit needs no live game socket or compute cluster.
5. **Make the software independently runnable.** Ship build instructions, tests, synthetic fixtures and license notices together. Exclude private review data and research history. Follow the [source release checklist](source-release.md) before any approved public release.

Revisit these choices after ten pilot participants attempt a task. Record time to a useful result, actual visits, failed searches and operator minutes per correction. Use failures to choose the next change.

## Design review for the private pilot

The [Lila README](https://github.com/lichess-org/lila#readme) separates chess rules from the web application. Duplessis's [July 2023 post listing](https://lichess.org/@/thibault/blog) asks developers to weigh each feature against its ongoing cost. The following choices are our own adaptations for ROOTs.

| Problem | Smallest mechanism we use | A contribution that would help |
| --- | --- | --- |
| A visitor arrives before the directory has listings | A read-only fictional sample demonstrates one complete search on a fresh checkout. | Test a keyboard-only trip from a filter to a place and back. |
| New routes could reveal a pilot record | A Scala enum makes guest access an explicit list. The pure access decision can be tested without an HTTP server. | Add a route and show a guest cannot retrieve its data. |
| A community may decline to share its records | Browser visibility, export and map permission have separate checks. The source license covers the application. | Prove a display-only record stays out of exported JSON. |
| A volunteer wants to help without seeing private data | One local command exercises Scala fixtures, expiry boundaries and authorization. No production database, hosted service or signup is needed. | Submit one failing example, a small fix and a passing test. |
| Maintenance consumes organizer time | Keep one Scala process, one SQLite database per pilot and a single typed directory projection. | Measure minutes per confirmation and correction before adding automation. |

After the first ten participants, compare task completion, useful visits and review workload. Remove steps that add friction without protecting consent or accuracy. Publish a clean source snapshot only after approval. Give contributors a practical path to report a bug, reproduce it locally and verify a fix without disclosing any real listing.
