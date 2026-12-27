"""Regression tests for local intake capacity, concurrent withdrawal and local assets."""
import tempfile
import threading
import unittest
from contextlib import closing
from datetime import date
from http.server import HTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import urlopen

from roots.__main__ import handler
from roots.core import connect, request_correction, resolve_correction, review, submit, withdraw


class RequestGuardTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "requests.sqlite"
        self.db = connect(self.path)
        self.addCleanup(self.db.close)
        self.id = submit(self.db, dict(name="Test listing", town="Boston", category="Education"))
        review(self.db, self.id, dict(
            basis="explicit credible verification", source_url="https://example.invalid/source",
            checked_on=date.today().isoformat(), ownership_explicit=True, reviewed_by_human=True,
            location_current=True, address_public=True, publication_permitted=True,
            reviewer_note="Synthetic",
        ))

    def test_full_correction_queue_still_accepts_removals(self):
        ids = [request_correction(self.db, self.id, "correction", "Test") for _ in range(100)]
        with self.assertRaisesRegex(ValueError, "queue is full"):
            request_correction(self.db, self.id, "correction", "Test")
        request_correction(self.db, self.id, "removal", "Take down")
        resolve_correction(self.db, ids[0])
        request_correction(self.db, self.id, "correction", "Replacement")
        counts = dict(self.db.execute("SELECT kind, count(*) FROM corrections GROUP BY kind"))
        self.assertEqual(counts, {"correction": 100, "removal": 1})

    def test_withdrawal_committed_immediately_before_insert(self):
        # Commit on a second connection between validation and the actual SQLite
        # write, without timing assumptions about thread scheduling.
        with closing(connect(self.path)) as operator:
            def before_write(sql):
                if sql.strip().upper().startswith("INSERT INTO CORRECTIONS"):
                    withdraw(operator, self.id)

            self.db.set_trace_callback(before_write)
            with self.assertRaisesRegex(ValueError, "no longer available"):
                request_correction(self.db, self.id, "removal", "Stale request")
            self.db.set_trace_callback(None)
            self.assertEqual(operator.execute("SELECT status FROM listings").fetchone()[0], "withdrawn")
            self.assertEqual(operator.execute("SELECT count(*) FROM corrections").fetchone()[0], 0)


class LocalAssetsTest(unittest.TestCase):
    def test_static_allowlist_and_content_types(self):
        with tempfile.TemporaryDirectory() as tmp:
            with HTTPServer(("127.0.0.1", 0), handler(Path(tmp) / "test.sqlite")) as server:
                worker = threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True)
                worker.start()
                try:
                    base = f"http://127.0.0.1:{server.server_port}/static/"
                    assets = {"roots.css": "text/css", "map.js": "text/javascript",
                              "neighborhood.svg": "image/svg+xml"}
                    for name, expected in assets.items():
                        with self.subTest(asset=name), urlopen(base + name, timeout=4) as response:
                            self.assertEqual(response.status, 200)
                            self.assertEqual(response.headers.get_content_type(), expected)
                            self.assertEqual(response.headers["X-Content-Type-Options"], "nosniff")
                            self.assertTrue(response.read().strip())
                    with self.assertRaises(HTTPError) as error:
                        urlopen(base + "../core.py", timeout=4)
                    self.assertEqual(error.exception.code, 404)
                finally:
                    server.shutdown()
                    worker.join()
