// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.util.Locale
import scala.collection.immutable.VectorMap

/** One primary, human-checked way to use a place. Never infer it from an address. */
enum VisitMode(val key: String, val label: String, val hasVenue: Boolean):
  case WalkIn extends VisitMode("walk_in", "Walk in", true)
  case Appointment extends VisitMode("appointment", "By appointment", true)
  case Scheduled extends VisitMode("scheduled", "Scheduled sessions", true)
  case Delivery extends VisitMode("delivery", "Delivery", false)
  case Mobile extends VisitMode("mobile", "Comes to you", false)
  case Online extends VisitMode("online", "Online", false)

object VisitMode:
  def fromKey(key: String): Option[VisitMode] = values.find(_.key == key)

/** Public projection only. No private evidence, review notes or correction payloads. */
final case class Place(
    id: String, name: String, category: String, town: String, website: String,
    address: String, basis: String, sourceUrl: String, checkedOn: String, recheckOn: String,
    resourceType: String, latitude: Option[Double], longitude: Option[Double],
    visitMode: Option[VisitMode] = None
):
  def json: ujson.Value =
    def number(n: Option[Double]): ujson.Value = n.fold[ujson.Value](ujson.Null)(ujson.Num(_))
    val result = ujson.Obj(
      "id" -> id, "name" -> name, "category" -> category, "town" -> town,
      "website" -> website, "address" -> address, "basis" -> basis,
      "source_url" -> sourceUrl, "checked_on" -> checkedOn, "recheck_on" -> recheckOn,
      "resource_type" -> resourceType, "latitude" -> number(latitude), "longitude" -> number(longitude)
    )
    visitMode.foreach(mode => result("visit_mode") = ujson.Str(mode.key))
    result

final class DuplicateSuggestion extends IllegalArgumentException("Possible duplicate. Review existing record.")

object Domain:
  val categories = Vector(
    "Food & drink", "Groceries", "Fitness", "Healthcare", "Professional services",
    "Retail", "Education", "Banking & credit unions", "Chess & recreation",
    "Home & design", "Home improvement", "Technology", "Other"
  )
  val towns = Vector(
    "Boston", "Cambridge", "Somerville", "Quincy", "Brookline", "Malden", "Medford",
    "Newton", "Lexington", "Waltham", "Arlington", "Watertown", "Everett", "Revere",
    "Burlington", "Winchester", "Wellesley", "Concord", "Westford", "Andover", "Lowell",
    "Belmont", "Needham", "Natick", "Framingham", "Braintree", "Randolph", "Woburn",
    "Dedham", "Milton", "Wakefield", "Lynn", "Billerica", "Peabody", "Chelmsford",
    "Bedford", "Norwood", "Westwood", "Weymouth", "Sharon", "Acton", "Reading"
  )
  val resourceTypes: Map[String, String] = VectorMap(
    "business" -> "Business", "credit_union" -> "Credit union",
    "chess_club" -> "Chess club", "organization" -> "Organization or bank"
  )

  def matchesPlace(p: Place, filters: Map[String, String]): Boolean =
    def matches(key: String, value: String) = filters.get(key).forall(s => s.isEmpty || s == value)
    val words = filters.getOrElse("q", "").toLowerCase(Locale.ROOT).split("(?U)\\s+")
    val synonyms = p.category match
      case "Groceries" => "grocery groceries"
      case "Fitness" => "gym gyms"
      case "Banking & credit unions" => "bank banks banking credit union"
      case "Home improvement" => "home improvement renovation remodeling"
      case _ => ""
    val text = List(p.name, p.category, p.town, p.address, resourceTypes(p.resourceType),
                    p.visitMode.fold("")(_.label), synonyms)
      .mkString(" ").toLowerCase(Locale.ROOT)
    matches("town", p.town) && matches("category", p.category) &&
      matches("resource_type", p.resourceType) && matches("visit_mode", p.visitMode.fold("")(_.key)) &&
      words.forall(w => text.contains(w))

  /** These illustrations live outside storage, approvals and exports. */
  def samples(filters: Map[String, String]): Vector[Place] =
    import VisitMode.*
    Vector(
      ("Chess club", "chess_club", "Chess & recreation", "Cambridge", Some((42.377, -71.119)), Scheduled),
      ("Community center", "organization", "Education", "Quincy", Some((42.251, -71.005)), Scheduled),
      ("Credit union", "credit_union", "Banking & credit unions", "Boston", Some((42.354, -71.060)), Appointment),
      ("Grocery store", "business", "Groceries", "Somerville", Some((42.388, -71.095)), WalkIn),
      ("Home design studio", "business", "Home & design", "Newton", Some((42.330, -71.205)), Appointment),
      ("Martial arts gym", "business", "Fitness", "Brookline", Some((42.332, -71.126)), Scheduled),
      ("Restaurant", "business", "Food & drink", "Boston", Some((42.321, -71.060)), WalkIn),
      ("Tutoring service", "business", "Education", "Boston", None, Online),
      ("Grocery delivery", "business", "Groceries", "Quincy", None, Delivery),
      ("Home repair service", "business", "Home improvement", "Lexington", None, Mobile),
      ("Bank branch", "organization", "Banking & credit unions", "Malden", Some((42.426, -71.067)), WalkIn)
    ).zipWithIndex.map { case ((name, kind, category, town, point, mode), index) =>
      Place(s"sample-$index", name, category, town, "", "", "", "", "", "", kind,
        point.map(_._1), point.map(_._2), Some(mode))
    }.filter(matchesPlace(_, filters))
