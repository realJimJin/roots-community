// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{Callable, CyclicBarrier, Executors, TimeUnit}
import scala.util.Using

class PilotAccessSuite extends munit.FunSuite:
  private val start = Instant.parse("2027-01-01T12:00:00Z")
  private val fixed = Clock.fixed(start, ZoneOffset.UTC)

  private def temporary(body: Path => Unit): Unit =
    val path = Files.createTempFile("roots-pilot-test-", ".sqlite")
    try body(path)
    finally Files.deleteIfExists(path)

  private def at[A](path: Path, instant: Instant)(body: PilotAccess => A): A =
    Using.resource(new PilotAccess(path.toString, Clock.fixed(instant, ZoneOffset.UTC)))(body)

  test("an invitation is single-use and the replacement session is independent"):
    Using.resource(new PilotAccess(":memory:", fixed)) { access =>
      val (id, code) = access.invite()
      assertEquals(code.length, 43)
      assert(!access.valid(code))
      assertEquals(access.roster()(0)("status").str, "invited")
      val session = access.redeem(code).get
      assertNotEquals(code, session)
      assertEquals(access.redeem(code), None)
      assertEquals(access.redeem(session), None)
      assert(access.valid(session))
      val row = access.roster()(0)
      assertEquals(row.obj.keySet.toSet, Set("id", "status", "expires_at"))
      assertEquals(row("id").str, id)
      assertEquals(row("status").str, "active")
      assertEquals(row("expires_at").str, start.plus(Duration.ofHours(8)).toString)
      access.logout(session)
      access.logout(session)
      assert(!access.valid(session))
      assertEquals(access.roster()(0)("status").str, "signed_out")
      assertEquals(access.redeem(code), None)
    }

  test("expiry is exclusive at 48 hours and sessions have an absolute 8-hour limit"):
    temporary { path =>
      val boundary = start.plus(Duration.ofHours(48))
      val (one, two) = at(path, start)(a => (a.invite()._2, a.invite()._2))
      val redeemedAt = boundary.minusMillis(1)
      val session = at(path, redeemedAt)(_.redeem(one).get)
      at(path, boundary) { access =>
        assertEquals(access.redeem(two), None)
        assert(access.valid(session))
        assertEquals(access.roster().arr.map(_("status").str).toSet, Set("expired", "active"))
      }
      val end = redeemedAt.plus(Duration.ofHours(8))
      assert(at(path, end.minusMillis(1))(_.valid(session)))
      assert(!at(path, end)(_.valid(session)))
    }

  test("concurrent connections can only redeem once and see revocations immediately"):
    temporary { path =>
      at(path, start) { a =>
        at(path, start) { b =>
          val (id, code) = a.invite()
          val pool = Executors.newFixedThreadPool(2)
          try
            val barrier = new CyclicBarrier(2)
            val attempts = List(a,b).map { access =>
              pool.submit(new Callable[Option[String]]:
                def call(): Option[String] =
                  barrier.await(5, TimeUnit.SECONDS)
                  access.redeem(code)
              )
            }
            val winners = attempts.flatMap(_.get(10, TimeUnit.SECONDS))
            assertEquals(winners.size, 1)
            assert(a.valid(winners.head) && b.valid(winners.head))
            b.revoke(id)
            assert(!a.valid(winners.head))
            assertEquals(a.roster()(0)("status").str, "revoked")
          finally pool.shutdownNow()
        }
      }
    }

  test("bad credentials and pre-use revocation leave no usable session or extra rows"):
    Using.resource(new PilotAccess(":memory:", fixed)) { access =>
      val (id, code) = access.invite()
      access.revoke(id)
      for input <- List("", " ", id, code, code + "=", "A" * 100000, "/" * 43) do
        assertEquals(access.redeem(input), None)
        assert(!access.valid(input))
      for _ <- 1 to 100 do assertEquals(access.redeem("a" * 43), None)
      assertEquals(access.roster().arr.size, 1)
      intercept[IllegalArgumentException](access.revoke("unknown"))
    }

  test("the browser and reviewer credentials are separate and persist only as digests"):
    temporary { path =>
      val (id, reviewer) = at(path, start)(_.reviewerIssue())
      val (pilot, code) = at(path, start)(_.invite())
      def saved = new String(Files.readAllBytes(path), ISO_8859_1)
      assert(!saved.contains(code) && !saved.contains(reviewer))
      at(path, start) { access =>
        assertEquals(access.reviewerId(reviewer), Some(id))
        assert(access.reviewerActive(id))
        assert(!access.reviewerActive(pilot))
        assert(!access.reviewerActive(reviewer))
        assertEquals(access.reviewerId(code), None)
        assertEquals(access.reviewerId(id), None)
        assert(!access.valid(reviewer))
        assertEquals(access.redeem(reviewer), None)
        intercept[IllegalArgumentException](access.revoke(id))
        intercept[IllegalArgumentException](access.reviewerRevoke(pilot))
        val session = access.redeem(code).get
        assertEquals(access.reviewerId(session), None)
        val roster = access.roster().render()
        for credential <- List(id, code, session, reviewer) do
          assert(!roster.contains(credential))
        assert(!saved.contains(session))
        access.reviewerRevoke(id)
        assert(!access.reviewerActive(id))
        assert(access.valid(session))
      }
      assertEquals(at(path, start)(_.reviewerId(reviewer)), None)
    }

  test("reviewer inventory is separate, sorted and never discloses secrets"):
    temporary { path =>
      val (first, second, participant) = at(path, start) { access =>
        assert(access.reviewerRoster().arr.isEmpty)
        (access.reviewerIssue(), access.reviewerIssue(), access.invite())
      }
      val later = at(path, start.plusMillis(1))(_.reviewerIssue())
      val end = start.plus(Duration.ofDays(90))
      at(path, start) { access =>
        val rows = access.reviewerRoster().arr
        assertEquals(rows.map(_("id").str).toVector,
          Vector(first._1, second._1).sorted :+ later._1)
        assertEquals(rows.map(_("status").str).toVector, Vector("active", "active", "not-yet-valid"))
        assert(rows.forall(_.obj.keySet.toSet == Set("id", "status", "expires_at")))
        for row <- rows do
          val expected = if row("id").str == later._1 then end.plusMillis(1) else end
          assertEquals(row("expires_at").str, expected.toString)
        val rendered = access.reviewerRoster().render()
        for sensitive <- List(first._2, second._2, later._2, participant._1, participant._2) do
          assert(!rendered.contains(sensitive))
        assertEquals(access.roster().arr.map(_("id").str).toVector, Vector(participant._1))
        access.reviewerRevoke(first._1)
      }
      at(path, end) { access =>
        val statuses = access.reviewerRoster().arr.map(row => row("id").str -> row("status").str).toMap
        assertEquals(statuses, Map(first._1 -> "revoked", second._1 -> "expired", later._1 -> "active"))
        assert(!access.reviewerActive(first._1) && !access.reviewerActive(second._1))
        assert(access.reviewerActive(later._1))
      }
    }

  test("reviewer credentials stop working after exactly 90 days"):
    temporary { path =>
      val (id, key) = at(path, start)(_.reviewerIssue())
      val end = start.plus(Duration.ofDays(90))
      assertEquals(at(path, end.minusMillis(1))(_.reviewerId(key)), Some(id))
      assert(at(path, end.minusMillis(1))(_.reviewerActive(id)))
      assertEquals(at(path, end)(_.reviewerId(key)), None)
      assert(!at(path, end)(_.reviewerActive(id)))
      assertEquals(at(path, start.minusMillis(1))(_.reviewerId(key)), None)
      assert(!at(path, start.minusMillis(1))(_.reviewerActive(id)))
    }
