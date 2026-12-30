"""Operator-only tools for the local CLI. Never expose these over HTTP."""

import json
from datetime import date


def register_commands(subparsers):
    subparsers.add_parser("review-summary", help="Show pending, overdue and correction counts")
    subparsers.add_parser("inspect", help="Inspect one active submission").add_argument("id")
    subparsers.add_parser("reopen", help="Return an expired listing to review").add_argument("id")


def review_summary(db, today=None):
    day = (today or date.today()).isoformat()
    counts = db.execute("""
        SELECT count(*) FILTER (WHERE status='pending') AS pending,
               count(*) FILTER (WHERE status='approved' AND checked_on<=? AND recheck_on>=?) AS current,
               count(*) FILTER (WHERE status='approved' AND recheck_on<?) AS overdue,
               (SELECT count(*) FROM corrections WHERE kind='removal') AS removal_requests,
               (SELECT count(*) FROM corrections WHERE kind='correction') AS correction_requests
          FROM listings
    """, (day, day, day)).fetchone()
    overdue = db.execute("""
        SELECT id, recheck_on FROM listings
         WHERE status='approved' AND recheck_on<? ORDER BY recheck_on, id
    """, (day,))
    return {"as_of": day, **dict(counts), "overdue_listings": [dict(row) for row in overdue]}


def inspect_listing(db, listing_id):
    row = db.execute("""
        SELECT id, status, resource_type, name, category, town, website, address,
               basis, source_url, checked_on, recheck_on, latitude, longitude
          FROM listings WHERE id=? AND status!='withdrawn'
    """, (listing_id,)).fetchone()
    if row is None:
        raise ValueError("No active listing with that ID")
    return dict(row)


def reopen(db, listing_id, today=None):
    """Record expiry and enqueue the same ID without carrying over approval."""
    day = (today or date.today()).isoformat()
    with db:
        db.execute("""CREATE TABLE IF NOT EXISTS reopen_log(
            listing_id TEXT NOT NULL, recheck_on TEXT NOT NULL, reopened_on TEXT NOT NULL)""")
        # The INSERT takes a write lock. Log and state transition commit together.
        logged = db.execute("""
            INSERT INTO reopen_log (listing_id, recheck_on, reopened_on)
            SELECT id, recheck_on, ? FROM listings
             WHERE id=? AND status='approved' AND recheck_on<?
        """, (day, listing_id, day))
        if logged.rowcount != 1:
            raise ValueError("Only expired, previously approved listings can be reopened")
        result = db.execute("""
            UPDATE listings SET status='pending', basis=NULL, source_url=NULL, checked_on=NULL,
                recheck_on=NULL, reviewer_note=NULL, latitude=NULL, longitude=NULL, visit_mode=NULL
             WHERE id=? AND status='approved' AND recheck_on<?
        """, (listing_id, day))
        if result.rowcount != 1:
            raise ValueError("Listing changed during reopen")
    return {"id": listing_id, "status": "pending"}


def handle_command(args, db):
    """Return False for commands handled by the main application."""
    try:
        if args.cmd == "review-summary":
            output = review_summary(db)
        elif args.cmd == "inspect":
            output = inspect_listing(db, args.id)
        elif args.cmd == "reopen":
            output = reopen(db, args.id)
        else:
            return False
    except ValueError as exc:
        raise SystemExit(str(exc)) from exc
    print(json.dumps(output, indent=2))
    return True
