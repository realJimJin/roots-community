// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, URLDecoder}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{FileAlreadyExistsException, Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.zip.{ZipEntry, ZipOutputStream}
import scala.util.Using
import scala.util.control.NonFatal

/** Only fixed application paths can enter the local source download. Never walk the checkout. */
private object ApplicationFiles:
  val assets = Map(
    "roots/static/neighborhood.svg" -> "image/svg+xml",
    "roots/static/boston.svg" -> "image/svg+xml",
    "roots/static/map.js" -> "text/javascript; charset=utf-8",
    "roots/static/roots.css" -> "text/css; charset=utf-8"
  )
  private val paths = assets.keySet ++ Set(
    "LICENSE", "COPYING.md", "scala/project.scala", "scala/Domain.scala",
    "scala/Main.scala", "scala/Store.scala", "scala/Views.scala",
    "scala/PilotAccess.scala", "scala/PilotWeb.scala"
  )
  private val root = Path.of(".").toRealPath()
  val files = paths.iterator.map { name =>
    val file = root.resolve(name)
    require(file.toRealPath() == file && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS),
      "Start from a ROOTs checkout with regular application files")
    name -> Files.readAllBytes(file)
  }.toMap

  val archive: Array[Byte] =
    val bytes = new ByteArrayOutputStream
    Using.resource(new ZipOutputStream(bytes)) { out =>
      def add(name: String, content: Array[Byte]): Unit =
        val entry = new ZipEntry("ROOTs/" + name)
        entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0))
        out.putNextEntry(entry)
        out.write(content)
        out.closeEntry()
      add("RUN.txt", ("With JDK 21 and Scala CLI 1.8.1, run from this directory:\n" +
        "scala-cli run scala --server=false --jvm system -- serve\n" +
        "Open http://127.0.0.1:8000/sample for fictional examples. Keep the preview local.\n").getBytes(UTF_8))
      paths.toList.sorted.foreach(name => add(name, files(name)))
    }
    bytes.toByteArray

private final class Web(store: Store, port: Int, access: Option[PilotAccess]):
  private val pilot = new PilotWeb(access, port)
  private val origins = Set(s"127.0.0.1:$port", s"localhost:$port")
  private val policy = "default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self'; " +
    "form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
  private val source = Views.page("Source code", """<section class="sheet"><a href="/">Directory</a>
    <h1>Run your own ROOTs</h1><p>ROOTs is free software under AGPL-3.0-or-later, provided without warranty.</p>
    <p><a href="/source.zip" download="ROOTs-source.zip">Download the Scala application source</a></p>
    <p>The ZIP includes local assets and instructions for JDK 21 and Scala CLI. Directory records,
    submissions and review notes stay on the operator's computer.</p>
    <a href="/license">Read the GNU Affero General Public License</a></section>""", guest = true)

  private def send(x: HttpExchange, status: Int, mime: String, bytes: Array[Byte]): Unit =
    val headers = x.getResponseHeaders
    headers.set("Content-Type", mime)
    headers.set("Cache-Control", "no-store")
    headers.set("Content-Security-Policy", policy)
    headers.set("X-Content-Type-Options", "nosniff")
    headers.set("Permissions-Policy", "geolocation=(), camera=(), microphone=()")
    headers.set("Referrer-Policy", "same-origin")
    x.sendResponseHeaders(status, bytes.length)
    x.getResponseBody.write(bytes)

  private def html(x: HttpExchange, body: String, status: Int = 200): Unit =
    send(x, status, "text/html; charset=utf-8", body.getBytes(UTF_8))

  private def error(x: HttpExchange, status: Int): Unit =
    val message = status match
      case 401 => "Sign in at the ROOTs home page with a valid invitation."
      case 403 => "Request denied. Open the local form and try again."
      case 404 => "Page or listing unavailable."
      case 500 => "The local application could not complete this request."
      case _   => "Invalid request."
    send(x, status, "text/plain; charset=utf-8", message.getBytes(UTF_8))

  private def parse(data: String, limit: Int): Map[String, String] =
    if data.isEmpty then Map.empty
    else
      val fields = data.split("&", limit + 1)
      require(fields.length <= limit && data.length <= 16384)
      def decode(s: String) = URLDecoder.decode(s, UTF_8)
      val values = fields.map { pair =>
        val parts = pair.split("=", 2)
        decode(parts.head) -> decode(parts.lift(1).getOrElse(""))
      }.toMap
      require(values.size == fields.length)
      values

  private def publicPlace(id: String): Option[Place] = store.discover(Map.empty).find(_.id == id)

  private def get(x: HttpExchange, path: String, visit: Visit): Unit =
    val token = visit.csrf
    val args = parse(Option(x.getRequestURI.getRawQuery).getOrElse(""), 16)
    path match
      case "/" | "/sample" | "/export.json" =>
        val filters = List("q", "category", "town", "resource_type", "visit_mode", "view").map { key =>
          key -> args.getOrElse(key, "").take(if key == "q" then 150 else 100)
        }.toMap
        val sample = path == "/sample"
        val places =
          if sample then Domain.samples(filters)
          else if path == "/export.json" then store.exportable(filters)
          else store.discover(filters)
        if path == "/export.json" then
          send(x, 200, "application/json; charset=utf-8", ujson.writeToByteArray(ujson.Arr.from(places.map(_.json))))
        else html(x, Views.render(places, filters, sample,
          Option.when(visit.visitor == Visitor.Member)(token)))
      case "/login" => html(x, Views.login(token))
      case "/about"  => html(x, Views.about())
      case "/source" => html(x, source)
      case "/source.zip" =>
        x.getResponseHeaders.set("Content-Disposition", "attachment; filename=\"ROOTs-source.zip\"")
        send(x, 200, "application/zip", ApplicationFiles.archive)
      case "/license" => send(x, 200, "text/plain; charset=utf-8", ApplicationFiles.files("LICENSE"))
      case "/submit" => html(x, Views.intake(token, "submit"))
      case "/correction" =>
        publicPlace(args.getOrElse("id", "")) match
          case Some(p) => html(x, Views.intake(token, "correction", p.id, listingName = p.name))
          case None    => error(x, 404)
      case _ =>
        val asset = "roots" + path
        ApplicationFiles.assets.get(asset) match
          case Some(mime) => send(x, 200, mime, ApplicationFiles.files(asset))
          case None       => error(x, 404)

  private def redirect(x: HttpExchange, location: String, session: String): Unit =
    x.getResponseHeaders.set("Set-Cookie", pilot.cookie(session))
    x.getResponseHeaders.set("Location", location)
    send(x, 303, "text/plain; charset=utf-8", "Continue".getBytes(UTF_8))

  private def post(x: HttpExchange, path: String, host: String, visit: Visit): Unit =
    val token = visit.csrf
    val headers = x.getRequestHeaders
    val origin = Option(headers.getFirst("Origin"))
    if origin.exists(_ != s"http://$host") || origin.isDefined && headers.get("Origin").size() != 1 then
      return error(x, 403)
    if !Set("/submit", "/correction", "/login", "/logout").contains(path) || x.getRequestURI.getRawQuery != null then
      return error(x, 404)
    val mime = Option(headers.getFirst("Content-Type")).getOrElse("").takeWhile(_ != ';').trim
    if !mime.equalsIgnoreCase("application/x-www-form-urlencoded") then return error(x, 415)
    val length = Option(headers.getFirst("Content-Length")).flatMap(_.toIntOption).getOrElse(0)
    require(length > 0 && length <= 16384)
    val body = x.getRequestBody.readNBytes(length)
    require(body.length == length)
    val values = parse(UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString, 12)
    def field(key: String) = values.getOrElse(key, "")
    if !MessageDigest.isEqual(field("token").getBytes(UTF_8), token.getBytes(UTF_8)) then return error(x, 403)
    if path == "/login" then
      return access.flatMap(_.redeem(field("invite"))) match
        case Some(secret) => redirect(x, "/", secret)
        case None => html(x, Views.login(token, failed = true), 401)
    if path == "/logout" then
      access.foreach(_.logout(visit.session))
      return redirect(x, "/login", "")
    try
      if path == "/submit" then
        val allowed = Set("resource_type", "name", "category", "town", "website", "address")
        store.submit(ujson.Obj.from(values.iterator.collect {
          case (key, value) if allowed(key) => key -> ujson.Str(value)
        }))
      else store.requestCorrection(field("id"), field("kind"), field("note"))
      html(x, Views.received(), 201)
    catch
      // A suggestion must never tell a guest whether a pending matching record exists.
      case _: DuplicateSuggestion => html(x, Views.received(), 201)
      case bad: IllegalArgumentException =>
        if path == "/submit" then html(x, Views.intake(token, "submit", error = bad.getMessage, values = values), 400)
        else publicPlace(field("id")) match
          case Some(p) => html(x, Views.intake(token, "correction", p.id, bad.getMessage, values, p.name), 400)
          case None    => error(x, 404)

  def handle(x: HttpExchange): Unit =
    try
      val host = x.getRequestHeaders.getFirst("Host")
      val path = x.getRequestURI.getRawPath
      if host == null || !origins(host) || x.getRequestHeaders.get("Host").size() != 1 then error(x, 403)
      else if store.isPilot != access.isDefined then error(x, 403) // Preview was enrolled while running.
      else
        val visit = pilot.visit(x.getRequestHeaders.get("Cookie"))
        val method = x.getRequestMethod
        if !visit.visitor.allows(method, path, ApplicationFiles.assets.contains("roots" + path)) then
          if visit.visitor == Visitor.Guest && method == "GET" && path == "/" then
            html(x, Views.login(visit.csrf), 401)
          else if visit.visitor == Visitor.Guest then error(x, 401)
          else if visit.visitor == Visitor.Member && method == "GET" then html(x, Views.alreadySignedIn())
          else error(x, 404)
        else method match
          case "GET"  => get(x, path, visit)
          case "POST" => post(x, path, host, visit)
          case _      => error(x, 405)
    catch
      case _: IllegalArgumentException | _: java.nio.charset.CharacterCodingException => error(x, 400)
      case NonFatal(_) => if x.getResponseCode == -1 then error(x, 500)
    finally x.close()

object Main:
  private val usage = """ROOTs [--db PATH] COMMAND
    |serve [--port PORT] | queue | review-summary | inspect ID | submit FILE
    |review ID FILE | reopen ID | withdraw ID | corrections | resolve-correction ID | export
    |--db FILE pilot-init | pilot-serve [--port PORT] | invite | roster | revoke INVITATION_ID
    |reviewer-issue | reviewer-roster | reviewer-revoke REVIEWER_ID | review-check ID FILE | review-approve ID STAGE_ID
    |owner-issue ID OFFICIAL_HTTPS_URL | owner-confirm ID (pilot-only | pilot-and-export) [--allow-pin]
    |owner-status ID | owner-queue
    |Owner responses and reviewer credentials are read from the terminal or standard input.""".stripMargin

  private def serve(store: Store, port: Int, access: Option[PilotAccess]): Unit =
    require(port >= 0 && port <= 65535, "Invalid port")
    require(ApplicationFiles.archive.nonEmpty, "Application sources unavailable")
    val server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0)
    val bound = server.getAddress.getPort
    val web = new Web(store, bound, access)
    server.createContext("/", x => web.handle(x))
    val stop = new CountDownLatch(1)
    sys.addShutdownHook {
      server.stop(0)
      stop.countDown()
    }
    server.start()
    println(s"ROOTs local preview: http://127.0.0.1:$bound")
    System.out.flush()
    stop.await()

  private def payload(file: String): ujson.Value =
    val text = Files.readString(Path.of(file))
    try ujson.read(text)
    catch case NonFatal(_) => throw new IllegalArgumentException("Supply a valid JSON object")

  /** Use private permissions at creation. Never change an existing operator's permissions. */
  private def prepareDatabase(name: String): Unit =
    require(name.nonEmpty && !name.startsWith("file:") && !name.contains("?"), "Use a plain database path")
    val file = Path.of(name).toAbsolutePath
    if file.getFileSystem.supportedFileAttributeViews().contains("posix") then
      def mode(bits: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(bits))
      Files.createDirectories(file.getParent, mode("rwx------"))
      try Files.createFile(file, mode("rw-------"))
      catch case _: FileAlreadyExistsException => ()
      require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Use a regular database file")
    else Files.createDirectories(file.getParent)

  private def secret(label: String): String =
    val value = Option(System.console()) match
      case Some(console) =>
        val chars = console.readPassword("%s (hidden)> ", label)
        if chars == null then None
        else
          try Some(String.valueOf(chars))
          finally java.util.Arrays.fill(chars, 0.toChar)
      case None => Option(scala.io.StdIn.readLine())
    value.map(_.trim).filter(_.nonEmpty).getOrElse(throw new IllegalArgumentException("Missing credential"))

  private def run(args: List[String]): Unit =
    val (path, command) = args match
      case "--db" :: file :: rest => (file, rest)
      case _                      => ("data/roots.sqlite", args)
    if command.isEmpty || command == List("--help") then
      println(usage)
      return
    val ownerQueueOnly = command.headOption.contains("owner-queue")
    if ownerQueueOnly then
      require(command == List("owner-queue"), "Usage: ROOTs --db PATH owner-queue")
      require(args.head == "--db" && path != ":memory:" && path.nonEmpty &&
        !path.startsWith("file:") && !path.contains("?"), "Choose an initialized pilot database with --db")
      val file = Path.of(path)
      require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Choose an existing pilot database")
      if file.getFileSystem.supportedFileAttributeViews().contains("posix") then
        require(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)).drop(3) == "------",
          "Use a private database with owner-only file permissions")
    else if path != ":memory:" then prepareDatabase(path)
    def show(value: ujson.Value): Unit = println(ujson.write(value, indent = 2))
    Using.resource(new Store(path, readOnlyPilot = ownerQueueOnly)) { store =>
      if path != ":memory:" && (store.isPilot || command.head == "pilot-init") then
        val file = Path.of(path)
        if file.getFileSystem.supportedFileAttributeViews().contains("posix") then
          require(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)).drop(3) == "------",
            "Use a private database with owner-only file permissions")
      def authenticated[A](run: PilotAccess => A): A =
        require(store.isPilot && path != ":memory:", "Choose an initialized pilot database")
        Using.resource(new PilotAccess(path))(run)
      def reviewer(access: PilotAccess): String =
        access.reviewerId(secret("Reviewer credential")).getOrElse(
          throw new IllegalArgumentException("Invalid or expired reviewer credential"))
      def start(port: Int, pilotRequired: Boolean): Unit =
        if store.isPilot || pilotRequired then authenticated(auth => serve(store, port, Some(auth)))
        else serve(store, port, None)
      command match
        case List("pilot-init") =>
          require(args.head == "--db" && path != ":memory:", "Specify a dedicated pilot file with --db")
          store.enablePilot()
          authenticated(_ => println("Pilot enabled. Issue invitations only with permission."))
        case List("pilot-serve") => start(8000, true)
        case List("pilot-serve", "--port", port) => start(port.toIntOption.getOrElse(-1), true)
        case List("serve") => start(8000, false)
        case List("serve", "--port", port) => start(port.toIntOption.getOrElse(-1), false)
        case List("invite") => authenticated { auth =>
          val (id, code) = auth.invite()
          show(ujson.Obj("id" -> id, "invite" -> code))
        }
        case List("roster") => authenticated(auth => show(auth.roster()))
        case List("revoke", id) => authenticated(_.revoke(id))
        case List("reviewer-issue") => authenticated { auth =>
          val (id, key) = auth.reviewerIssue()
          show(ujson.Obj("id" -> id, "credential" -> key))
        }
        case List("reviewer-roster") => authenticated(auth => show(auth.reviewerRoster()))
        case List("reviewer-revoke", id) => authenticated(_.reviewerRevoke(id))
        case List("owner-issue", id, channel) => println(store.issueOwner(id, channel))
        case List("owner-confirm", id, scope) => store.confirmOwner(id, secret("Returned owner code"), scope)
        case List("owner-confirm", id, scope, "--allow-pin") =>
          store.confirmOwner(id, secret("Returned owner code"), scope, true)
        case List("owner-status", id) => show(store.ownerStatus(id))
        case List("owner-queue") => show(store.ownerQueue())
        case List("review-check", id, file) => authenticated { access =>
          store.checkReview(id, reviewer(access), payload(file))(access.reviewerActive)
        }
        case List("review-approve", id, stage) => authenticated { access =>
          store.approveReview(id, reviewer(access), stage)(access.reviewerActive)
        }
        case List("submit", file)            => println(store.submit(payload(file)))
        case List("queue")                   => show(store.queue())
        case List("review-summary")          => show(store.summary())
        case List("inspect", id)             => show(store.inspect(id))
        case List("review", id, file)        => store.review(id, payload(file))
        case List("corrections")             => show(store.corrections())
        case List("resolve-correction", id)  => store.resolveCorrection(id)
        case List("withdraw", id)            => store.withdraw(id)
        case List("reopen", id)              => show(store.reopen(id))
        case List("export")                  => show(ujson.Arr.from(store.exportable(Map.empty).map(_.json)))
        case _                               => throw new IllegalArgumentException(usage)
    }

  private def fail(message: String): Nothing =
    System.err.println(message)
    sys.exit(2)

  def main(argv: Array[String]): Unit =
    try run(argv.toList)
    catch
      case bad: IllegalArgumentException => fail(bad.getMessage)
      case _: java.io.IOException => fail("Check file paths, permissions and port availability.")
      case _: java.sql.SQLException => fail("Could not use the local SQLite database.")
