"""Exercise the real operator entry point with disposable, synthetic records."""

import json
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from datetime import date, timedelta
from pathlib import Path

from roots.core import connect, request_correction, review, submit


class CLIPrivacyTests(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.path = Path(work.name) / "private.sqlite"

    def cli(self, *args):
        result = subprocess.run(
            [sys.executable, "-m", "roots", "--db", str(self.path), *args],
            cwd=Path(__file__).resolve().parents[1],
            capture_output=True, text=True, timeout=15, check=True,
        )
        self.assertEqual(result.stderr, "")
        return json.loads(result.stdout)

    def test_export_excludes_pending_and_expired_addresses_across_cli_reopen(self):
        old = date.today() - timedelta(days=100)
        with closing(connect(self.path)) as db:
            pending = submit(db, dict(name="Private pending fixture", town="Boston",
                                      category="Groceries", address="Pending address"))
            expired = submit(db, dict(name="Expired fixture", town="Boston",
                                      category="Education", resource_type="organization",
                                      address="Former venue"))
            review(db, expired, dict(
                basis="official organization source", type_confirmed=True,
                source_url="https://example.invalid/old", checked_on=old.isoformat(),
                publication_permitted=True, reviewed_by_human=True, location_current=True,
                address_public=True, latitude=42.35, longitude=-71.07,
                coordinates_verified=True, reviewer_note="Internal review note",
            ), today=old)
            request_correction(db, expired, "removal", "Private removal reason", today=old)

        self.assertEqual(self.cli("export"), [])
        self.assertEqual(self.cli("inspect", pending)["address"], "Pending address")
        summary = self.cli("review-summary")
        self.assertEqual((summary["overdue"], summary["pending"], summary["removal_requests"]),
                         (1, 1, 1))
        for private in ("Pending address", "Former venue", "Private removal reason",
                        "Internal review note", "example.invalid", "-71.07"):
            self.assertNotIn(private, json.dumps(summary))
        self.assertEqual(self.cli("reopen", expired)["status"], "pending")
        self.assertEqual(self.cli("export"), [])
        new_summary = self.cli("review-summary")
        self.assertEqual((new_summary["pending"], new_summary["removal_requests"]), (2, 1))
        self.assertIsNone(self.cli("inspect", expired)["latitude"])
