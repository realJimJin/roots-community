import argparse
import io
import json
import subprocess
import sys
import tempfile
from pathlib import Path
import unittest
from contextlib import closing, redirect_stdout
from datetime import date, timedelta

from roots.core import connect, discover, request_correction, resolve_correction, review, submit, withdraw
from roots.operator import handle_command, inspect_listing, register_commands, reopen, review_summary


class OperatorTest(unittest.TestCase):
    def setUp(self):
        self.db = connect(":memory:")
        self.addCleanup(self.db.close)
        self.day = date(2026, 1, 1)
        self.expiry = self.day + timedelta(days=90)
        self.overdue = self.expiry + timedelta(days=1)
        self.details = dict(name="Synthetic club", town="Boston", category="Chess & recreation",
                            resource_type="chess_club", website="https://example.invalid",
                            address="Fixture public address")
        self.id = submit(self.db, self.details)
        self.evidence = dict(basis="official organization source", type_confirmed=True,
                             location_current=True, publication_permitted=True, address_public=True,
                             reviewed_by_human=True, reviewer_note="private fixture",
                             source_url="https://example.invalid/source",
                             checked_on=self.day.isoformat(), coordinates_verified=True,
                             latitude=42.35, longitude=-71.07)

    def test_operator_dispatch_and_pending_details(self):
        parser = argparse.ArgumentParser()
        commands = parser.add_subparsers(dest="cmd")
        commands.add_parser("queue")
        register_commands(commands)
        self.assertFalse(handle_command(parser.parse_args(["queue"]), self.db))
        for cmd in (["review-summary"], ["inspect", self.id]):
            with redirect_stdout(io.StringIO()) as output:
                self.assertTrue(handle_command(parser.parse_args(cmd), self.db))
            data = json.loads(output.getvalue())
            if cmd[0] == "review-summary":
                self.assertEqual(data["pending"], 1)
                self.assertEqual(data["overdue_listings"], [])
            else:
                self.assertEqual({key: data[key] for key in self.details}, self.details)
                self.assertNotIn("reviewer_note", data)
        with self.assertRaisesRegex(SystemExit, "Only expired"):
            handle_command(parser.parse_args(["reopen", self.id]), self.db)
        self.assertEqual(discover(self.db), [])

    def test_cli_prioritizes_removals_without_changing_listing_state(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "queue.sqlite"
            with closing(connect(path)) as db:
                ident = submit(db, self.details)
                review(db, ident, self.evidence, self.day)
                second = submit(db, dict(self.details, name="Second synthetic club"))
                review(db, second, self.evidence, self.day)
                correction = request_correction(db, ident, "correction", "routine", self.day)
                older = request_correction(db, ident, "removal", "urgent", self.day + timedelta(days=1))
                tied = request_correction(db, second, "removal", "urgent", self.day + timedelta(days=2))
                later = request_correction(db, ident, "removal", "urgent", self.day + timedelta(days=2))
                def queue():
                    run = subprocess.run([sys.executable, "-m", "roots", "--db", str(path), "corrections"],
                                         text=True, capture_output=True, check=True)
                    return [r["id"] for r in json.loads(run.stdout)]
                expected = [older, *sorted([tied, later]), correction]
                self.assertEqual(queue(), expected)
                self.assertEqual(len(discover(db, today=self.day + timedelta(days=2))), 2)
                withdraw(db, ident)
                self.assertEqual(queue(), expected)
                resolve_correction(db, older)
                self.assertEqual(queue(), expected[1:])
                self.assertEqual(len(discover(db, today=self.day + timedelta(days=2))), 1)

    def test_python_cli_clears_reviewed_access_mode_across_expiry_and_withdrawal(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "mixed.sqlite"
            proof_path = path.with_name("proof.json")
            with closing(connect(path)) as db:
                ident = submit(db, self.details)
                old = date.today() - timedelta(days=91)
                review(db, ident, dict(self.evidence, checked_on=old.isoformat()), old)
                with db:
                    # Model an access mode previously verified by the Scala runtime.
                    db.execute("UPDATE listings SET visit_mode='scheduled' WHERE id=?", (ident,))
            def cli(*args):
                subprocess.run([sys.executable, "-m", "roots", "--db", str(path), *args],
                               capture_output=True, text=True, check=True)
            def status():
                with closing(connect(path)) as db:
                    return tuple(db.execute(
                        "SELECT status,visit_mode FROM listings WHERE id=?", (ident,)).fetchone())
            self.assertEqual(status(), ("approved", "scheduled"))  # opening preserves existing approval
            cli("reopen", ident)
            self.assertEqual(status(), ("pending", None))
            with closing(connect(path)) as db, db:
                # An older Python version could have left this stale value when reopening.
                db.execute("UPDATE listings SET visit_mode='scheduled' WHERE id=?", (ident,))
            proof_path.write_text(json.dumps(dict(self.evidence, checked_on=date.today().isoformat(),
                                                   visit_mode="appointment", visit_mode_verified=True)))
            cli("review", ident, str(proof_path))
            self.assertEqual(status(), ("approved", None))
            with closing(connect(path)) as db, db:
                db.execute("UPDATE listings SET visit_mode='scheduled' WHERE id=?", (ident,))
            cli("withdraw", ident)
            self.assertEqual(status(), ("withdrawn", None))

    def test_overdue_boundary_and_private_summary(self):
        review(self.db, self.id, self.evidence, self.day)
        for kind in ("correction", "removal"):
            request_correction(self.db, self.id, kind, "private request", today=self.day)
        counts = review_summary(self.db, self.expiry)
        self.assertEqual((counts["current"], counts["overdue"]), (1, 0))
        self.assertEqual((counts["correction_requests"], counts["removal_requests"]), (1, 1))
        self.assertNotIn("private", json.dumps(counts))
        with self.assertRaises(ValueError):
            reopen(self.db, self.id, self.expiry)
        counts = review_summary(self.db, self.overdue)
        self.assertEqual((counts["current"], counts["overdue"]), (0, 1))
        self.assertEqual(counts["overdue_listings"], [{"id": self.id, "recheck_on": self.expiry.isoformat()}])
        self.assertEqual(discover(self.db, today=self.overdue), [])

    def test_reopen_requires_fresh_review_and_preserves_outstanding_requests(self):
        review(self.db, self.id, self.evidence, self.day)
        request_id = request_correction(self.db, self.id, "removal", "fixture", self.day)
        self.assertEqual(reopen(self.db, self.id, self.overdue)["status"], "pending")
        self.assertEqual(review_summary(self.db, self.overdue)["removal_requests"], 1)
        row = self.db.execute("SELECT * FROM listings WHERE id=?", (self.id,)).fetchone()
        for field in ("source_url", "checked_on", "recheck_on", "basis", "latitude", "longitude", "reviewer_note"):
            self.assertIsNone(row[field])
        self.assertEqual(row["resource_type"], "chess_club")
        self.assertEqual(discover(self.db, today=self.overdue), [])
        with self.assertRaises(ValueError):
            reopen(self.db, self.id, self.overdue)
        log = [tuple(r) for r in self.db.execute("SELECT * FROM reopen_log")]
        self.assertEqual(log, [(self.id, self.expiry.isoformat(), self.overdue.isoformat())])
        fresh = dict(self.evidence, checked_on=self.overdue.isoformat())
        with self.assertRaisesRegex(ValueError, "removal request"):
            review(self.db, self.id, fresh, self.overdue)
        self.assertEqual(inspect_listing(self.db, self.id)["status"], "pending")
        self.assertEqual(discover(self.db, today=self.overdue), [])
        self.assertEqual(review_summary(self.db, self.overdue)["removal_requests"], 1)
        resolve_correction(self.db, request_id)
        self.assertEqual(review_summary(self.db, self.overdue)["removal_requests"], 0)
        self.assertEqual(discover(self.db, today=self.overdue), [])
        with self.assertRaises(ValueError):
            review(self.db, self.id, self.evidence, self.overdue)
        review(self.db, self.id, fresh, self.overdue)
        self.assertEqual(discover(self.db, today=self.overdue)[0]["id"], self.id)

    def test_missing_or_withdrawn_cannot_be_inspected_or_reopened(self):
        review(self.db, self.id, self.evidence, self.day)
        withdraw(self.db, self.id)
        for listing_id in (self.id, "unknown"):
            with self.assertRaises(ValueError):
                inspect_listing(self.db, listing_id)
            with self.assertRaises(ValueError):
                reopen(self.db, listing_id, self.overdue)
        self.assertEqual(review_summary(self.db, self.overdue)["overdue"], 0)

    def test_reopen_and_change_log_commit_together(self):
        review(self.db, self.id, self.evidence, self.day)
        self.db.execute("""
            CREATE TRIGGER block_reopen BEFORE UPDATE OF status ON listings
            BEGIN SELECT RAISE(IGNORE); END
        """)
        with self.assertRaisesRegex(ValueError, "changed"):
            reopen(self.db, self.id, self.overdue)
        self.assertEqual(inspect_listing(self.db, self.id)["status"], "approved")
        self.assertEqual(self.db.execute("SELECT count(*) FROM reopen_log").fetchone()[0], 0)
