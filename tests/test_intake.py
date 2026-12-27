import json
import re
import tempfile
import threading
import unittest
from datetime import date
from http.server import HTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from roots.core import connect, submit, review, resolve_correction
from roots.__main__ import handler


class IntakeTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.path = str(Path(self.temp.name) / "test.sqlite")
        with connect(self.path) as db:
            self.id = submit(db, dict(name="Approved fixture", category="Groceries", town="Boston"))
            review(db, self.id, dict(basis="explicit credible verification",
                   source_url="https://example.invalid/source", checked_on=date.today().isoformat(),
                   ownership_explicit=True, location_current=True, publication_permitted=True,
                   address_public=True, reviewed_by_human=True, reviewer_note="Synthetic"))
        db.close()
        self.server = HTTPServer(("127.0.0.1", 0), handler(self.path))
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.temp.cleanup()

    def token(self, path):
        with urlopen(self.base + path) as res:
            return re.search(r'name="token" value="([^"]+)"', res.read().decode()).group(1)

    def post(self, path, data, headers=None):
        request = Request(self.base + path, data=urlencode(data).encode(), headers=headers or {})
        try:
            with urlopen(request) as res:
                return res.status
        except HTTPError as e:
            return e.code

    def test_submission_is_pending_and_invisible(self):
        data = dict(token=self.token("/submit"), name="Pending fixture", category="Chess & recreation", town="Boston")
        self.assertEqual(self.post("/submit", data), 201)
        self.assertEqual(self.post("/submit", data), 201)
        with urlopen(self.base + "/export.json") as res:
            self.assertEqual([r["name"] for r in json.load(res)], ["Approved fixture"])
        with connect(self.path) as db:
            self.assertEqual([r[0] for r in db.execute(
                "SELECT status FROM listings WHERE name='Pending fixture'")], ["pending"])
        db.close()

    def test_correction_private_until_operator_action(self):
        path = "/correction?id=" + self.id
        data = dict(token=self.token(path), id=self.id, kind="removal", note="Private synthetic request")
        self.assertEqual(self.post("/correction", data), 201)
        with urlopen(self.base) as res:
            body = res.read().decode()
            self.assertIn("Approved fixture", body)
            self.assertNotIn(data["note"], body)
        with connect(self.path) as db:
            row = db.execute("SELECT id,note FROM corrections").fetchone()
            self.assertEqual(row["note"], data["note"])
            resolve_correction(db, row["id"])
            self.assertEqual(db.execute("SELECT count(*) FROM corrections").fetchone()[0], 0)
        db.close()

    def test_rejects_untrusted_origin_host_and_token(self):
        data = dict(token=self.token("/submit"), name="Synthetic", town="Boston", category="Fitness")
        self.assertEqual(self.post("/submit", data, {"Origin": "https://example.invalid"}), 403)
        self.assertEqual(self.post("/submit", data, {"Host": "example.invalid"}), 403)
        self.assertEqual(self.post("/submit", dict(data, token="wrong")), 403)
        self.assertEqual(self.post("/submit", dict(data, token="☃")), 403)
        self.assertEqual(self.post("/submit", dict(data, website="javascript:alert(1)")), 400)

    def test_correction_invalid_listing(self):
        self.assertEqual(self.post("/correction", dict(token=self.token("/submit"),
                         id="fake", kind="correction", note="Synthetic")), 404)
        with self.assertRaises(HTTPError) as cm:
            urlopen(self.base + "/correction?id=fake")
        self.assertEqual(cm.exception.code, 404)

    def test_invalid_correction_preserves_target(self):
        token = self.token("/correction?id=" + self.id)
        data = urlencode(dict(token=token, id=self.id, kind="correction", note="  ")).encode()
        with self.assertRaises(HTTPError) as response:
            urlopen(self.base + "/correction", data=data)
        self.assertEqual(response.exception.code, 400)
        self.assertIn("Approved fixture", response.exception.read().decode())
