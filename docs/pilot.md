# Private pilot on a trusted computer

This is a local, operator-assisted pilot. Use a separate browser profile on a trusted, single-user machine. Keep the server on loopback. Do not forward its port. The ordinary preview is for fictional examples. The private pilot requires a one-time invitation and protects its listings, forms and JSON export. The license and runnable application source remain available to everyone who can reach the server.

## Set up a rehearsal

From the project root, use JDK 21 and Scala CLI 1.8.1. These POSIX shell commands prepare an empty, isolated local database. Repeat the shell setup in a second terminal for operator commands. Use a new file name for each rehearsal. Keep credentials off shared screens and out of logs.

```sh
umask 077
mkdir -p "$HOME/.roots"
db="$HOME/.roots/rehearsal.sqlite"
cp_roots=$(scala-cli compile scala --server=false --jvm system --print-class-path)
pilot() { java -cp "$cp_roots" roots.Main --db "$db" "$@"; }
pilot pilot-init
pilot pilot-serve --port 8000
```

The second call to `pilot-init` on an enrolled database preserves its data. Enrollment refuses an existing preview that contains listings, requests or rechecks. `pilot-serve` refuses an unenrolled file. Even plain `serve` requires a session on an enrolled file. The Python reference refuses pilot files. On POSIX, commands require owner-only pilot file permissions. Do not use shared folders or share the SQLite file.

## Give a participant access

1. Run `pilot invite` in the operator terminal. The output contains a revocation ID and one random invitation code. Use synthetic rehearsals until authorized to invite real people. Never put a code in a URL or a GitHub issue.
2. Open [the local pilot](http://127.0.0.1:8000/) in Chromium. Paste the code into the sign-in form. An unused code expires after 48 hours. A code can start one session, valid for at most eight hours. The cookie is Secure, HttpOnly, SameSite Strict and host-only. Browsers that reject secure cookies on loopback cannot use this local mode.
3. Check `pilot roster` for random IDs, status and expiration. Run `pilot revoke INVITATION_ID` to revoke an unused invitation or live session. Signing out also invalidates the session. Returning requires a new invitation. A revocation stops later requests. It cannot erase an already viewed page or previously saved copy.

The server stores digests of random secrets. It keeps no member names, email addresses or search history. The host operator can see the database and create credentials. Cookie scope covers a host across ports. Only run trusted local services on this computer. Close the browser profile after a shared-device session.

## Confirm a business

1. Inspect `pilot queue` and `pilot inspect LISTING_ID`. The [verification playbook](verification.md) covers the evidence standard. Verify the official website independently of the submission. A missing website can remain a lead. To add a corrected URL, withdraw the old pending record and resubmit for fresh review. Never use an employee's personal account as a substitute.
2. With authorization to contact the business, run `pilot owner-issue LISTING_ID https://example.invalid/contact` using its real public HTTPS contact page. Its host must match the verified website, allowing a www alias. Use a clean URL without query or fragment. The command only prints a code. It sends nothing. Reissuing a code invalidates the old one and any pending review.
3. Use an independently established business-controlled channel. Ask an authorized representative to return the code, confirm the exact proposed listing and voluntarily confirm the ownership description. Ask separately about restricted display, export and a public map pin. No response grants nothing. Do not request identity documents. A returned code demonstrates access to a channel. Reviewers must still assess authority, current ownership, evidence and permission.
4. After a valid return **and** explicit private display permission, run `pilot owner-confirm LISTING_ID pilot-only`. Supply the returned code at the hidden prompt. Use `pilot-and-export` only for explicit export permission. Append `--allow-pin` only with separate consent to map the listed customer address. A wrong code uses one of five attempts. Unused codes expire in 48 hours. Inspect via `pilot owner-status LISTING_ID`. Never save private messages, codes or contact details to the repository.

For a credit union, standard chess club or community organization, use the official organization evidence standard. Skip the ownership challenge. These resources default to pilot-only. Set `export_permitted` to JSON true only if independently authorized. Do not imply Asian ownership from community ties.

## Require independent review

The trusted operator issues a separate credential to each approved human reviewer with `pilot reviewer-issue`. Give each reviewer their own credential privately. Store the ID and assignment separately for `pilot reviewer-revoke REVIEWER_ID`. Credentials expire after 90 days. Use `pilot reviewer-roster` to inspect pseudonymous reviewer IDs, status and expiry without exposing credentials or digests. The inventory does not identify people. If the assignment is lost, do not guess that an active ID belongs to a particular reviewer; revoke uncertain credentials and reissue privately with permission. Distinct credentials cannot establish that two different people used them. The operator must verify independence, handle conflicts and supervise access. Use a trusted interactive terminal for secrets. Automated tests use standard input.

1. The first reviewer checks the exact listing and evidence against [the playbook](verification.md), including permission for the selected scope. Run `pilot review-check LISTING_ID /private/path/evidence.json` and supply the reviewer credential. The record stays pending.
2. The second reviewer inspects `pilot inspect LISTING_ID` and `pilot owner-status LISTING_ID`. Compare the source, authority, permission, address and optional coordinates independently. The latter command shows private evidence and a stage ID. Keep that output private. On disagreement leave it pending. A new first check generates a different stage ID.
3. Only after agreement, run `pilot review-approve LISTING_ID STAGE_ID` with the second credential. The application rejects a stale stage, a repeated reviewer ID, a changed submission, stale evidence, missing permission or an outstanding removal request. Both reviewer credentials must still be active when approving; if the first reviewer has been revoked or has expired, a fresh first review is required. The single-review preview command is disabled.
4. Check `pilot review-summary`, the signed-in directory and `pilot export`. Export contains only explicitly exportable records. A pilot-only record is absent even for signed-in users. A public release requires its own decision. The first of the source check and owner confirmation dates sets the 90-day lifetime. After that deadline, reopen and obtain a new confirmation and review.

For a confirmed removal, run `pilot withdraw LISTING_ID` immediately, then resolve the request using the [operator guide](operator.md). Revoke compromised credentials. Inspect prior reviews made with those credentials and withdraw or repeat any doubtful decisions. Revocation alone does not reverse past decisions.

## Before a network pilot

Obtain approval for invitations and hosting. Provide TLS on a dedicated origin, a production server, separately authenticated operator roles, tested recovery and retention procedures, a privacy notice and a safe reporting route for owners without a pilot account. Test screen readers and physical phones. Complete a restore drill and review source downloads. Never deploy this local server as an internet-facing service.
