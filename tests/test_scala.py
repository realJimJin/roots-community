"""Cross-runtime tests for the compiled Scala app. No network beyond loopback."""
import json
import os
import re
import sqlite3
import subprocess
import tempfile
import time
import unittest
from contextlib import closing
from datetime import date, timedelta
from http.client import HTTPConnection
from io import BytesIO
from pathlib import Path
from urllib.parse import urlencode
from zipfile import ZipFile

from roots import core

ROOT = Path(__file__).resolve().parents[1]
CLASSPATH = os.getenv("ROOTS_SCALA_CP")
PLACE = dict(name='Fixture & "테스트" <tag>', category="Education", town="Boston",
             address="Fixture venue", website="https://example.invalid/")


@unittest.skipUnless(CLASSPATH, "Set ROOTS_SCALA_CP to the compiled Scala runtime classpath")
class ScalaParityTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "test.sqlite"
        self.command = ["java", "-cp", CLASSPATH, "roots.Main", "--db", str(self.path)]
        self.evidence = dict(
            basis="explicit credible verification", ownership_explicit=True,
            source_url="https://example.invalid/public", checked_on=date.today().isoformat(),
            location_current=True, address_public=True, publication_permitted=True,
            reviewed_by_human=True, reviewer_note="HIDDEN REVIEW NOTE",
        )

    def cli(self, *args, ok=True, credential=None):
        run = subprocess.run([*self.command, *args], cwd=ROOT, capture_output=True,
                             text=True, encoding="utf-8", timeout=20, input=(credential or "") + "\n")
        self.assertEqual(run.returncode == 0, ok, (args, run.stdout, run.stderr))
        return run.stdout.strip()

    def payload(self, data):
        path = self.path.with_name("input.json")
        path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        return str(path)

    def serve(self):
        log = self.path.with_name("server.log")
        with log.open("wb") as output:
            process = subprocess.Popen([*self.command, "serve", "--port", "0"], cwd=ROOT,
                                       stdout=output, stderr=subprocess.STDOUT)
        self.addCleanup(self.stop, process)
        deadline = time.monotonic() + 20
        while process.poll() is None and time.monotonic() < deadline:
            match = re.search(rb"http://127\.0\.0\.1:(\d+)\b", log.read_bytes())
            if match:
                self.port = int(match[1])
                self.assertGreater(self.port, 0)
                return
            time.sleep(0.05)
        self.fail("Scala server did not start: " + log.read_text(errors="replace"))

    @staticmethod
    def stop(process):
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)

    def request(self, path, form=None, status=200, **headers):
        with closing(HTTPConnection("127.0.0.1", self.port, timeout=5)) as client:
            if form is None:
                client.request("GET", path, headers=headers)
            else:
                headers["Content-Type"] = "application/x-www-form-urlencoded"
                client.request("POST", path, urlencode(form), headers)
            response = client.getresponse()
            body = response.read()
            self.assertEqual(response.status, status, (path, body[:250]))
            self.assertEqual(response.getheader("Cache-Control"), "no-store", path)
            return body, response.headers

    def http(self, path, form=None, status=200, **headers):
        body, _ = self.request(path, form, status, **headers)
        return body.decode()

    def token(self, path):
        return re.search(r'name="token" value="([^"]+)"', self.http(path)).group(1)

    def test_scala_submission_python_approval_scala_withdrawal(self):
        ident = self.cli("submit", self.payload(PLACE))
        self.cli("submit", self.payload(PLACE), ok=False)
        queue = json.loads(self.cli("queue"))
        self.assertEqual([(r["id"], r["status"]) for r in queue], [(ident, "pending")])
        with closing(core.connect(self.path)) as db:
            self.assertEqual(core.discover(db), [])
            core.review(db, ident, self.evidence)
            self.assertEqual(json.loads(self.cli("export")), core.discover(db))
            self.cli("withdraw", ident)
            self.assertEqual(core.discover(db), [])
            self.assertEqual(db.execute("SELECT name FROM listings").fetchone()[0], "Removed")

    def test_official_source_and_public_pin_required_for_club(self):
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, dict(PLACE, resource_type="chess_club"))
            evidence = dict(self.evidence, basis="official organization source", type_confirmed=True,
                            latitude=42.35, longitude=-71.07, coordinates_verified=True)
            del evidence["ownership_explicit"]
            for bad in (self.evidence, dict(evidence, type_confirmed="true"),
                        dict(evidence, coordinates_verified=False)):
                self.cli("review", ident, self.payload(bad), ok=False)
                self.assertEqual(core.discover(db), [])
            self.cli("review", ident, self.payload(evidence))
            self.assertEqual(core.discover(db)[0]["latitude"], 42.35)

    def test_expiry_and_removal_block_reapproval(self):
        old = date.today() - timedelta(days=100)
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, PLACE)
            core.review(db, ident, dict(self.evidence, checked_on=old.isoformat()), today=old)
            request = core.request_correction(db, ident, "removal", "Private request", today=old)
        self.assertEqual(json.loads(self.cli("export")), [])
        self.assertEqual(json.loads(self.cli("review-summary"))["overdue"], 1)
        self.cli("reopen", ident)
        self.cli("review", ident, self.payload(self.evidence), ok=False)
        self.cli("resolve-correction", request)
        self.assertEqual(json.loads(self.cli("export")), [])
        self.cli("review", ident, self.payload(self.evidence))
        with closing(core.connect(self.path)) as db:
            self.assertEqual(core.discover(db)[0]["id"], ident)

    def test_correction_cli_prioritizes_removals_and_matches_python(self):
        old = date.today() - timedelta(days=3)
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, PLACE)
            core.review(db, ident, dict(self.evidence, checked_on=old.isoformat()), today=old)
            routine = core.request_correction(db, ident, "correction", "routine", today=old)
            first = core.request_correction(db, ident, "removal", "first", today=old + timedelta(days=1))
            later = [core.request_correction(db, ident, "removal", "later", today=old + timedelta(days=2))
                     for _ in range(2)]
        def ids():
            scala = json.loads(self.cli("corrections"))
            python = subprocess.run(["python3", "-m", "roots", "--db", str(self.path), "corrections"],
                                    cwd=ROOT, capture_output=True, text=True, check=True)
            self.assertEqual(scala, json.loads(python.stdout))
            return [r["id"] for r in scala]
        expected = [first, *sorted(later), routine]
        self.assertEqual(ids(), expected)
        self.assertEqual(len(json.loads(self.cli("export"))), 1)
        self.cli("withdraw", ident)
        self.assertEqual(ids(), expected)
        self.assertEqual(json.loads(self.cli("export")), [])
        self.cli("resolve-correction", first)
        self.assertEqual(ids(), expected[1:])

    def test_public_html_json_and_filters_match_python(self):
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, PLACE)
            core.review(db, ident, dict(self.evidence, latitude=42.35, longitude=-71.07,
                                        coordinates_verified=True))
            other = core.submit(db, dict(PLACE, name="Other fixture", town="Quincy"))
            core.review(db, other, self.evidence)
            query = dict(q="FIXTURE 테스트", town="Boston", category="Education", resource_type="business")
            expected = core.discover(db, **query)
        self.serve()
        suffix = "?" + urlencode(query)
        page = self.http("/" + suffix)
        self.assertIn(f'data-pin="{ident}"', page)
        self.assertIn("&lt;tag&gt;", page)
        for private in ("<tag>", "HIDDEN REVIEW NOTE", other):
            self.assertNotIn(private, page)
        self.assertEqual(json.loads(self.http("/export.json" + suffix)), expected)
        self.assertEqual(json.loads(self.http("/export.json?resource_type=unknown")), [])

    def test_form_keeps_pending_data_private_and_ignores_spoofed_approval(self):
        self.serve()
        form = dict(PLACE, token=self.token("/submit"), status="approved", latitude=42.35,
                    longitude=-71.07, coordinates_verified="true", resource_type="organization")
        self.http("/submit", dict(form, token="wrong"), 403)
        self.http("/submit", form, 403, Origin="https://example.invalid")
        self.http("/submit", dict(form, website="http://example.invalid"), 400)
        receipt = self.http("/submit", form, 201)
        self.assertEqual(self.http("/submit", form, 201), receipt)
        with closing(core.connect(self.path)) as db:
            rows = db.execute("SELECT status,resource_type,latitude,longitude FROM listings").fetchall()
            self.assertEqual([tuple(row) for row in rows], [("pending", "organization", None, None)])
        self.assertNotIn("테스트", self.http("/"))
        self.assertEqual(json.loads(self.http("/export.json")), [])

    def test_correction_private_and_stale_form_rejected(self):
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, PLACE)
            core.review(db, ident, self.evidence)
            self.serve()
            path = "/correction?id=" + ident
            form = dict(token=self.token(path), id=ident, kind="removal", note="Private test removal")
            self.http("/correction", form, 201)
            self.assertEqual(db.execute("SELECT note FROM corrections").fetchone()[0], form["note"])
            self.assertNotIn(form["note"], self.http("/"))
            self.assertEqual(json.loads(self.http("/export.json")), core.discover(db))
            core.withdraw(db, ident)
            self.http("/correction", form, 404)
            self.http(path, status=404)
            self.assertNotIn(ident, self.http("/"))

    def test_sample_and_source_are_separate_from_exports(self):
        self.serve()
        sample = self.http("/sample?resource_type=chess_club")
        self.assertIn("Chess club", sample)
        self.assertIn("sample-0", sample)
        self.assertNotIn('href="/correction?', sample)
        self.assertNotIn("sample-0", self.http("/"))
        self.assertEqual(json.loads(self.http("/export.json")), [])
        self.assertIn('href="/source"', sample)
        self.assertIn("AGPL", self.http("/source"))

    def test_source_download_contains_only_application_and_license(self):
        note = "Confidential correction fixture"
        pending = "Private form fixture"
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, PLACE)
            core.review(db, ident, self.evidence)
            core.request_correction(db, ident, "correction", note)
            core.submit(db, dict(PLACE, name=pending))
        self.serve()
        token = self.token("/submit")
        page = self.http("/source")
        self.assertIn('href="/source.zip"', page)
        self.assertIn('href="/license"', page)
        license_text, headers = self.request("/license")
        self.assertEqual(headers.get_content_type(), "text/plain")
        self.assertEqual(license_text, (ROOT / "LICENSE").read_bytes())
        self.assertIn(b"GNU AFFERO GENERAL PUBLIC LICENSE", license_text)

        payload, headers = self.request("/source.zip")
        self.assertEqual(headers.get_content_type(), "application/zip")
        self.assertEqual(headers.get_content_disposition(), "attachment")
        self.assertEqual(headers.get_filename(), "ROOTs-source.zip")
        files = [
            "LICENSE", "COPYING.md", "scala/project.scala", "scala/Domain.scala",
            "scala/Main.scala", "scala/Store.scala", "scala/Views.scala",
            "scala/PilotAccess.scala", "scala/PilotWeb.scala",
            "roots/static/boston.svg", "roots/static/neighborhood.svg",
            "roots/static/map.js", "roots/static/roots.css",
        ]
        markers = [ident, self.evidence["reviewer_note"], note, pending, token,
                   str(self.path), "SQLite format 3"]
        with ZipFile(BytesIO(payload)) as archive:
            self.assertCountEqual(archive.namelist(), ["ROOTs/" + f for f in files + ["RUN.txt"]])
            for name in files:
                self.assertEqual(archive.read("ROOTs/" + name), (ROOT / name).read_bytes(), name)
            self.assertIn(b"scala-cli run scala", archive.read("ROOTs/RUN.txt"))
            for name in archive.namelist():
                data = archive.read(name)
                self.assertFalse(any(m.encode() in data for m in markers), name)

    def test_invalid_host_duplicate_token_and_oversized_form_never_write(self):
        self.serve()
        bad_host = f"example.invalid:{self.port}"
        self.http("/submit", status=403, Host=bad_host)
        token = self.token("/submit")
        form = dict(PLACE, token=token)
        self.http("/submit", form, 403, Host=bad_host)
        self.http("/submit", [*form.items(), ("token", token)], 400)
        # Keep every listing field valid so only the request length is at issue.
        room = 16384 - len(urlencode(dict(form, padding="")))
        self.http("/submit", dict(form, padding="x" * (room + 1)), 400)
        with closing(core.connect(self.path)) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM listings").fetchone()[0], 0)
        self.http("/submit", dict(form, padding="x" * room), 201)

    @unittest.skipUnless(os.name == "posix", "Checks POSIX file permissions")
    def test_new_private_database(self):
        self.cli("queue")
        self.assertEqual(self.path.stat().st_mode & 0o777, 0o600)

    def test_migration_of_legacy_approved_and_pending_rows(self):
        today = date.today()
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("""CREATE TABLE listings(
                id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL,
                town TEXT NOT NULL, website TEXT NOT NULL, address TEXT NOT NULL,
                status TEXT NOT NULL, basis TEXT, source_url TEXT, checked_on TEXT,
                recheck_on TEXT, reviewer_note TEXT)""")
            db.execute("""INSERT INTO listings VALUES
                ('1','Old','Education','Boston','','','approved','explicit credible verification',
                 'https://example.invalid/old',?,?,'private'),
                ('2','Pending','Fitness','Quincy','','','pending',NULL,NULL,NULL,NULL,NULL)""",
                       (today.isoformat(), (today + timedelta(days=90)).isoformat()))
        rows = json.loads(self.cli("export"))
        self.assertEqual([(r["id"], r["resource_type"], r["latitude"]) for r in rows],
                         [("1", "business", None)])
        self.assertNotIn("reviewer_note", rows[0])
        self.cli("review", "2", self.payload(self.evidence))
        with closing(core.connect(self.path)) as db:
            self.assertEqual(len(core.discover(db)), 2)

    def test_malformed_stored_source_excluded_and_bad_pin_falls_back_to_list(self):
        with closing(core.connect(self.path)) as db, db:
            for label in ("Bad pin", "Bad evidence"):
                ident = core.submit(db, dict(PLACE, name=label))
                core.review(db, ident, dict(self.evidence, latitude=42.35, longitude=-71.07,
                                            coordinates_verified=True))
            db.execute("UPDATE listings SET latitude='42.35notnumeric' WHERE name='Bad pin'")
            db.execute("UPDATE listings SET source_url=NULL WHERE name='Bad evidence'")
        self.serve()
        rows = json.loads(self.http("/export.json"))
        self.assertEqual([(r["name"], r["latitude"], r["longitude"]) for r in rows],
                         [("Bad pin", None, None)])
        self.assertNotIn("Bad evidence", self.http("/"))
        self.assertNotIn("data-pin=", self.http("/"))
        self.http("/correction?id=" + ident, status=404)
        self.assertEqual(json.loads(self.cli("review-summary"))["current"], 1)

    def test_pilot_requires_session_for_every_listing_route_and_revokes_immediately(self):
        self.cli("pilot-init")
        invite = json.loads(self.cli("invite"))
        self.serve()  # Even plain 'serve' must enforce an enrolled database's policy.
        for route in ("/", "/export.json", "/submit", "/correction?id=missing", "/sample", "/about"):
            self.http(route, status=401)
        self.http("/submit", dict(PLACE, token="none"), 401)
        self.assertIn("AGPL", self.http("/source"))
        self.assertEqual(self.request("/source.zip")[1].get_content_type(), "application/zip")
        form = dict(invite=invite["invite"], token=self.token("/login"))
        self.http("/login", dict(form, token="bad"), 403)
        self.http("/login", form, 403, Origin="https://example.invalid")
        _, headers = self.request("/login", form, 303)
        self.assertEqual(headers["Location"], "/")
        cookie = headers["Set-Cookie"]
        for attribute in ("Secure", "HttpOnly", "SameSite=Strict", "Path=/", "Max-Age=28800"):
            self.assertIn(attribute, cookie)
        self.assertNotIn(form["invite"], cookie)
        auth = {"Cookie": cookie.partition(";")[0]}
        self.http("/login", form, 401)
        self.http("/submit", dict(PLACE, token=form["token"]), 403, **auth)
        self.assertIn("Sign out", self.http("/", **auth))
        self.assertEqual(json.loads(self.http("/export.json", **auth)), [])
        self.cli("revoke", invite["id"])
        self.http("/export.json", status=401, **auth)
        self.http("/", status=401, **auth)
        self.assertEqual(json.loads(self.cli("roster"))[0]["status"], "revoked")
        with self.assertRaises(ValueError):
            core.connect(self.path)

    def test_pilot_credential_separation_owner_permission_and_dual_review(self):
        self.cli("pilot-init")
        reviewer_a, reviewer_b = [json.loads(self.cli("reviewer-issue")) for _ in range(2)]
        participant = json.loads(self.cli("invite"))
        ident = self.cli("submit", self.payload(PLACE))
        proof = self.payload(self.evidence)
        self.cli("review", ident, proof, ok=False)
        check = ["review-check", ident, proof]
        self.cli(*check, credential=reviewer_a["credential"], ok=False)
        self.cli("owner-issue", ident, "https://other.invalid/", ok=False)
        code = self.cli("owner-issue", ident, "https://example.invalid/contact")
        self.cli("owner-confirm", ident, "pilot-only", credential=code)
        self.cli("owner-confirm", ident, "pilot-and-export", credential=code, ok=False)
        self.cli(*check, credential=participant["invite"], ok=False)
        self.cli(*check, credential=reviewer_a["credential"])
        state = json.loads(self.cli("owner-status", ident))
        self.assertEqual(state["review_state"], "checked")
        self.assertNotIn(code, json.dumps(state))
        approve = ["review-approve", ident, state["stage_id"]]
        self.cli(*approve, credential=reviewer_a["credential"], ok=False)
        self.cli("reviewer-revoke", reviewer_b["id"])
        self.cli(*approve, credential=reviewer_b["credential"], ok=False)
        reviewer_c = json.loads(self.cli("reviewer-issue"))
        self.cli(*approve, credential=reviewer_c["credential"])
        self.assertEqual(json.loads(self.cli("review-summary"))["current"], 1)
        self.assertEqual(json.loads(self.cli("export")), [])
        self.serve()
        self.http("/", status=401)
        form = dict(invite=participant["invite"], token=self.token("/login"))
        _, response = self.request("/login", form, 303)
        auth = {"Cookie": response["Set-Cookie"].partition(";")[0]}
        page = self.http("/", **auth)
        self.assertIn("테스트", page)
        self.assertEqual(json.loads(self.http("/export.json", **auth)), [])
        for private in (reviewer_a["id"], reviewer_c["id"], self.evidence["reviewer_note"],
                        code, state["stage_id"], participant["id"]):
            self.assertNotIn(private, page)
        self.cli("withdraw", ident)
        self.assertNotIn("테스트", self.http("/", **auth))

    def test_staged_first_review_requires_live_credential_at_approval(self):
        self.cli("pilot-init")
        second = json.loads(self.cli("reviewer-issue"))
        for inactive in ("revoked", "expired"):
            with self.subTest(inactive=inactive):
                ident = self.cli("submit", self.payload(dict(PLACE, name="Fixture " + inactive)))
                code = self.cli("owner-issue", ident, "https://example.invalid/contact")
                self.cli("owner-confirm", ident, "pilot-and-export", credential=code)
                first = json.loads(self.cli("reviewer-issue"))
                proof = self.payload(self.evidence)
                self.cli("review-check", ident, proof, credential=first["credential"])
                old = json.loads(self.cli("owner-status", ident))["stage_id"]
                if inactive == "revoked":
                    self.cli("reviewer-revoke", first["id"])
                else:
                    now = int(time.time() * 1000)
                    with closing(sqlite3.connect(self.path)) as db, db:
                        db.execute("UPDATE reviewer_access SET starts_at=?,expires_at=? WHERE id=?",
                                   (now - 2000, now - 1000, first["id"]))
                self.cli("review-approve", ident, old, credential=second["credential"], ok=False)
                self.assertEqual(json.loads(self.cli("inspect", ident))["status"], "pending")
                self.assertNotIn(ident, [r["id"] for r in json.loads(self.cli("export"))])
                replacement = json.loads(self.cli("reviewer-issue"))
                self.cli("review-check", ident, proof, credential=replacement["credential"])
                stage = json.loads(self.cli("owner-status", ident))["stage_id"]
                self.assertNotEqual(old, stage)
                self.cli("review-approve", ident, stage, credential=second["credential"])
                self.cli("reviewer-revoke", replacement["id"])
                # A completed approval is not silently reversed by later credential changes.
                self.assertIn(ident, [r["id"] for r in json.loads(self.cli("export"))])

    def test_reviewer_inventory_is_operator_only_and_supports_revocation(self):
        self.cli("pilot-init")
        self.assertEqual(json.loads(self.cli("reviewer-roster")), [])
        first, second = [json.loads(self.cli("reviewer-issue")) for _ in range(2)]
        participant = json.loads(self.cli("invite"))
        self.cli("reviewer-revoke", first["id"])
        inventory = self.cli("reviewer-roster")
        rows = json.loads(inventory)
        self.assertEqual({r["id"]: r["status"] for r in rows},
                         {first["id"]: "revoked", second["id"]: "active"})
        self.assertTrue(all(set(r) == {"id", "status", "expires_at"} for r in rows))
        for sensitive in (first["credential"], second["credential"],
                          participant["id"], participant["invite"]):
            self.assertNotIn(sensitive, inventory)
        self.assertEqual(json.loads(self.cli("roster"))[0]["id"], participant["id"])
        self.serve()
        self.http("/reviewer-roster", status=401)
        form = dict(invite=participant["invite"], token=self.token("/login"))
        _, response = self.request("/login", form, 303)
        auth = {"Cookie": response["Set-Cookie"].partition(";")[0]}
        self.http("/reviewer-roster", status=404, **auth)

    def test_preview_cannot_expose_pilot_or_issue_invites(self):
        self.cli("invite", ok=False)
        self.cli("reviewer-roster", ok=False)
        self.cli("reviewer-issue", ok=False)
        self.cli("pilot-serve", "--port", "0", ok=False)
        self.cli("submit", self.payload(PLACE))
        self.cli("pilot-init", ok=False)
        self.assertEqual(len(json.loads(self.cli("queue"))), 1)

    @unittest.skipUnless(os.name == "posix", "Checks POSIX file permissions")
    def test_pilot_refuses_existing_database_with_wide_permissions(self):
        self.cli("pilot-init")
        self.path.chmod(0o644)
        self.cli("serve", "--port", "0", ok=False)
        self.cli("invite", ok=False)
        self.cli("queue", ok=False)
        self.path.chmod(0o600)
        self.assertEqual(json.loads(self.cli("roster")), [])

    def test_reviewed_visit_mode_controls_directory_and_export_after_migration(self):
        with closing(core.connect(self.path)) as db:
            ident = core.submit(db, dict(PLACE, address=""))
        proof = self.payload(dict(self.evidence, visit_mode_verified=True, visit_mode="delivery"))
        self.cli("review", ident, proof)
        self.serve()
        self.assertIn("Delivers to Boston", self.http("/?visit_mode=delivery"))
        self.assertNotIn("Street map", self.http("/?visit_mode=delivery"))
        self.assertNotIn("테스트", self.http("/?visit_mode=walk_in"))
        self.assertEqual(json.loads(self.http("/export.json?visit_mode=walk_in")), [])
        self.assertEqual(json.loads(self.http("/export.json?visit_mode=delivery"))[0]["visit_mode"], "delivery")
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("UPDATE listings SET visit_mode='unknown' WHERE id=?", (ident,))
        self.assertEqual(json.loads(self.http("/export.json")), [])

    def test_python_reapproval_never_reuses_expired_scala_access_mode(self):
        ident = self.cli("submit", self.payload(dict(PLACE, address="")))
        self.cli("review", ident, self.payload(dict(self.evidence, visit_mode_verified=True,
                                                    visit_mode="delivery")))
        self.assertEqual(json.loads(self.cli("export"))[0]["visit_mode"], "delivery")
        today = date.today()
        with closing(sqlite3.connect(self.path)) as db, db:
            # Move the original evidence and its recheck deadline into the past.
            db.execute("UPDATE listings SET checked_on=?,recheck_on=? WHERE id=?",
                       ((today - timedelta(days=91)).isoformat(),
                        (today - timedelta(days=1)).isoformat(), ident))
        self.assertEqual(json.loads(self.cli("export")), [])
        def python(*args):
            subprocess.run(["python3", "-m", "roots", "--db", str(self.path), *args],
                           cwd=ROOT, capture_output=True, text=True, check=True)
        python("reopen", ident)
        self.assertIsNone(json.loads(self.cli("inspect", ident))["visit_mode"])
        python("review", ident, self.payload(self.evidence))
        row, = json.loads(self.cli("export"))
        self.assertEqual(row["id"], ident)
        self.assertNotIn("visit_mode", row)
        self.serve()
        self.assertEqual(json.loads(self.http("/export.json?visit_mode=delivery")), [])
        self.assertNotIn("Delivers to Boston", self.http("/"))

    def test_enrolled_m07_database_upgrades_without_exposing_pending_records(self):
        self.cli("pilot-init")
        ident = self.cli("submit", self.payload(PLACE))
        with closing(sqlite3.connect(self.path)) as db, db:
            db.execute("ALTER TABLE pilot_listings DROP COLUMN visit_mode")
        self.assertEqual(json.loads(self.cli("inspect", ident))["visit_mode"], None)
        self.assertEqual(json.loads(self.cli("review-summary"))["pending"], 1)
        self.assertEqual(json.loads(self.cli("export")), [])
        self.serve()
        self.http("/", status=401)
