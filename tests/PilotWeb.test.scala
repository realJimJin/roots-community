// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

class PilotWebSuite extends munit.FunSuite:
  test("new endpoints are closed to guests; only explicit license and login routes are open"):
    for path <- List("/", "/sample", "/submit", "/correction", "/export.json", "/new-route") do
      assert(!Visitor.Guest.allows("GET", path))
      assert(!Visitor.Guest.allows("POST", path))
      assert(Visitor.Member.allows("GET", path))
    for path <- List("/source", "/source.zip", "/license") do
      assert(Visitor.Guest.allows("GET", path))
      assert(!Visitor.Guest.allows("POST", path))
    assert(Visitor.Guest.allows("POST", "/login"))
    assert(Visitor.Guest.allows("GET", "/static/roots.css", staticAsset = true))
    assert(!Visitor.Guest.allows("GET", "/static/private.sqlite"))
    assert(!Visitor.Member.allows("POST", "/login"))
    assert(!Visitor.Preview.allows("POST", "/login"))

  test("sessions bind form tokens to one browser and ambiguous cookies fail closed"):
    scala.util.Using.resource(new PilotAccess(":memory:")) { access =>
      val web = new PilotWeb(Some(access), 8012)
      def authorized() = web.cookie(access.redeem(access.invite()._2).get).takeWhile(_ != ';')
      val a = authorized()
      val b = authorized()
      def visit(value: String) = web.visit(java.util.List.of(value))
      assertEquals(visit(a).visitor, Visitor.Member)
      assertEquals(visit(a).csrf, visit(a).csrf)
      assertNotEquals(visit(a).csrf, visit(b).csrf)
      assertNotEquals(visit(a).csrf, web.visit(null).csrf)
      assertEquals(visit(a + "; " + b).visitor, Visitor.Guest)
      assertEquals(visit("unknown=ignored").visitor, Visitor.Guest)
    }
