# Preparing a source release

The software uses [AGPL-3.0-or-later](../LICENSE). See [COPYING.md](../COPYING.md) for scope and notices. The private development repository contains internal research in its history. Prepare a separate source snapshot locally and keep it private pending review. The packaging tool reads local Git objects and never publishes anything.

There are two separate archives to check.

| Archive | Contents | Source of files |
| --- | --- | --- |
| Release candidate from `tools/source_release.py` | Full development kit with tests and documentation | Explicit list of local Git index entries |
| Loopback preview at `/source.zip` | Runnable Scala application, static assets, license notices and `RUN.txt` | Fixed working tree paths read by `ApplicationFiles` in `scala/Main.scala` at startup |

Review both file lists when changing the runtime. Restart the preview after edits so its source download matches the running application. Compare each archive with its own expected contents.

## Build from the Git index

From the repository root, review `git diff --cached` and every path in `tools/source_release.py`. The allowlist includes the Scala 3 application and build settings, static assets, Python reference, tests, tooling, selected documentation and license files. Check any new dependencies and files before adding them. Exclude private notes, research, credentials, databases, submissions, generated build outputs and Git history.

With Git and Python 3.12+, choose a new ZIP path outside the checkout.

```sh
python tools/source_release.py --check
python tools/source_release.py ../roots-source.zip
python -m zipfile -l ../roots-source.zip
```

Compare the two SHA-256 values. Both commands use the Git index, including staged edits. Missing paths, unstaged changes to listed files, symbolic links and unresolved conflicts stop packaging. Sorted paths, fixed timestamps and uncompressed content make the bytes reproducible for the same staged files and modes. The allowlist controls paths. Review the contents of every shipped file for private information and third-party rights.

## Verify the extracted source

Use a fresh extraction directory. With JDK 21 and Scala CLI 1.8.1, build from the extracted source. Dependency resolution may access package repositories. A downloaded source ZIP can run directly without the original checkout.

```sh
python -m zipfile -e ../roots-source.zip ../roots-check
cd ../roots-check/ROOTs
sh tools/check.sh --full
```

Check that the Scala tests ran without skips. Follow [CONTRIBUTING.md](../CONTRIBUTING.md) to start the extracted application and check the sample and map. Confirm an empty database exports no records. Open the preview's [source notice](http://127.0.0.1:8000/source), download the application archive and check its file list. Stop the first preview, extract the download separately and follow its `RUN.txt` to verify it runs independently. Keep local build artifacts out of both archives. Rebuilding the full release candidate requires a Git index.

## Release decision

Record the exact ZIP hash, test results, license review and intended destination. Obtain explicit founder approval before publishing that snapshot. Any source change requires another build and review. Keep the private repository and its history separate. Before offering the application over a network, verify users can obtain the complete corresponding source for the version they run through the source notice. Include the build instructions and license notices. Listing data, operator evidence and private history stay outside the release.
