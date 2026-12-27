"""Synthetic data only. No verified businesses or real public locations."""
import sqlite3
import tempfile
import unittest
from contextlib import closing
from datetime import date, timedelta
from pathlib import Path

from roots.core import connect, discover, request_correction, resolve_correction, review, submit, withdraw
from roots.operator import reopen


class ResourceTests(unittest.TestCase):
    def setUp(self):
        self.db = connect(":memory:")
        self.addCleanup(self.db.close)
        self.today = date(2026, 12, 27)
        self.submission = dict(name="Fixture", category="Education", town="Boston",
                               address="Synthetic public venue")
        self.business = dict(basis="owner public self-identification",
                             source_url="https://example.invalid/fixture",
                             checked_on=self.today.isoformat(), ownership_explicit=True,
                             location_current=True, publication_permitted=True,
                             address_public=True, reviewed_by_human=True, reviewer_note="private")
        self.institution = dict(self.business, basis="official organization source", type_confirmed=True)
        del self.institution["ownership_explicit"]
        self.pin = dict(latitude=42.35, longitude=-71.08, coordinates_verified=True)

    def rows(self, **filters):
        return discover(self.db, today=self.today, **filters)

    def test_migrate_m04_keeps_approved_and_pending_businesses(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "legacy.sqlite"
            with closing(sqlite3.connect(path)) as db, db:
                db.execute("""CREATE TABLE listings(
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL,
                    town TEXT NOT NULL, website TEXT NOT NULL, address TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('pending','approved','withdrawn')),
                    basis TEXT, source_url TEXT, checked_on TEXT, recheck_on TEXT,
                    reviewer_note TEXT)""")
                db.execute("""INSERT INTO listings VALUES
                    ('1','Old','Education','Boston','','','approved','explicit credible verification',
                     'https://example.invalid/old','2026-12-20','2027-03-20','private'),
                    ('2','Pending','Fitness','Quincy','','','pending',NULL,NULL,NULL,NULL,NULL)""")
            with closing(connect(path)) as db:
                rows = discover(db, today=self.today)
                self.assertEqual([r["name"] for r in rows], ["Old"])
                self.assertEqual(rows[0]["resource_type"], "business")
                self.assertIsNone(rows[0]["latitude"])
                self.assertIsNone(rows[0]["longitude"])
                self.assertNotIn("reviewer_note", rows[0])
                review(db, "2", self.business, self.today)
            with closing(connect(path)) as db:
                self.assertEqual(len(discover(db, today=self.today, resource_type="business")), 2)
                self.assertEqual(db.execute("SELECT reviewer_note FROM listings WHERE id='1'").fetchone()[0], "private")

    def test_resource_filter_matches_type_without_inferred_ownership(self):
        for kind in ("business", "credit_union", "chess_club", "organization"):
            name = "Example " + str(len(self.rows()))
            ident = submit(self.db, dict(self.submission, name=name, resource_type=kind))
            review(self.db, ident, self.business if kind == "business" else self.institution, self.today)
        self.assertEqual(len(self.rows()), 4)
        clubs = self.rows(q="CLUB", category="Education", town="Boston", resource_type="chess_club")
        self.assertEqual([r["resource_type"] for r in clubs], ["chess_club"])
        self.assertEqual(clubs[0]["basis"], "official organization source")
        self.assertEqual([r["resource_type"] for r in self.rows(q="credit union")], ["credit_union"])
        self.assertFalse(self.rows(resource_type="unknown"))
        self.assertFalse(self.rows(q="club", resource_type="business"))
        self.assertFalse(self.rows(q="private"))
        self.assertFalse(self.rows(q="club", town="Quincy"))

    def test_nonbusiness_must_match_official_source_and_attestations(self):
        ident = submit(self.db, dict(self.submission, resource_type="organization"))
        with self.assertRaises(ValueError):
            review(self.db, ident, dict(self.business, type_confirmed=True), self.today)
        for field in ("type_confirmed", "location_current", "publication_permitted",
                      "address_public", "reviewed_by_human"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                review(self.db, ident, dict(self.institution, **{field: 1}), self.today)
        self.assertFalse(self.rows())
        review(self.db, ident, self.institution, self.today)
        self.assertEqual(len(self.rows()), 1)

    def test_business_cannot_bypass_ownership_review(self):
        ident = submit(self.db, self.submission)
        with self.assertRaises(ValueError):
            review(self.db, ident, dict(self.institution, ownership_explicit=True), self.today)
        self.assertFalse(self.rows())

    def test_reapproval_checks_all_removals_for_this_listing_only(self):
        ident = submit(self.db, self.submission)
        review(self.db, ident, self.business, self.today)
        removal_ids = [
            request_correction(self.db, ident, "removal", "Synthetic request", self.today)
            for _ in range(2)
        ]
        later = self.today + timedelta(days=91)
        reopen(self.db, ident, later)
        fresh = dict(self.business, checked_on=later.isoformat(), **self.pin)
        other = submit(self.db, dict(self.submission, name="Other fixture"))
        review(self.db, other, fresh, later)
        for request_id in removal_ids:
            with self.assertRaisesRegex(ValueError, "removal"):
                review(self.db, ident, fresh, later)
            self.assertEqual([r["id"] for r in discover(self.db, today=later)], [other])
            row = self.db.execute("SELECT status, latitude, longitude FROM listings WHERE id=?", (ident,)).fetchone()
            self.assertEqual(tuple(row), ("pending", None, None))
            resolve_correction(self.db, request_id)
        review(self.db, ident, fresh, later)
        self.assertEqual({r["id"] for r in discover(self.db, today=later)}, {ident, other})

    def test_invalid_resource_type_cannot_be_submitted(self):
        for kind in (None, "", "chess", "unknown", ["business"]):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                submit(self.db, dict(self.submission, resource_type=kind))

    def test_intake_cannot_set_coordinates_or_status(self):
        ident = submit(self.db, dict(self.submission, status="approved", **self.pin))
        self.assertFalse(self.rows())
        review(self.db, ident, self.business, self.today)
        row, = self.rows()
        self.assertIsNone(row["latitude"])
        self.assertIsNone(row["longitude"])

    def test_malformed_unreviewed_or_out_of_region_pins_stay_pending(self):
        ident = submit(self.db, self.submission)
        for fields in (dict(latitude=None), dict(longitude=None), dict(latitude="42.35"),
                       dict(longitude="-71.08"), dict(longitude=True), dict(latitude=float("nan")),
                       dict(longitude=float("-inf")), dict(latitude=42.14), dict(latitude=42.71),
                       dict(longitude=-71.51), dict(longitude=-70.84), dict(coordinates_verified=1),
                       dict(coordinates_verified=False), dict(address_public=False)):
            with self.subTest(fields=fields), self.assertRaises(ValueError):
                review(self.db, ident, {**self.business, **self.pin, **fields}, self.today)
        self.assertFalse(self.rows())

    def test_unaddressed_service_stays_list_only(self):
        ident = submit(self.db, dict(self.submission, address=""))
        with self.assertRaises(ValueError):
            review(self.db, ident, dict(self.business, **self.pin), self.today)
        review(self.db, ident, self.business, self.today)
        self.assertIsNone(self.rows()[0]["latitude"])

    def test_current_pins_only_and_coordinates_erased_on_withdrawal(self):
        ident = submit(self.db, dict(self.submission, resource_type="chess_club"))
        review(self.db, ident, dict(self.institution, **self.pin), self.today)
        row, = self.rows()
        self.assertEqual((row["latitude"], row["longitude"]), (42.35, -71.08))
        self.assertNotIn("reviewer_note", row)
        self.assertFalse(discover(self.db, today=self.today + timedelta(days=91)))
        withdraw(self.db, ident)
        self.assertFalse(self.rows())
        stored = self.db.execute("SELECT latitude, longitude, address FROM listings WHERE id=?", (ident,)).fetchone()
        self.assertEqual(tuple(stored), (None, None, ""))
