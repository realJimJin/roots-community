// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.net.{URI, URISyntaxException}
import java.sql.{DriverManager, PreparedStatement, ResultSet, Types}
import java.time.{Clock, LocalDate}
import java.time.format.DateTimeParseException
import java.nio.charset.StandardCharsets.UTF_8
import java.security.{MessageDigest, SecureRandom}
import java.util.{Base64, Locale, UUID}
import scala.util.Using
import ujson.{Arr, Null as JsonNull, Num, Obj, Str, Value}

/** Validation happens before persistence. A submission cannot grant itself a pin or approval. */
private object StoreRules:
  final case class Pin(latitude: Double, longitude: Double)
  final case class Evidence(basis: String, source: String, checked: LocalDate, note: String, pin: Option[Pin], mode: Option[VisitMode])

  def invalid(message: String): Nothing = throw new IllegalArgumentException(message)

  // String.isBlank alone misses, for example, non-breaking spaces in a name or public address.
  private def space(c: Char): Boolean =
    Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085'

  def validText(value: String, limit: Int, optional: Boolean = false): Boolean =
    value != null && value.codePointCount(0, value.length) <= limit && !value.contains('\u0000') &&
      (optional || !value.forall(space)) &&
      !value.codePoints().anyMatch(cp => cp >= 0xd800 && cp <= 0xdfff)

  def field(p: Value, key: String, limit: Int = 300, default: Option[String] = None): String =
    val value = p.objOpt.getOrElse(invalid("Supply a JSON object")).get(key) match
      case Some(Str(s)) => s
      case None         => default.getOrElse(invalid(s"Missing $key"))
      case _            => invalid(s"Invalid $key")
    if !validText(value, limit, default.contains("")) then invalid(s"Invalid $key")
    value.substring(value.indexWhere(c => !space(c)) max 0, value.lastIndexWhere(c => !space(c)) + 1)

  def safeUrl(text: String): Boolean =
    validText(text, 1000) && {
      try
        val address = new URI(text)
        "https".equalsIgnoreCase(address.getScheme) && address.getHost != null &&
          address.getRawUserInfo == null && address.getPort <= 65535
      catch case _: URISyntaxException => false
    }

  def url(p: Value, key: String, optional: Boolean = false): String =
    val text = field(p, key, 1000, Option.when(optional)(""))
    if text.nonEmpty && !safeUrl(text) then invalid(s"$key must be an HTTPS URL without credentials")
    text

  private def attested(p: Value, key: String): Boolean =
    p.obj.get(key).contains(ujson.True)

  def inRegion(lat: Double, lon: Double): Boolean =
    lat >= 42.15 && lat <= 42.70 && lon >= -71.50 && lon <= -70.85

  private def coordinates(p: Value, address: String): Option[Pin] =
    (p.obj.getOrElse("latitude", JsonNull), p.obj.getOrElse("longitude", JsonNull)) match
      case (JsonNull, JsonNull) => None
      case (Num(lat), Num(lon)) if inRegion(lat, lon) =>
        if address.forall(space) || !attested(p, "coordinates_verified") then
          invalid("Mapping requires a public address and verified coordinates")
        Some(Pin(lat, lon))
      case _ => invalid("Supply both latitude and longitude as numbers in Greater Boston")

  def validBasis(kind: String, basis: String): Boolean = kind match
    case "business" => basis == "owner public self-identification" || basis == "explicit credible verification"
    case "credit_union" | "chess_club" | "organization" => basis == "official organization source"
    case _ => false

  def evidence(p: Value, kind: String, address: String, today: LocalDate): Evidence =
    val basis = field(p, "basis")
    if !validBasis(kind, basis) then
      invalid(if kind == "business" then "Explicit ownership evidence required" else "Official organization source required")
    val required = if kind == "business" then "ownership_explicit" else "type_confirmed"
    for key <- Seq(required, "location_current", "publication_permitted", "address_public", "reviewed_by_human") do
      if !attested(p, key) then invalid(s"Required reviewer attestation: $key")
    val checked =
      try LocalDate.parse(field(p, "checked_on", 10))
      catch case _: DateTimeParseException => invalid("Use YYYY-MM-DD for checked_on")
    if checked.isAfter(today) || checked.isBefore(today.minusDays(90)) then
      invalid("Evidence must be recent and not future dated")
    val mode = p.obj.get("visit_mode").map { _ =>
      if !attested(p, "visit_mode_verified") then invalid("Check the customer access method first")
      val chosen = VisitMode.fromKey(field(p, "visit_mode")).getOrElse(invalid("Unknown visit mode"))
      if chosen.hasVenue != address.nonEmpty then
        invalid("Only venue-based services may include a public address, and they require one")
      chosen
    }
    Evidence(basis, url(p, "source_url"), checked, field(p, "reviewer_note", 2000), coordinates(p, address), mode)

/** The CLI and loopback server share the existing SQLite file format.
  * Only discover returns public records. Administrative queries use explicit column lists.
  */
final class Store(path: String, clock: Clock = Clock.systemDefaultZone(), readOnlyPilot: Boolean = false) extends AutoCloseable:
  import StoreRules.*

  private val db =
    if readOnlyPilot then
      val config = new org.sqlite.SQLiteConfig()
      config.setReadOnly(true)
      DriverManager.getConnection("jdbc:sqlite:" + path, config.toProperties)
    else DriverManager.getConnection("jdbc:sqlite:" + path)
  private var enrolled = false
  try
    execute("PRAGMA busy_timeout=5000")
    enrolled = isPilot
    if readOnlyPilot then requirePilot()
    else
      if !enrolled then migrate()
      // M07 files keep their existing approvals, with no inferred access mode.
      def hasMode = rows(s"PRAGMA table_info($places)")(_.getString("name")).contains("visit_mode")
      if !hasMode then transaction {
        if !hasMode then execute(s"ALTER TABLE $places ADD COLUMN visit_mode TEXT")
      }
  catch
    case problem: Throwable =>
      db.close()
      throw problem

  override def close(): Unit = synchronized { db.close() }

  private def today: LocalDate = LocalDate.now(clock)
  private type Param = String | Double | Null

  private def prepared[A](sql: String, params: Seq[Param])(run: PreparedStatement => A): A =
    synchronized {
      Using.resource(db.prepareStatement(sql)) { stmt =>
        params.zipWithIndex.foreach {
          case (null, i)          => stmt.setNull(i + 1, Types.REAL)
          case (n: Double, i)     => stmt.setDouble(i + 1, n)
          case (value: String, i) => stmt.setString(i + 1, value)
        }
        run(stmt)
      }
    }

  private def write(sql: String, params: Param*): Int =
    prepared(sql, params)(_.executeUpdate())

  private def rows[A](sql: String, params: Param*)(read: ResultSet => A): Vector[A] =
    prepared(sql, params) { stmt =>
      Using.resource(stmt.executeQuery()) { rs =>
        val values = Vector.newBuilder[A]
        while rs.next() do values += read(rs)
        values.result()
      }
    }

  private def execute(sql: String): Unit =
    Using.resource(db.createStatement())(_.execute(sql))
    ()

  // Take SQLite's writer lock before reading schema or recording an expiry.
  private def transaction[A](body: => A): A = synchronized {
    execute("BEGIN IMMEDIATE")
    try
      val result = body
      execute("COMMIT")
      result
    catch
      case problem: Throwable =>
        try execute("ROLLBACK")
        catch case rollback: Throwable => problem.addSuppressed(rollback)
        throw problem
  }

  private def migrate(): Unit =
    val additions = Vector(
      "resource_type" -> """TEXT NOT NULL DEFAULT 'business'
          CHECK(resource_type IN ('business','credit_union','chess_club','organization'))""",
      "latitude" -> "REAL",
      "longitude" -> "REAL"
    )
    def columns = rows("PRAGMA table_info(listings)")(_.getString("name")).toSet
    val present = columns
    if !additions.forall(pair => present.contains(pair._1)) then
      transaction {
        execute("""CREATE TABLE IF NOT EXISTS listings(
          id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL,
          town TEXT NOT NULL, website TEXT NOT NULL, address TEXT NOT NULL,
          status TEXT NOT NULL CHECK(status IN ('pending','approved','withdrawn')),
          basis TEXT, source_url TEXT, checked_on TEXT, recheck_on TEXT, reviewer_note TEXT)""")
        val existing = columns
        // All identifiers and definitions come from the fixed additions above.
        for (col, definition) <- additions if !existing.contains(col) do
          execute(s"ALTER TABLE listings ADD COLUMN $col $definition")
      }
    execute("""CREATE TABLE IF NOT EXISTS corrections(
      id TEXT PRIMARY KEY, listing_id TEXT NOT NULL,
      kind TEXT NOT NULL CHECK(kind IN ('correction','removal')),
      note TEXT NOT NULL, received_on TEXT NOT NULL)""")
    execute("""CREATE TABLE IF NOT EXISTS reopen_log(
      listing_id TEXT NOT NULL, recheck_on TEXT NOT NULL, reopened_on TEXT NOT NULL)""")

  def submit(p: Value): String =
    val name = field(p, "name")
    val kind = field(p, "resource_type", default = Some("business"))
    val category = field(p, "category")
    val town = field(p, "town")
    if !Domain.resourceTypes.contains(kind) then invalid("Unsupported resource type")
    if !Domain.categories.contains(category) || !Domain.towns.contains(town) then
      invalid("Unsupported category or town")
    val website = url(p, "website", optional = true)
    val address = field(p, "address", default = Some(""))
    val id = UUID.randomUUID().toString
    val count = write(s"""INSERT INTO $places(id,name,category,town,website,address,resource_type,status)
      SELECT ?,?,?,?,?,?,?,'pending' WHERE NOT EXISTS (
        SELECT 1 FROM $places WHERE lower(name)=lower(?) AND town=? AND status!='withdrawn'
      )""", id, name, category, town, website, address, kind, name, town)
    if count != 1 then throw new DuplicateSuggestion
    id

  // Earlier writers may have admitted URLs or text that we would reject on new intake.
  private def validListing(rs: ResultSet): Boolean =
    validText(rs.getString("id"), 300) && validText(rs.getString("name"), 300) &&
      validText(rs.getString("address"), 300, optional = true) &&
      Domain.categories.contains(rs.getString("category")) && Domain.towns.contains(rs.getString("town")) &&
      Domain.resourceTypes.contains(rs.getString("resource_type")) &&
      (rs.getString("website") == "" || safeUrl(rs.getString("website")))

  private final case class Submission(kind: String, address: String, website: String, fingerprint: String)

  private def fingerprint(rs: ResultSet): String =
    val fields = Seq("id", "name", "category", "town", "website", "address", "resource_type")
    OwnerReview.digest(ujson.write(Arr.from(fields.map(k => Str(rs.getString(k))))))

  private def pending(id: String): Submission =
    rows(s"""SELECT id,name,category,town,website,address,resource_type
          FROM $places WHERE id=? AND status='pending'""", id) { rs =>
      if !validListing(rs) then invalid("Invalid pending listing. Withdraw it and resubmit corrected details.")
      Submission(rs.getString("resource_type"), rs.getString("address"), rs.getString("website"), fingerprint(rs))
    }.headOption.getOrElse(invalid("Not a pending listing"))

  private def requireNoRemoval(id: String): Unit =
    if rows(s"SELECT 1 FROM $requests WHERE listing_id=? AND kind='removal' LIMIT 1", id)(_ => true).nonEmpty then
      invalid("Resolve the outstanding removal request before approval")

  def review(id: String, p: Value): Unit = transaction {
    if isPilot then invalid("Pilot listings require two reviewers")
    val item = pending(id)
    approve(id, evidence(p, item.kind, item.address, today))
  }

  // All callers hold a BEGIN IMMEDIATE lock from the first read until approval.
  private def recheckDate(checked: LocalDate, confirmed: Option[String]): LocalDate =
    confirmed.map(LocalDate.parse(_)).filter(_.isBefore(checked)).getOrElse(checked).plusDays(90)

  private def approve(id: String, verified: Evidence, confirmation: Option[String] = None): Unit =
    requireNoRemoval(id)
    val lat: Param = verified.pin.map(_.latitude).getOrElse(null)
    val lon: Param = verified.pin.map(_.longitude).getOrElse(null)
    val count = write(s"""UPDATE $places SET status='approved',basis=?,source_url=?,checked_on=?,
        recheck_on=?,reviewer_note=?,latitude=?,longitude=?,visit_mode=? WHERE id=? AND status='pending'""",
      verified.basis, verified.source, verified.checked.toString, recheckDate(verified.checked, confirmation).toString,
      verified.note, lat, lon, verified.mode.map(_.key).orNull, id)
    if count != 1 then invalid("Pending listing changed during review")

  def withdraw(id: String): Unit = transaction {
    val count = write(s"""UPDATE $places SET status='withdrawn',reviewer_note=NULL,basis=NULL,
        source_url=NULL,checked_on=NULL,recheck_on=NULL,name='Removed',website='',address='',
        latitude=NULL,longitude=NULL,visit_mode=NULL WHERE id=? AND status!='withdrawn'""", id)
    if count != 1 then invalid("No active listing")
    clearPilotReview(id)
  }

  private def storedPin(rs: ResultSet): Option[Pin] =
    // SQLite's getDouble would convert malformed text to a plausible numeric prefix.
    (rs.getObject("latitude"), rs.getObject("longitude")) match
      case (lat: java.lang.Number, lon: java.lang.Number)
          if validText(rs.getString("address"), 300) && inRegion(lat.doubleValue, lon.doubleValue) =>
        Some(Pin(lat.doubleValue, lon.doubleValue))
      case _ => None

  private def validEvidence(rs: ResultSet, day: String): Boolean =
    val checked = rs.getString("checked_on")
    val confirmation = if enrolled then Option(rs.getString("confirmed_on")) else None
    val datesValid =
      try checked.length == 10 && confirmation.forall(_ <= day) &&
          recheckDate(LocalDate.parse(checked), confirmation).toString == rs.getString("recheck_on")
      catch case _: DateTimeParseException => false
    datesValid && validBasis(rs.getString("resource_type"), rs.getString("basis")) &&
      safeUrl(rs.getString("source_url"))

  /** Only release current, well-formed approvals. A bad pin makes a place list-only. */
  private def current(day: String, id: Option[String] = None, forExport: Boolean = false): Vector[Place] =
    val restrict = if id.isDefined then "AND id=?" else ""
    val gate = if !enrolled then "" else
      """JOIN pilot_reviews r ON l.id=r.listing_id AND r.approved_by IS NOT NULL
          AND r.checked_by<>r.approved_by
          LEFT JOIN pilot_owners o ON o.listing_id=l.id AND o.scope=r.scope AND o.fingerprint=r.fingerprint"""
    val consent = if enrolled then "AND (l.resource_type<>'business' OR o.confirmed_on IS NOT NULL)" else ""
    val sharing = if forExport && enrolled then "AND r.scope='pilot-and-export'" else ""
    val binding = if enrolled then ",r.fingerprint,o.confirmed_on,o.allow_pin" else ""
    rows(s"""SELECT id,name,category,town,website,address,basis,source_url,checked_on,recheck_on,
        resource_type,latitude,longitude,visit_mode $binding FROM $places l $gate
        WHERE status='approved' AND checked_on<=? AND recheck_on>=? $restrict $consent $sharing ORDER BY name COLLATE NOCASE""",
      (Vector(day, day) ++ id)*) { rs =>
      val storedMode = Option(rs.getString("visit_mode"))
      val mode = storedMode.flatMap(VisitMode.fromKey)
      val consistent = storedMode.isEmpty || mode.exists(_.hasVenue == rs.getString("address").nonEmpty)
      Option.when(consistent && validListing(rs) && validEvidence(rs, day) &&
          (!enrolled || rs.getString("fingerprint") == fingerprint(rs))) {
        val pin = storedPin(rs).filter(_ =>
          !enrolled || rs.getString("resource_type") != "business" || rs.getInt("allow_pin") == 1)
        Place(rs.getString("id"), rs.getString("name"), rs.getString("category"), rs.getString("town"),
          rs.getString("website"), rs.getString("address"), rs.getString("basis"), rs.getString("source_url"),
          rs.getString("checked_on"), rs.getString("recheck_on"), rs.getString("resource_type"),
          pin.map(_.latitude), pin.map(_.longitude), mode)
      }
    }.flatten

  def discover(filters: Map[String, String]): Vector[Place] =
    current(today.toString).filter(place => Domain.matchesPlace(place, filters))

  def exportable(filters: Map[String, String]): Vector[Place] =
    current(today.toString, forExport = true).filter(place => Domain.matchesPlace(place, filters))

  def requestCorrection(id: String, kind: String, note: String): String =
    if kind != "removal" && kind != "correction" then invalid("Choose correction or removal")
    val description = field(Obj("description" -> note), "description", 1000)
    val day = today.toString
    val requestId = UUID.randomUUID().toString
    transaction {
      if current(day, Some(id)).isEmpty then invalid("Listing is no longer available")
      // A full routine queue must still accept urgent removal requests.
      val count = write(s"""INSERT INTO $requests(id,listing_id,kind,note,received_on)
        SELECT ?,?,?,?,? WHERE ?='removal' OR (SELECT count(*) FROM $requests WHERE kind='correction')<100""",
        requestId, id, kind, description, day, kind)
      if count != 1 then invalid("Correction queue is full. Contact the pilot coordinator.")
    }
    requestId

  def resolveCorrection(id: String): Unit =
    if write(s"DELETE FROM $requests WHERE id=?", id) != 1 then invalid("Unknown correction request")

  /** Operator-only projection. Never call this from a public endpoint. */
  private def record(rs: ResultSet): Obj =
    val metadata = rs.getMetaData
    val obj = Obj()
    for index <- 1 to metadata.getColumnCount do
      val value = rs.getObject(index) match
        case null                => JsonNull
        case n: java.lang.Number => Num(n.doubleValue())
        case s                   => Str(s.toString)
      obj(metadata.getColumnLabel(index)) = value
    obj

  def queue(): Value =
    Arr.from(rows(s"SELECT id,name,town,category,resource_type,status FROM $places ORDER BY name")(record))

  def corrections(): Value =
    Arr.from(rows(s"""SELECT id,listing_id,kind,note,received_on FROM $requests
      ORDER BY CASE WHEN kind='removal' THEN 0 ELSE 1 END,received_on,id""")(record))

  def inspect(id: String): Value =
    rows(s"""SELECT id,status,resource_type,name,category,town,website,address,basis,source_url,
            checked_on,recheck_on,latitude,longitude,visit_mode FROM $places WHERE id=? AND status!='withdrawn'""", id)(record)
      .headOption.getOrElse(invalid("No active listing with that ID"))

  def summary(): Value =
    val day = today.toString
    val totals = rows(s"""SELECT count(*) FILTER (WHERE status='pending') AS pending,
             count(*) FILTER (WHERE status='approved' AND recheck_on<?) AS overdue,
             (SELECT count(*) FROM $requests WHERE kind='removal') AS removal_requests,
             (SELECT count(*) FROM $requests WHERE kind='correction') AS correction_requests
          FROM $places""", day)(record).head
    totals("current") = Num(current(day).size)
    totals("as_of") = Str(day)
    totals("overdue_listings") = Arr.from(rows(s"""SELECT id,recheck_on FROM $places
      WHERE status='approved' AND recheck_on<? ORDER BY recheck_on,id""", day)(record))
    totals

  def reopen(id: String): Value = transaction {
    val day = today.toString
    val count = write(s"""INSERT INTO $reopens(listing_id,recheck_on,reopened_on)
      SELECT id,recheck_on,? FROM $places WHERE id=? AND status='approved' AND recheck_on<?""", day, id, day)
    if count != 1 then invalid("Only expired, previously approved listings can be reopened")
    val updated = write(s"""UPDATE $places SET status='pending',basis=NULL,source_url=NULL,checked_on=NULL,
      recheck_on=NULL,reviewer_note=NULL,latitude=NULL,longitude=NULL,visit_mode=NULL
      WHERE id=? AND status='approved' AND recheck_on<?""", id, day)
    if updated != 1 then invalid("Listing changed during reopen")
    clearPilotReview(id)
    Obj("id" -> id, "status" -> "pending")
  }

  /** Enrollment isolates pilot records even from binaries that predate authentication. */
  def isPilot: Boolean =
    rows("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pilot_reviews'")(_ => true).nonEmpty

  private def table(name: String): String =
    if enrolled then "pilot_" + name
    else if isPilot then invalid("Pilot enrollment changed. Restart with authenticated access.")
    else name

  private def places = table("listings")
  private def requests = table("corrections")
  private def reopens = table("reopen_log")

  def enablePilot(): Unit = synchronized {
    transaction {
      if !isPilot then
        for name <- Seq("listings", "corrections", "reopen_log") do
          if rows(s"SELECT 1 FROM $name LIMIT 1")(_ => true).nonEmpty then
            invalid("Pilot enrollment requires a new, empty database")
          execute(s"ALTER TABLE $name RENAME TO pilot_$name")
        execute("""CREATE TABLE pilot_owners(
          listing_id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, channel_host TEXT NOT NULL,
          code_digest TEXT, expires_at INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
          allow_pin INTEGER NOT NULL DEFAULT 0 CHECK(allow_pin IN (0,1)),
          confirmed_on TEXT, scope TEXT CHECK(scope IN ('pilot-only','pilot-and-export')))""")
        execute("""CREATE TABLE pilot_reviews(
          listing_id TEXT PRIMARY KEY, stage_id TEXT NOT NULL, fingerprint TEXT NOT NULL, evidence TEXT,
          checked_by TEXT NOT NULL, checked_at TEXT NOT NULL, approved_by TEXT, approved_at TEXT,
          scope TEXT NOT NULL CHECK(scope IN ('pilot-only','pilot-and-export')),
          CHECK(checked_by<>approved_by))""")
    }
    enrolled = true
  }

  private def requirePilot(): Unit =
    if !enrolled then invalid("Use an enrolled pilot database")

  private def clearPilotReview(id: String): Unit =
    if enrolled then
      write("DELETE FROM pilot_reviews WHERE listing_id=?", id)
      write("DELETE FROM pilot_owners WHERE listing_id=?", id)

  /** The operator independently checks the channel before handing over the code.
    * Matching a hostname alone cannot establish ownership. Never send or fetch here.
    */
  def issueOwner(id: String, channel: String): String = transaction {
    requirePilot()
    val item = pending(id)
    requireNoRemoval(id)
    if item.kind != "business" then invalid("Only businesses use owner verification")
    val host = OwnerReview.channelHost(item.website, channel)
    val code = OwnerReview.newCode()
    clearPilotReview(id)
    write("""INSERT INTO pilot_owners(listing_id,fingerprint,channel_host,code_digest,expires_at)
          VALUES (?,?,?,?,?)""", id, item.fingerprint, host, OwnerReview.digest(code),
          clock.instant().plusSeconds(48 * 3600).getEpochSecond.toString)
    code
  }

  def confirmOwner(id: String, code: String, scope: String, allowPin: Boolean = false): Unit =
    requirePilot()
    if !Set("pilot-only", "pilot-and-export")(scope) then invalid("Explicit pilot permission required")
    // Commit rejected attempts before reporting failure to the operator.
    val accepted = transaction {
      val item = pending(id)
      requireNoRemoval(id)
      if allowPin && item.address.isEmpty then invalid("A pin requires a public address")
      val now = clock.instant().getEpochSecond
      val challenge = rows("""SELECT code_digest FROM pilot_owners WHERE listing_id=? AND fingerprint=?
          AND code_digest IS NOT NULL AND confirmed_on IS NULL AND attempts<5 AND expires_at>? AND expires_at<=?""",
          id, item.fingerprint, now.toString, (now + 48 * 3600).toString)(_.getString(1)).headOption
      challenge.exists { expected =>
        val valid = code.length == 43 &&
          MessageDigest.isEqual(OwnerReview.digest(code).getBytes(UTF_8), expected.getBytes(UTF_8))
        if valid then
          write("""UPDATE pilot_owners SET confirmed_on=?, scope=?, allow_pin=?, code_digest=NULL WHERE listing_id=?""",
            today.toString, scope, if allowPin then "1" else "0", id)
        else
          write("""UPDATE pilot_owners SET attempts=attempts+1,
            code_digest=CASE WHEN attempts>=4 THEN NULL ELSE code_digest END WHERE listing_id=?""", id)
        valid
      }
    }
    if !accepted then invalid("Invalid, expired or consumed owner challenge")

  // One interpretation of the owner status, including inclusive consent
  // boundary and exclusive challenge deadline, for both operator projections.
  private val ownerStatusCase = """CASE WHEN confirmed_on<? THEN 'expired' WHEN confirmed_on IS NOT NULL THEN 'confirmed'
    WHEN attempts>=5 THEN 'locked' WHEN expires_at<=? THEN 'expired' ELSE 'pending' END"""

  /** Operator-only view for the independent reviewer. Never expose via HTTP. */
  def ownerStatus(id: String): Value =
    requirePilot()
    val business = inspect(id)("resource_type").str == "business"
    val result = rows(s"""SELECT channel_host,expires_at,confirmed_on,scope,allow_pin,
        date(confirmed_on, '+90 days') AS consent_expires_on,
        $ownerStatusCase AS status
        FROM pilot_owners WHERE listing_id=?""", today.minusDays(90).toString,
        clock.instant().getEpochSecond.toString, id)(record)
      .headOption.getOrElse(Obj("status" -> Str(if business then "unconfirmed" else "not-required")))
    result("id") = Str(id)
    result("review_state") = Str("unreviewed")
    result("allow_pin") = ujson.Bool(result.obj.get("allow_pin").contains(Num(1)))
    rows("""SELECT stage_id,checked_by,checked_at,approved_by,approved_at,scope,evidence FROM pilot_reviews
          WHERE listing_id=?""", id)(record).headOption.foreach { review =>
      result("review_state") = Str(if review("approved_by") == JsonNull then "checked" else "approved")
      review.obj.foreach { (key, value) =>
        result(key) = if key == "evidence" && value != JsonNull then ujson.read(value.str) else value
      }
    }
    result

  /** Minimal private operator queue: does not inspect listings, expose evidence,
    * change state or authorize any review. Never call this from HTTP.
    */
  def ownerQueue(): Value =
    requirePilot()
    val candidates = rows(s"""SELECT l.id AS id,
        CASE WHEN o.listing_id IS NULL THEN 'unconfirmed' ELSE $ownerStatusCase END AS owner_status,
        CASE WHEN o.confirmed_on IS NULL THEN o.expires_at END AS challenge_expires_at,
        date(o.confirmed_on, '+90 days') AS consent_expires_on,
        CASE WHEN r.listing_id IS NULL THEN 'unreviewed'
          WHEN r.approved_by IS NULL THEN 'checked' ELSE 'approved' END AS review_state,
        EXISTS(SELECT 1 FROM $requests c WHERE c.listing_id=l.id AND c.kind='removal') AS removal_pending
      FROM $places l LEFT JOIN pilot_owners o ON o.listing_id=l.id
      LEFT JOIN pilot_reviews r ON r.listing_id=l.id
      WHERE l.status='pending' AND l.resource_type='business'""",
      today.minusDays(90).toString, clock.instant().getEpochSecond.toString)(record)
    def priority(item: Obj): Int =
      (item("owner_status").str, item("review_state").str) match
        case ("confirmed", "checked") => 0
        case ("confirmed", _) => 1
        case ("expired" | "locked", _) => 2
        case ("unconfirmed", _) => 3
        case _ => 4 // pending owner response
    def deadline(item: Obj): Long =
      item("consent_expires_on") match
        case Str(day) => LocalDate.parse(day).plusDays(1).atStartOfDay(clock.getZone).toEpochSecond
        case _ => item("challenge_expires_at") match
          case Num(epoch) => epoch.toLong
          case _ => Long.MaxValue
    Arr.from(candidates.sortBy(item =>
      (if item("removal_pending").num == 1 then 0 else 1, priority(item), deadline(item), item("id").str)
    ).map { item =>
      item("removal_pending") = ujson.Bool(item("removal_pending").num == 1)
      for key <- Seq("challenge_expires_at", "consent_expires_on") if item(key) == JsonNull do
        item.obj.remove(key)
      item
    })

  private final case class Grant(scope: String, confirmed: Option[String])

  private def permission(id: String, item: Submission, p: Value, verified: Evidence): Grant =
    if item.kind != "business" then
      val exportAllowed = p.obj.get("export_permitted").contains(ujson.True)
      Grant(if exportAllowed then "pilot-and-export" else "pilot-only", None)
    else
      rows("""SELECT scope,confirmed_on,allow_pin FROM pilot_owners WHERE listing_id=?
              AND fingerprint=? AND code_digest IS NULL AND confirmed_on BETWEEN ? AND ? AND scope IS NOT NULL""",
        id, item.fingerprint, today.minusDays(90).toString, today.toString) { rs =>
          if verified.pin.isDefined && rs.getInt("allow_pin") != 1 then
            invalid("Separate owner permission is required to pin this address")
          Grant(rs.getString("scope"), Some(rs.getString("confirmed_on")))
      }.headOption.getOrElse(invalid("Obtain current owner confirmation and explicit permission first"))

  // The trusted CLI supplies liveness from the same SQLite file. The writer
  // lock prevents revocation racing the authorization decision.
  def checkReview(id: String, reviewer: String, p: Value)(reviewerActive: String => Boolean): Unit = transaction {
    requirePilot()
    val handle = OwnerReview.reviewerId(reviewer)
    if !reviewerActive(handle) then invalid("Active reviewer credential required")
    val item = pending(id)
    requireNoRemoval(id)
    val checked = evidence(p, item.kind, item.address, today)
    val grant = permission(id, item, p, checked)
    // Retain only fields needed for the second review. Drop extra input, including contact data.
    val payload = Obj.from(p.obj.iterator.filter((key, _) => OwnerReview.fields(key)))
    write("""INSERT OR REPLACE INTO pilot_reviews
        (listing_id,stage_id,fingerprint,checked_by,checked_at,scope,evidence) VALUES (?,?,?,?,?,?,?)""",
        id, UUID.randomUUID().toString, item.fingerprint, handle, clock.instant().toString,
        grant.scope, ujson.write(payload))
    ()
  }

  def approveReview(id: String, reviewer: String, stageId: String)(reviewerActive: String => Boolean): Unit = transaction {
    requirePilot()
    val handle = OwnerReview.reviewerId(reviewer)
    if !reviewerActive(handle) then invalid("Active reviewer credential required")
    val item = pending(id)
    val (first, scope, p) = rows("""SELECT checked_by,scope,evidence FROM pilot_reviews
        WHERE listing_id=? AND fingerprint=? AND stage_id=? AND approved_by IS NULL AND evidence IS NOT NULL""",
        id, item.fingerprint, stageId)(rs => (rs.getString(1), rs.getString(2), ujson.read(rs.getString(3))))
        .headOption.getOrElse(invalid("Inspect the current review stage before approving"))
    if first == handle then invalid("A different reviewer must approve")
    if !reviewerActive(first) then invalid("First reviewer credential is no longer active. Repeat the first review.")
    val checked = evidence(p, item.kind, item.address, today)
    val grant = permission(id, item, p, checked)
    if grant.scope != scope then invalid("Permission changed. Repeat the first review.")
    approve(id, checked, grant.confirmed)
    write("""UPDATE pilot_reviews SET approved_by=?, approved_at=?, evidence=NULL WHERE listing_id=?""",
      handle, clock.instant().toString, id)
    ()
  }

private object OwnerReview:
  import StoreRules.*
  private val random = new SecureRandom()
  private val encoder = Base64.getUrlEncoder.withoutPadding
  val fields = Set("basis", "source_url", "checked_on", "ownership_explicit", "type_confirmed",
    "location_current", "publication_permitted", "reviewed_by_human", "reviewer_note", "address_public",
    "coordinates_verified", "latitude", "longitude", "export_permitted", "visit_mode", "visit_mode_verified")

  def newCode(): String =
    val bytes = new Array[Byte](32)
    random.nextBytes(bytes)
    encoder.encodeToString(bytes)

  def digest(text: String): String =
    encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)))

  def reviewerId(value: String): String =
    if !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,47}") then invalid("Use a pseudonymous reviewer ID")
    value.toLowerCase(Locale.ROOT)

  def channelHost(website: String, channel: String): String =
    if !safeUrl(website) || !safeUrl(channel) then invalid("Use the verified HTTPS business website")
    val uri = new URI(channel)
    def host(uri: URI) = uri.getHost.toLowerCase(Locale.ROOT).stripPrefix("www.")
    if host(uri) != host(new URI(website)) || uri.getRawQuery != null || uri.getRawFragment != null ||
        (uri.getPort != -1 && uri.getPort != 443) || !host(uri).matches("[a-z0-9.-]+[.][a-z]{2,}") then
      invalid("Use a public HTTPS contact page on the business website without parameters")
    host(uri)
