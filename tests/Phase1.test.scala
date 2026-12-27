// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.nio.file.Files
import java.time.{Clock, Instant, ZoneOffset}
import scala.util.Using
import ujson.{Obj, Str, True}

/** Fixed clocks make the review boundary independent of the operator's calendar. */
class Phase1Suite extends munit.FunSuite:
  private def clock(day: Int) = Clock.fixed(
    Instant.parse("2026-01-01T12:00:00Z").plusSeconds(day * 86400L), ZoneOffset.UTC
  )
  private def listing(kind: String = "business") = Obj(
    "name" -> "Synthetic fixture", "category" -> "Education", "town" -> "Boston",
    "resource_type" -> kind, "address" -> "Fictional venue"
  )
  private def proof() = Obj(
    "basis" -> "owner public self-identification", "source_url" -> "https://example.invalid/",
    "checked_on" -> "2026-01-01", "ownership_explicit" -> True, "address_public" -> True,
    "location_current" -> True, "publication_permitted" -> True, "reviewed_by_human" -> True,
    "reviewer_note" -> "private field"
  )

  test("the last valid day includes the pin and the next day hides both views"):
    val file = Files.createTempFile("roots-boundary-", ".sqlite")
    try
      val id = Using.resource(new Store(file.toString, clock(0))) { db =>
        val id = db.submit(listing())
        val p = proof()
        p("latitude") = 42.35
        p("longitude") = -71.06
        p("coordinates_verified") = True
        db.review(id, p)
        id
      }
      Using.resource(new Store(file.toString, clock(90))) { db =>
        val rows = db.discover(Map.empty)
        assertEquals(rows.map(_.id), Vector(id))
        assertEquals(rows.head.latitude, Some(42.35))
        assert(!rows.head.json.render().contains("private field"))
        intercept[IllegalArgumentException](db.reopen(id))
      }
      Using.resource(new Store(file.toString, clock(91))) { db =>
        assert(db.discover(Map.empty).isEmpty)
        assertEquals(db.summary()("overdue").num, 1.0)
        db.reopen(id)
        assertEquals(db.inspect(id)("latitude"), ujson.Null)
        intercept[IllegalArgumentException](db.review(id, proof()))
        assert(db.discover(Map.empty).isEmpty)
      }
    finally Files.deleteIfExists(file)

  test("all community types require official evidence and never inherit a business claim"):
    for kind <- Vector("chess_club", "organization", "credit_union") do
      Using.resource(new Store(":memory:", clock(0))) { db =>
        val id = db.submit(listing(kind))
        intercept[IllegalArgumentException](db.review(id, proof()))
        val p = proof()
        p("basis") = Str("official organization source")
        p("type_confirmed") = True
        p.obj.remove("ownership_explicit")
        db.review(id, p)
        assertEquals(db.discover(Map("resource_type" -> kind)).map(_.basis),
          Vector("official organization source"))
        assert(db.discover(Map("resource_type" -> "business")).isEmpty)
      }

  test("ordinary discovery does not require a pin and withdrawal clears the public result"):
    Using.resource(new Store(":memory:", clock(0))) { db =>
      val entry = listing()
      entry.obj.remove("address")
      val id = db.submit(entry)
      assert(db.discover(Map.empty).isEmpty)
      db.review(id, proof())
      val rows = db.discover(Map("q" -> "education FIXTURE boston"))
      assertEquals(rows.map(_.id), Vector(id))
      assert(!Views.render(rows, Map.empty, false).contains("data-pin="))
      db.withdraw(id)
      assert(db.discover(Map.empty).isEmpty)
      intercept[IllegalArgumentException](db.inspect(id))
    }

  test("a service area is searchable without creating a customer address or pin"):
    Using.resource(new Store(":memory:", clock(0))) { db =>
      val input = listing()
      input.obj.remove("address")
      input("category") = Str("Home improvement")
      input("visit_mode") = Str("walk_in")
      val id = db.submit(input)
      assertEquals(db.inspect(id)("visit_mode"), ujson.Null)
      val p = proof()
      p("visit_mode") = Str("mobile")
      intercept[IllegalArgumentException](db.review(id, p))
      p("visit_mode_verified") = True
      p("visit_mode") = Str("walk_in")
      intercept[IllegalArgumentException](db.review(id, p))
      p("visit_mode") = Str("mobile")
      db.review(id, p)
      val result = db.exportable(Map("town" -> "Boston", "visit_mode" -> "mobile", "q" -> "renovation"))
      assertEquals(result.map(_.id), Vector(id))
      assertEquals(result.head.json("visit_mode").str, "mobile")
      assert(db.discover(Map("visit_mode" -> "walk_in")).isEmpty)
      val html = Views.render(result, Map.empty, false)
      assert(html.contains("Serves Boston") && !html.contains("Street map") && !html.contains("data-pin="))
    }

  test("delivery and online records cannot expose a warehouse, office or home"):
    Using.resource(new Store(":memory:", clock(0))) { db =>
      val id = db.submit(listing())
      val p = proof()
      p("visit_mode_verified") = True
      for mode <- List("delivery", "online", "mobile", "invalid") do
        p("visit_mode") = Str(mode)
        intercept[IllegalArgumentException](db.review(id, p))
        assert(db.discover(Map.empty).isEmpty)
      p("visit_mode") = Str("appointment")
      db.review(id, p)
      assertEquals(db.discover(Map("visit_mode" -> "appointment")).map(_.id), Vector(id))
    }

  test("unknown visit mode excludes all results and missing mode stays unknown"):
    Using.resource(new Store(":memory:", clock(0))) { db =>
      val id = db.submit(listing())
      db.review(id, proof())
      assert(!db.exportable(Map.empty).head.json.obj.contains("visit_mode"))
      assert(db.discover(Map("visit_mode" -> "anything")).isEmpty)
      assert(db.discover(Map("visit_mode" -> "walk_in")).isEmpty)
    }

  test("single-task searches cover all five requested sectors"):
    for q <- List("groceries", "banks", "chess club", "gyms", "home improvement") do
      assert(Domain.samples(Map("q" -> q)).nonEmpty, q)
    assertEquals(Domain.samples(Map("visit_mode" -> "delivery")).map(_.town), Vector("Quincy"))
    assertEquals(Domain.samples(Map("q" -> "chess", "visit_mode" -> "scheduled")).size, 1)
