# Reviewing ROOTs submissions locally

For actual pilot records, begin with [private pilot enrollment](pilot.md). The setup below uses a synthetic preview. The review commands require trusted access to the SQLite database. Protect the database, evidence files, backups and terminal output. Treat suggestions and links as untrusted. The browser cannot run review commands.

## Open the right database

Use JDK 21 and Scala CLI 1.8.1. From the repository root, run this setup in each terminal. Use the same database path for the server and reviewer. The preview example creates a private working directory outside the checkout. If you already have a database, back it up before opening it and set `db` to its existing path.

```sh
umask 077
mkdir -p "$HOME/.roots"
db="$HOME/.roots/preview.sqlite"
roots_cli() { scala-cli run scala --server=false --jvm system -- "$@"; }
roots_cli --db "$db" review-summary
```

An unused path starts an empty directory. If you expect pending records and see none, check the path before reentering data. To use the suggestion form against this database, run `roots_cli --db "$db" serve --port 8000` in a separate terminal. Keep the unauthenticated preview on loopback.

## Work the queue

1. Read `review-summary` for pending, visible and expired counts, outstanding requests and the oldest overdue listings.
2. Check `roots_cli --db "$db" corrections` for urgent removals. Unresolved removal requests appear first, followed by routine corrections; each group is ordered by oldest request date, then request ID. A request has its own `id` and a separate `listing_id`. A request by itself leaves the listing visible until expiry or withdrawal.
3. For a verified removal, run `roots_cli --db "$db" withdraw LISTING_ID` first. Confirm the listing is absent from `roots_cli --db "$db" export`. Then delete the handled request with `roots_cli --db "$db" resolve-correction REQUEST_ID`. If review shows removal is unwarranted, resolve the request without withdrawing the listing.
4. For a confirmed change to submitted details, withdraw the old record and submit a corrected replacement for fresh review. Resolve the handled request. Keep unresolved disputes pending.
5. Use `roots_cli --db "$db" queue` to find pending IDs and `roots_cli --db "$db" inspect LISTING_ID` to read an entry. Follow the [verification playbook](verification.md) before approving it. An outstanding removal request blocks reapproval. Resolving a request never approves a listing.

Replace the uppercase placeholders with the corresponding IDs. Discovery includes only current approvals. Pilot exports require additional express permission. Keep exports private until redistribution rights are confirmed.

## Recheck expired approvals

Evidence remains current through the recheck date. Starting the next day, discovery and export hide the listing automatically. Use `roots_cli --db "$db" reopen LISTING_ID` to return the record to pending. Reopening retains submitted details, the ID and outstanding requests. It clears the previous approval, coordinates, access mode and reviewer note. Verify the source, location and customer access again. The Python compatibility CLI cannot grant a reviewed access mode; its approval leaves the mode unspecified.

The local `reopen_log` stores the listing ID, previous recheck date and reopening date in the same transaction as the status change. It tracks only reopenings and contains no reviewer identity.

## Pilot owner queue

For an already initialized private pilot file, run `roots_cli --db "$pilot_db" owner-queue`. This is a read-only operator command, not a preview or web route. It requires an existing owner-only pilot database and includes only pending business IDs, current owner status, the applicable challenge expiry (Unix seconds) or consent expiry (inclusive date), review state and a boolean removal flag. It does not include contact details, source evidence, reviewer identity or notes.

Outstanding removals are listed first. Within each group, confirmed owners awaiting the second check come first, then confirmed owners without a first check, expired or locked statuses for operator review, unconfirmed owners, and pending owner responses. Within an equally actionable group, the earliest applicable deadline comes first, then listing ID; no deadline sorts last. These are status indicators, not approval or instructions to issue a new challenge. Resolve or investigate removals before approval, and inspect the private evidence and permissions separately. This command never grants permission, resolves a request, issues a challenge, approves a listing or changes the export.
