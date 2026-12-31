// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.nio.file.Files
import java.sql.DriverManager
import java.time.{Clock, Instant, ZoneOffset}
import scala.util.Using
import ujson.{Obj, True}

class OwnerReviewSuite extends munit.FunSuite:
  private val activeReviewer: String => Boolean = _ => true
  private val channel = "https://www.fixture.invalid/contact"
  private def time(hours: Int = 0): Clock =
    Clock.fixed(Instant.parse("2026-01-01T12:00:00Z").plusSeconds(hours * 3600L), ZoneOffset.UTC)
  private def temp(run: String => Unit): Unit =
    val path = Files.createTempFile("roots-owner-test-", ".sqlite")
    try run(path.toString)
    finally Files.deleteIfExists(path)
  private def pilot(run: Store => Unit): Unit =
    Using.resource(new Store(":memory:", time())) { db =>
      db.enablePilot()
      run(db)
    }
  private def listing(kind: String = "business") = Obj(
    "name" -> "Fictional fixture", "town" -> "Boston", "category" -> "Education",
    "website" -> "https://fixture.invalid/", "resource_type" -> kind
  )
  private def proof() = Obj(
    "basis" -> "explicit credible verification", "source_url" -> "https://fixture.invalid/source",
    "checked_on" -> "2026-01-01", "ownership_explicit" -> True, "address_public" -> True,
    "location_current" -> True, "publication_permitted" -> True, "reviewed_by_human" -> True,
    "reviewer_note" -> "private assessment", "extraneous" -> "do not collect"
  )
  private def stage(db: Store, id: String): String = db.ownerStatus(id)("stage_id").str

  private def checked(db: Store, scope: String): String =
    val id = db.submit(listing())
    db.confirmOwner(id, db.issueOwner(id, channel), scope)
    db.checkReview(id, "first", proof())(activeReviewer)
    id

  test("enrollment is explicit and stale preview handles cannot access pilot tables"):
    temp { path =>
      Using.resources(new Store(path, time()), new Store(path, time())) { (preview, db) =>
        assert(!preview.isPilot)
        db.enablePilot()
        db.enablePilot()
        assert(preview.isPilot)
        val id = checked(db, "pilot-only")
        db.approveReview(id, "second", stage(db, id))(activeReviewer)
        intercept[IllegalArgumentException](preview.discover(Map.empty))
        intercept[IllegalArgumentException](preview.submit(listing()))
        intercept[IllegalArgumentException](preview.exportable(Map.empty))
      }
      Using.resource(new Store(path, time())) { db =>
        assert(db.isPilot)
        assertEquals(db.discover(Map.empty).size, 1)
        assert(db.exportable(Map.empty).isEmpty)
      }
    }
    Using.resource(new Store(":memory:", time())) { db =>
      val id = db.submit(listing())
      intercept[IllegalArgumentException](db.enablePilot())
      assert(!db.isPilot)
      intercept[IllegalArgumentException](db.issueOwner(id, channel))
      db.review(id, proof())
      assertEquals(db.exportable(Map.empty).size, 1)
    }

  test("owner challenges are single-use, limited, private and bound to the official site"):
    pilot { db =>
      val id = db.submit(listing())
      for bad <- List("http://fixture.invalid", "https://fixture.invalid.example.org",
                      "https://fixture.invalid/?secret=1", "https://name@fixture.invalid/") do
        intercept[IllegalArgumentException](db.issueOwner(id, bad))
      intercept[IllegalArgumentException](db.review(id, proof()))
      intercept[IllegalArgumentException](db.checkReview(id, "first", proof())(activeReviewer))
      val first = db.issueOwner(id, channel)
      val status = db.ownerStatus(id)
      assertEquals(status("status").str, "pending")
      assert(!status.render().contains(first) && !status.render().contains("digest"))
      (1 to 5).foreach(_ => intercept[IllegalArgumentException](db.confirmOwner(id, "wrong", "pilot-only")))
      assertEquals(db.ownerStatus(id)("status").str, "locked")
      intercept[IllegalArgumentException](db.confirmOwner(id, first, "pilot-only"))
      val next = db.issueOwner(id, channel)
      intercept[IllegalArgumentException](db.confirmOwner(id, first, "pilot-only"))
      intercept[IllegalArgumentException](db.confirmOwner(id, next, "unknown"))
      db.confirmOwner(id, next, "pilot-only")
      intercept[IllegalArgumentException](db.confirmOwner(id, next, "pilot-and-export"))
      assertEquals(db.ownerStatus(id)("scope").str, "pilot-only")
    }

  test("a new challenge cancels the prior review and never silently widens permission"):
    pilot { db =>
      val id = checked(db, "pilot-and-export")
      val stale = stage(db, id)
      val code = db.issueOwner(id, channel)
      assertEquals(db.ownerStatus(id)("review_state").str, "unreviewed")
      intercept[IllegalArgumentException](db.approveReview(id, "second", stale)(activeReviewer))
      db.confirmOwner(id, code, "pilot-only")
      val p = proof()
      p("export_permitted") = True
      db.checkReview(id, "first", p)(activeReviewer)
      assert(!db.ownerStatus(id).render().contains("do not collect"))
      assert(db.discover(Map.empty).isEmpty)
      intercept[IllegalArgumentException](db.approveReview(id, "FIRST", stage(db, id))(activeReviewer))
      db.approveReview(id, "second", stage(db, id))(activeReviewer)
      assertEquals(db.ownerStatus(id)("review_state").str, "approved")
      val listing = db.discover(Map.empty).head
      assert(!listing.json.render().contains("private assessment"))
      assert(db.exportable(Map.empty).isEmpty)
      db.withdraw(id)
      assert(db.discover(Map.empty).isEmpty)
      intercept[IllegalArgumentException](db.ownerStatus(id))
    }

  test("expiration rejects the challenge at 48 hours and reopening discards old consent"):
    temp { path =>
      val (id, code) = Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val id = db.submit(listing())
        (id, db.issueOwner(id, channel))
      }
      Using.resource(new Store(path, time(48))) { db =>
        assertEquals(db.ownerStatus(id)("status").str, "expired")
        intercept[IllegalArgumentException](db.confirmOwner(id, code, "pilot-only"))
        db.confirmOwner(id, db.issueOwner(id, channel), "pilot-and-export")
        db.checkReview(id, "one", proof())(activeReviewer)
        db.approveReview(id, "two", stage(db, id))(activeReviewer)
        assertEquals(db.exportable(Map.empty).map(_.id), Vector(id))
        db.requestCorrection(id, "removal", "private request")
      }
      Using.resource(new Store(path, time(24 * 91))) { db =>
        assert(db.exportable(Map.empty).isEmpty)
        db.reopen(id)
        assertEquals(db.ownerStatus(id)("status").str, "unconfirmed")
        intercept[IllegalArgumentException](db.issueOwner(id, channel))
        db.resolveCorrection(db.corrections()(0)("id").str)
        db.issueOwner(id, channel)
      }
    }

  test("pilot corrections prioritize removals and preserve outstanding requests after withdrawal"):
    temp { path =>
      val (id, old) = Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val id = checked(db, "pilot-only")
        db.approveReview(id, "second", stage(db, id))(activeReviewer)
        (id, db.requestCorrection(id, "correction", "fictional routine request"))
      }
      val first = Using.resource(new Store(path, time(24))) { db =>
        db.requestCorrection(id, "removal", "fictional urgent request")
      }
      Using.resource(new Store(path, time(48))) { db =>
        val later = db.requestCorrection(id, "removal", "fictional urgent request")
        val tied = db.requestCorrection(id, "removal", "fictional urgent request")
        val ordered = Vector(first) ++ Vector(later, tied).sorted ++ Vector(old)
        def ids = db.corrections().arr.map(_("id").str).toVector
        assertEquals(ids, ordered)
        assertEquals(db.discover(Map.empty).map(_.id), Vector(id))
        assert(db.exportable(Map.empty).isEmpty)
        db.withdraw(id)
        assertEquals(ids, ordered)
        assert(db.discover(Map.empty).isEmpty)
        db.resolveCorrection(first)
        assertEquals(ids, ordered.tail)
      }
    }

  test("inactive reviewer grants cannot create or approve a new stage"):
    pilot { db =>
      val id = db.submit(listing())
      db.confirmOwner(id, db.issueOwner(id, channel), "pilot-and-export")
      val active = scala.collection.mutable.Set("first", "second", "replacement")
      val live: String => Boolean = active.contains
      db.checkReview(id, "first", proof())(live)
      val old = stage(db, id)
      active -= "first"
      intercept[IllegalArgumentException](db.checkReview(id, "first", proof())(live))
      assertEquals(stage(db, id), old)
      intercept[IllegalArgumentException](db.approveReview(id, "second", old)(live))
      assert(db.discover(Map.empty).isEmpty)
      db.checkReview(id, "replacement", proof())(live)
      active -= "second"
      intercept[IllegalArgumentException](db.approveReview(id, "second", stage(db, id))(live))
      assert(db.discover(Map.empty).isEmpty)
      active += "second"
      db.approveReview(id, "second", stage(db, id))(live)
      active -= "replacement"
      assertEquals(db.discover(Map.empty).map(_.id), Vector(id))
    }

  test("organization evidence stays separate and expires before a delayed second review"):
    temp { path =>
      val org = proof()
      org("basis") = "official organization source"
      org("type_confirmed") = True
      org.obj.remove("ownership_explicit")
      val id = Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val id = db.submit(listing("chess_club"))
        intercept[IllegalArgumentException](db.issueOwner(id, channel))
        intercept[IllegalArgumentException](db.checkReview(id, "first", proof())(activeReviewer))
        db.checkReview(id, "first", org)(activeReviewer)
        id
      }
      Using.resource(new Store(path, time(24 * 91))) { db =>
        intercept[IllegalArgumentException](db.approveReview(id, "second", stage(db, id))(activeReviewer))
        org("checked_on") = "2026-04-02"
        db.checkReview(id, "first", org)(activeReviewer)
        db.approveReview(id, "second", stage(db, id))(activeReviewer)
        assertEquals(db.discover(Map.empty).map(_.resourceType), Vector("chess_club"))
        assert(db.exportable(Map.empty).isEmpty)
      }
    }

  test("changes to submitted details invalidate the staged approval"):
    temp { path =>
      Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val id = checked(db, "pilot-and-export")
        Using.resource(DriverManager.getConnection("jdbc:sqlite:" + path)) { conn =>
          Using.resource(conn.createStatement())(_.executeUpdate("UPDATE pilot_listings SET town='Quincy'"))
        }
        intercept[IllegalArgumentException](db.approveReview(id, "second", stage(db, id))(activeReviewer))
        intercept[IllegalArgumentException](db.checkReview(id, "first", proof())(activeReviewer))
        assert(db.discover(Map.empty).isEmpty)
      }
    }

  test("an owner must grant pin permission and the second reviewer must see the latest stage"):
    pilot { db =>
      val entry = listing()
      entry("address") = "Example public venue"
      val id = db.submit(entry)
      val p = proof()
      p("latitude") = 42.35
      p("longitude") = -71.06
      p("coordinates_verified") = True
      db.confirmOwner(id, db.issueOwner(id, channel), "pilot-and-export")
      intercept[IllegalArgumentException](db.checkReview(id, "first", p)(activeReviewer))
      db.confirmOwner(id, db.issueOwner(id, channel), "pilot-only", allowPin = true)
      db.checkReview(id, "first", p)(activeReviewer)
      val stale = stage(db, id)
      db.checkReview(id, "first", p)(activeReviewer)
      intercept[IllegalArgumentException](db.approveReview(id, "second", stale)(activeReviewer))
      db.approveReview(id, "second", stage(db, id))(activeReviewer)
      assertEquals(db.discover(Map.empty).head.latitude, Some(42.35))
      assert(db.exportable(Map.empty).isEmpty)
    }

  test("an earlier owner permission expires before fresher source evidence"):
    temp { path =>
      val id = Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val id = db.submit(listing())
        db.confirmOwner(id, db.issueOwner(id, channel), "pilot-and-export")
        id
      }
      Using.resource(new Store(path, time(24 * 10))) { db =>
        val p = proof()
        p("checked_on") = "2026-01-11"
        db.checkReview(id, "first", p)(activeReviewer)
        db.approveReview(id, "second", stage(db, id))(activeReviewer)
        assertEquals(db.exportable(Map.empty).head.recheckOn, "2026-04-01")
      }
      Using.resource(new Store(path, time(24 * 90))) { db =>
        assertEquals(db.discover(Map.empty).map(_.id), Vector(id))
      }
      Using.resource(new Store(path, time(24 * 91))) { db =>
        assert(db.discover(Map.empty).isEmpty && db.exportable(Map.empty).isEmpty)
        assertEquals(db.ownerStatus(id)("status").str, "expired")
        assertEquals(db.summary()("overdue").num, 1.0)
        db.reopen(id)
        assertEquals(db.ownerStatus(id)("status").str, "unconfirmed")
      }
    }

  test("pilot preserves the checked mode across both reviewers and explicit export"):
    pilot { db =>
      val id = db.submit(listing())
      db.confirmOwner(id, db.issueOwner(id, channel), "pilot-and-export")
      val p = proof()
      p("visit_mode") = ujson.Str("delivery")
      p("visit_mode_verified") = True
      db.checkReview(id, "one", p)(activeReviewer)
      assertEquals(db.ownerStatus(id)("evidence")("visit_mode").str, "delivery")
      db.approveReview(id, "two", stage(db, id))(activeReviewer)
      assertEquals(db.exportable(Map("visit_mode" -> "delivery")).map(_.id), Vector(id))
      assert(db.discover(Map("visit_mode" -> "walk_in")).isEmpty)
    }

  private def named(db: Store, label: String, kind: String = "business"): String =
    val entry = listing(kind)
    entry("name") = ujson.Str("Fictional " + label)
    db.submit(entry)

  private def queueRows(db: Store): Vector[ujson.Value] = db.ownerQueue().arr.toVector

  test("owner queue lists only pending businesses with narrow status projection and stable actionable order"):
    temp { path =>
      val (locked, expired, unconfirmed, confirmed, checkedId, approved, withdrawn, org) =
        Using.resource(new Store(path, time())) { db =>
          db.enablePilot()
          val locked = named(db, "locked")
          db.issueOwner(locked, channel)
          (1 to 5).foreach(_ => intercept[IllegalArgumentException](db.confirmOwner(locked, "wrong", "pilot-only")))
          val expired = named(db, "expired")
          db.issueOwner(expired, channel)
          val unconfirmed = named(db, "unconfirmed")
          val confirmed = named(db, "confirmed")
          db.confirmOwner(confirmed, db.issueOwner(confirmed, channel), "pilot-only")
          val checkedId = named(db, "checked")
          db.confirmOwner(checkedId, db.issueOwner(checkedId, channel), "pilot-only")
          db.checkReview(checkedId, "first", proof())(activeReviewer)
          val approved = named(db, "approved")
          db.confirmOwner(approved, db.issueOwner(approved, channel), "pilot-and-export")
          db.checkReview(approved, "first", proof())(activeReviewer)
          db.approveReview(approved, "second", stage(db, approved))(activeReviewer)
          val withdrawn = named(db, "withdrawn")
          db.withdraw(withdrawn)
          val org = named(db, "organization", "organization")
          (locked, expired, unconfirmed, confirmed, checkedId, approved, withdrawn, org)
        }
      val pendingEarly = Using.resource(new Store(path, time(24))) { db =>
        val id = named(db, "pending early")
        db.issueOwner(id, channel)
        id
      }
      val pendingLate = Using.resource(new Store(path, time(25))) { db =>
        val id = named(db, "pending late")
        db.issueOwner(id, channel)
        id
      }
      Using.resource(new Store(path, time(48))) { db =>
        val before = ujson.write(ujson.Arr.from(db.exportable(Map.empty).map(_.json)))
        val expected = Vector(checkedId, confirmed) ++ Vector(locked, expired).sorted ++ Vector(unconfirmed, pendingEarly, pendingLate)
        val items = queueRows(db)
        assertEquals(items.map(_("id").str), expected)
        assertEquals(queueRows(db).map(_("id").str), expected)
        assert(!items.exists(x => Set(approved, withdrawn, org)(x("id").str)))
        for item <- items do
          val id = item("id").str
          val full = db.ownerStatus(id)
          assertEquals(item("owner_status"), full("status"))
          assertEquals(item("review_state"), full("review_state"))
          assertEquals(item("removal_pending"), ujson.False)
          val keys = Set("id", "owner_status", "review_state", "removal_pending")
          val deadline =
            if Set(confirmed, checkedId)(id) then Set("consent_expires_on")
            else if id == unconfirmed then Set.empty[String]
            else Set("challenge_expires_at")
          assertEquals(item.obj.keySet.toSet, keys ++ deadline)
          assert(!item.render().contains("Fictional") && !item.render().contains("fixture.invalid"))
          assert(!item.render().contains("private assessment") && !item.render().contains("first"))
        assertEquals(items.find(_("id").str == locked).get("owner_status").str, "locked")
        assertEquals(items.find(_("id").str == expired).get("owner_status").str, "expired")
        assertEquals(items.find(_("id").str == checkedId).get("consent_expires_on").str, "2026-04-01")
        assertEquals(items.find(_("id").str == pendingEarly).get("challenge_expires_at").num, time(72).instant().getEpochSecond.toDouble)
        assertEquals(ujson.write(ujson.Arr.from(db.exportable(Map.empty).map(_.json))), before)
        assertEquals(db.exportable(Map.empty).map(_.id), Vector(approved))
      }
    }

  test("owner queue prioritizes unresolved removal and preserves inclusive consent expiry"):
    temp { path =>
      val (removal, consent, request) = Using.resource(new Store(path, time())) { db =>
        db.enablePilot()
        val removal = checked(db, "pilot-and-export")
        db.approveReview(removal, "second", stage(db, removal))(activeReviewer)
        val request = db.requestCorrection(removal, "removal", "private removal note")
        val consent = named(db, "consent")
        db.confirmOwner(consent, db.issueOwner(consent, channel), "pilot-only")
        (removal, consent, request)
      }
      Using.resource(new Store(path, time(24 * 90))) { db =>
        assertEquals(queueRows(db).map(_("id").str), Vector(consent))
        assertEquals(queueRows(db).head("owner_status").str, "confirmed")
        assertEquals(queueRows(db).head("consent_expires_on").str, "2026-04-01")
      }
      Using.resource(new Store(path, time(24 * 91))) { db =>
        db.reopen(removal)
        val rows = queueRows(db)
        assertEquals(rows.map(_("id").str), Vector(removal, consent))
        assertEquals(rows.head("removal_pending"), True)
        assertEquals(rows.head("owner_status").str, "unconfirmed")
        assertEquals(rows(1)("owner_status").str, "expired")
        assertEquals(rows(1)("consent_expires_on").str, "2026-04-01")
        assert(!db.ownerQueue().render().contains("private removal note"))
        assertEquals(db.corrections().arr.head("id").str, request)
        db.resolveCorrection(request)
        assertEquals(queueRows(db).map(_("id").str), Vector(consent, removal))
      }
    }

  test("owner queue refuses preview and CLI reads existing pilot without changing export bytes"):
    Using.resource(new Store(":memory:", time())) { preview =>
      intercept[IllegalArgumentException](preview.ownerQueue())
    }
    temp { previewPath =>
      Using.resource(new Store(previewPath, time()))(_.submit(listing()))
      val original = Files.readAllBytes(java.nio.file.Path.of(previewPath)).toVector
      intercept[IllegalArgumentException](new Store(previewPath, time(), readOnlyPilot = true))
      assertEquals(Files.readAllBytes(java.nio.file.Path.of(previewPath)).toVector, original)
    }
    temp { path =>
      val p = proof()
      p("checked_on") = ujson.Str(java.time.LocalDate.now().toString)
      val pending = Using.resource(new Store(path)) { db =>
        db.enablePilot()
        val approved = named(db, "export fixture")
        db.confirmOwner(approved, db.issueOwner(approved, channel), "pilot-and-export")
        db.checkReview(approved, "first", p)(activeReviewer)
        db.approveReview(approved, "second", stage(db, approved))(activeReviewer)
        named(db, "pending fixture")
      }
      def cli(command: String): String =
        val out = new java.io.ByteArrayOutputStream()
        Console.withOut(out)(Main.main(Array("--db", path, command)))
        out.toString(java.nio.charset.StandardCharsets.UTF_8)
      val before = cli("export")
      assertEquals(ujson.read(before).arr.size, 1)
      val original = Files.readAllBytes(java.nio.file.Path.of(path)).toVector
      val queue = cli("owner-queue")
      assertEquals(ujson.read(queue).arr.map(_("id").str).toVector, Vector(pending))
      assertEquals(Files.readAllBytes(java.nio.file.Path.of(path)).toVector, original)
      assertEquals(cli("export"), before)
    }
