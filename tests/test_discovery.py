"""Exercise the browser, directory filters, and export against one private test DB."""

import json
import re
import tempfile
import threading
import unittest
from datetime import date, timedelta
from http.server import HTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import urlopen

from roots.__main__ import handler
from roots.core import (
    ORGANIZATION_BASIS, RESOURCE_TYPES, connect, request_correction, review, submit, withdraw,
)


class DiscoveryHTTPTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        path = str(Path(temp.name) / "discovery.sqlite")
        self.db = connect(path)
        self.addCleanup(self.db.close)
        server = HTTPServer(("127.0.0.1", 0), handler(path))
        self.base = f"http://127.0.0.1:{server.server_port}"
        worker = threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True)
        worker.start()
        self.addCleanup(server.server_close)
        self.addCleanup(worker.join)
        self.addCleanup(server.shutdown)

    def get(self, path, **params):
        url = self.base + path + ("?" + urlencode(params) if params else "")
        with urlopen(url, timeout=4) as res:
            self.assertEqual(res.headers.get("Cache-Control"), "no-store")
            return res.read().decode()

    def approved(self, key, kind="chess_club", *, mapped=True, age=0, town="Boston"):
        day = date.today() - timedelta(days=age)
        listing_id = submit(self.db, dict(
            name=f"Fixture {key}", category="Chess & recreation", resource_type=kind,
            town=town, address=f"Test {key}" if mapped else "",
        ))
        evidence = dict(
            source_url=f"https://example.invalid/proof/{key}", checked_on=day.isoformat(),
            location_current=True, address_public=True, publication_permitted=True,
            reviewed_by_human=True, reviewer_note=f"Private evidence {key}",
        )
        if kind == "business":
            evidence.update(basis="explicit credible verification", ownership_explicit=True)
        else:
            evidence.update(basis=ORGANIZATION_BASIS, type_confirmed=True)
        if mapped:
            evidence.update(latitude=42.35, longitude=-71.07, coordinates_verified=True)
        review(self.db, listing_id, evidence, today=day)
        return listing_id

    def test_shared_filters_and_evidence(self):
        club = self.approved("club")
        self.approved("merchant", "business")
        self.approved("suburb", town="Cambridge")
        params = dict(resource_type="chess_club", town="Boston", category="Chess & recreation",
                      q="fixture")
        page = self.get("/", **params)
        rows = json.loads(self.get("/export.json", **params))
        self.assertEqual([item["id"] for item in rows], [club])
        self.assertEqual(rows[0]["resource_type"], "chess_club")
        self.assertEqual(rows[0]["basis"], ORGANIZATION_BASIS)
        self.assertIn(f'data-pin="{club}"', page)
        self.assertNotIn("Fixture merchant", page)
        self.assertNotIn("Fixture suburb", page)
        cards = re.findall(r"<article\b.*?</article>", page, re.DOTALL | re.IGNORECASE)
        self.assertEqual(len(cards), 1)
        self.assertIn("Fixture club", cards[0])
        self.assertIn("https://example.invalid/proof/club", cards[0])
        self.assertNotRegex(cards[0].casefold(), r"asian[- ]owned|ownership evidence|self-identification")
        for params in ({"resource_type": "unknown"}, {"q": "unrelated"}, {"category": "Groceries"}):
            self.assertEqual(json.loads(self.get("/export.json", **params)), [])
            self.assertNotIn(f'data-pin="{club}"', self.get("/", **params))

    def test_reviewed_pins_only_and_private_fields_excluded(self):
        public = self.approved("current", "business")
        remote = self.approved("online", "organization", mapped=False)
        expired = self.approved("expired", age=91)
        removed = self.approved("removed")
        withdraw(self.db, removed)
        pending = submit(self.db, dict(name="Fixture pending", category="Education", town="Boston"))
        request_correction(self.db, public, "correction", "Private correction fixture")
        page = self.get("/")
        export = self.get("/export.json")
        for response in (page, export):
            for value in (pending, expired, removed, "Fixture pending", "Fixture expired",
                          "Fixture removed", "Private evidence", "Private correction fixture",
                          "/proof/expired", "/proof/removed"):
                self.assertNotIn(value, response)
        self.assertEqual(set(re.findall(r'data-pin="([^"]+)"', page)), {public})
        self.assertIn("Fixture online", page)
        rows = {row["id"]: row for row in json.loads(export)}
        self.assertEqual(set(rows), {public, remote})
        self.assertEqual(rows[public]["latitude"], 42.35)
        self.assertIsNone(rows[remote]["latitude"])
        withdraw(self.db, public)
        for path in ("/", "/export.json"):
            self.assertNotIn(public, self.get(path))

    def test_form_keeps_submission_pending_and_discards_pin(self):
        form = self.get("/submit")
        self.assertRegex(form, r'<select\b[^>]*name="resource_type"')
        for kind in RESOURCE_TYPES:
            self.assertIn(f'value="{kind}"', form)
        token = re.search(r'name="token" value="([^"]+)"', form).group(1)
        payload = dict(token=token, resource_type="credit_union", town="Quincy",
                       name="Fixture credit union", category="Banking & credit unions",
                       status="approved", latitude="42.25", longitude="-71.01", coordinates_verified="true")
        with urlopen(self.base + "/submit", data=urlencode(payload).encode(), timeout=4) as response:
            self.assertEqual(response.status, 201)
        row = self.db.execute("SELECT resource_type,status,latitude,longitude FROM listings").fetchone()
        self.assertEqual(tuple(row), ("credit_union", "pending", None, None))
        self.assertNotIn("Fixture credit union", self.get("/"))
        self.assertEqual(json.loads(self.get("/export.json")), [])

    def test_sample_is_separate_and_read_only(self):
        listing_id = self.approved("outside-sample")
        sample = self.get("/sample")
        self.assertNotIn("Fixture outside-sample", sample)
        self.assertNotIn(listing_id, sample)
        self.assertRegex(sample.casefold(), r"sample|demo|synthetic|fictional")
        self.assertNotIn('action="/correction"', sample)
        self.assertNotIn('href="/correction?', sample)
        with self.assertRaises(HTTPError) as error:
            with urlopen(self.base + "/sample", data=b"name=fixture", timeout=4):
                pass
        self.assertIn(error.exception.code, (403, 404, 405))
        self.assertEqual(self.db.execute("SELECT count(*) FROM listings").fetchone()[0], 1)
        self.assertEqual([row["id"] for row in json.loads(self.get("/export.json"))], [listing_id])

    def test_removed_place_rejects_an_open_correction_form(self):
        listing_id = self.approved("closing")
        form = self.get("/correction", id=listing_id)
        token = re.search(r'name="token" value="([^"]+)"', form).group(1)
        withdraw(self.db, listing_id)
        data = dict(id=listing_id, kind="correction", token=token, note="Stale request")
        with self.assertRaises(HTTPError) as error:
            with urlopen(self.base + "/correction", data=urlencode(data).encode(), timeout=4):
                pass
        self.assertIn(error.exception.code, (400, 404, 410))
        self.assertEqual(self.db.execute("SELECT count(*) FROM corrections").fetchone()[0], 0)
        with self.assertRaises(HTTPError) as error:
            self.get("/correction", id=listing_id)
        self.assertEqual(error.exception.code, 404)
