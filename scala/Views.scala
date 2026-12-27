// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.net.{URI, URLEncoder}
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Try

/** Server-rendered views. Their only directory input is the public Place type. */
object Views:
  private def esc(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
      .replace("\"", "&quot;").replace("'", "&#x27;")

  private def encode(text: String): String = URLEncoder.encode(text, UTF_8)

  private val symbols = Map(
    "search" -> """<circle cx="10.5" cy="10.5" r="7"/><path d="m16 16 5 5"/>""",
    "pin" -> """<path d="M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0Z"/><circle cx="12" cy="10" r="2.6"/>""",
    "plus" -> """<path d="M5 12h14M12 5v14"/>""",
    "minus" -> """<path d="M5 12h14"/>""",
    "map" -> """<path d="m2 5 7-3 6 3 7-3v17l-7 3-6-3-7 3zM9 2v17M15 5v17"/>""",
    "list" -> """<path d="M8 6h13M8 12h13M8 18h13M3 6h.4M3 12h.4M3 18h.4"/>""",
    "both" -> """<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M12 4v16"/>""",
    "fit" -> """<path d="M3 9V3h6M15 3h6v6M21 15v6h-6M9 21H3v-6"/><circle cx="12" cy="12" r="3"/>""",
    "next" -> """<path d="M4 12h16m-7-7 7 7-7 7"/>""",
    "back" -> """<path d="M4 12h16M11 5l-7 7 7 7"/>""",
    "check" -> """<path d="M12 2 3 6v5c0 5 4 9 9 11 5-2 9-6 9-11V6zM8 12l3 3 5-6"/>""",
    "lock" -> """<rect x="4" y="10" width="16" height="12" rx="3"/><path d="M7 10V7a5 5 0 0 1 10 0v3m-5 5v2"/>""",
    "business" -> """<path d="M3 10 5 4h14l2 6M3 10c0 5 6 5 6 0 0 5 6 5 6 0 0 5 6 5 6 0M5 14v7h14v-7M10 21v-5h4v5"/>""",
    "organization" -> """<circle cx="9" cy="7" r="4"/><path d="M2 21v-2a7 6 0 0 1 14 0v2m0-17a4 4 0 0 1 0 7m2 3q4 1 4 7"/>""",
    "credit_union" -> """<path d="M2 9h20L12 3zM2 21h20M4 18h16M6 12v5M12 12v5M18 12v5"/>""",
    "chess_club" -> """<path d="M5 21h15M6 18h13l-1-9C17 4 12 2 9 2l1 3-3 1-4 7 3 2 6-4c-1 3-5 4-6 7ZM10 8h.2"/>""",
    "external" -> """<path d="M7 17 19 5M8 5h11v11"/>""",
  )

  private def icon(key: String): String =
    s"""<svg class="icon" aria-hidden="true" viewBox="0 0 24 24" fill="none"
       |stroke="currentColor" stroke-width="1.8" stroke-linecap="round"
       |stroke-linejoin="round">${symbols(key)}</svg>""".stripMargin

  /** The body parameter is trusted HTML assembled by the application. */
  def page(
      title: String, body: String, script: Boolean = false, sample: Boolean = false, guest: Boolean = false
  ): String =
    val action =
      if sample then s"""<a class="btn" href="/">${icon("back")} Exit sample</a>"""
      else s"""<a class="btn" href="/submit">${icon("plus")} Suggest a place</a>"""
    val js = if script then """<script defer src="/static/map.js"></script>""" else ""
    val brand = if guest then """<span class="brand">""" else """<a class="brand" href="/" aria-label="ROOTs home">"""
    val brandEnd = if guest then "</span>" else "</a>"
    val navigation = if guest then "" else
      s"""<nav aria-label="Main"><a class="about" href="/about">How it works</a>$action</nav>"""
    val privacy = if guest then "" else """<a href="/about">Review process &amp; privacy</a>"""
    s"""<!doctype html>
       |<html lang="en"><head><meta charset="utf-8">
       |<meta name="viewport" content="width=device-width,initial-scale=1">
       |<title>${esc(title)} · ROOTs</title><link rel="stylesheet" href="/static/roots.css">$js</head>
       |<body><a class="skip" href="#main">Skip to content</a>
       |<header><div class="bar wrap">
       |$brand
       |<svg width="39" height="42" viewBox="0 0 42 46" aria-hidden="true" fill="currentColor">
       |<path d="M21 28C1 29 2 11 2 11c14-1 19 6 19 17M23 24C21 6 38 3 40 3c1 18-10 21-17 21"/>
       |<circle cx="15" cy="6" r="5" fill="#df633a"/>
       |<path d="M22 23v20M22 29C18 38 9 34 5 42M22 29c4 9 13 5 17 13M16 35l-3 8m15-8 3 8"
       |stroke="currentColor" stroke-width="3" stroke-linecap="round" fill="none"/>
       |</svg>ROOTs$brandEnd
       |<span class="region">${icon("pin")} Greater Boston</span>
       |$navigation
       |</div></header>
       |<main id="main" class="wrap">$body</main>
       |<footer class="wrap"><span>ROOTs · Greater Boston</span>
       |$privacy<a href="/source">Source code</a></footer>
       |</body></html>""".stripMargin

  def login(token: String, failed: Boolean = false): String =
    val alert = if !failed then "" else
      """<p class="error" id="invite-error" role="alert">We couldn't sign you in. Check your code or ask your pilot coordinator for a new one.</p>"""
    val hint = if failed then """aria-invalid="true" aria-describedby="invite-error invite-help"""" else
      """aria-describedby="invite-help""""
    page(if failed then "Sign-in error" else "Sign in", s"""<section class="sheet pilot-login">
       |<span class="pilot-label">${icon("lock")} Private pilot</span>
       |<h1>Welcome to ROOTs</h1>
       |<p>Explore Asian-owned businesses and community resources in Greater Boston.</p>
       |$alert<form class="intake" method="post" action="/login">
       |<input type="hidden" name="token" value="${esc(token)}">
       |<label>Invitation code<input type="password" name="invite" required autocomplete="one-time-code"
       |autocapitalize="none" spellcheck="false" $hint></label>
       |<button class="btn">Sign in ${icon("next")}</button></form>
       |<p id="invite-help">Your code works once. We use a cookie to keep you signed in for up to 8 hours.
       |No account or email is needed. Sign out when you finish on a shared device.</p></section>""".stripMargin, guest = true)

  def alreadySignedIn(): String =
    page("Already signed in", s"""<section class="sheet pilot-login">
       |<span class="pilot-label">${icon("lock")} Private pilot</span>
       |<h1>You're signed in</h1><p>Return to the directory to explore or sign out.</p>
       |<a class="btn" href="/">Open directory ${icon("next")}</a></section>""".stripMargin, guest = true)

  private def select(
      name: String, label: String, choices: Iterable[(String, String)],
      current: String, first: String, required: Boolean = false
  ): String =
    val options = choices.iterator.map { case (key, text) =>
      val selected = if key == current then " selected" else ""
      s"""<option value="${esc(key)}"$selected>${esc(text)}</option>"""
    }.mkString
    val mandatory = if required then " required" else ""
    s"""<label>${esc(label)}<select name="${esc(name)}"$mandatory><option value="">${esc(first)}</option>$options</select></label>"""

  private val categories = Domain.categories.map(v => v -> v)
  private val towns = Domain.towns.sorted.map(v => v -> v)

  // Validate link protocols even for older databases written by another runtime.
  private def external(url: String, label: String): String =
    val safe = Try(URI.create(url)).toOption.exists { uri =>
      "https".equalsIgnoreCase(uri.getScheme) && uri.getHost != null && uri.getRawUserInfo == null
    }
    if safe then s"""<a href="${esc(url)}">${esc(label)} ${icon("external")}</a>""" else ""

  private def actions(place: Place): String =
    val website = external(place.website, "Website")
    val street =
      if place.address.isEmpty then ""
      else
        val query = encode(s"${place.address}, ${place.town}, Massachusetts")
        external(s"https://www.openstreetmap.org/search?query=$query", "Street map")
    val links = if website.isEmpty && street.isEmpty then external(place.sourceUrl, "Public source")
                else website + street
    val evidence = if place.resourceType == "business" then "Ownership evidence" else "Organization source"
    s"""<div class="actions">$links</div>
       |<details><summary>${icon("check")} $evidence</summary>
       |<p>${esc(place.basis.capitalize)} · checked ${esc(place.checkedOn)}</p>
       |${external(place.sourceUrl, "View public source")}</details>
       |<a class="correct" href="/correction?id=${encode(place.id)}">Request correction or removal</a>""".stripMargin

  private def card(place: Place, n: Int, sample: Boolean): String =
    val key = esc(place.id)
    val name = esc(place.name)
    val kind = place.resourceType
    val control =
      if place.latitude.isDefined && place.longitude.isDefined then
        s"""<button class="locate js-only" data-locate="$key" aria-label="Show $name on map">${icon("pin")} $n</button>"""
      else """<span class="list-only">List only</span>"""
    val links = if sample then """<span class="sample-label">Sample only</span>""" else actions(place)
    val location = place.visitMode match
      case Some(VisitMode.Delivery) => s"Delivers to ${place.town}"
      case Some(VisitMode.Mobile) => s"Serves ${place.town}"
      case Some(VisitMode.Online) => s"Available in ${place.town}"
      case _ => List(place.address, place.town).filter(_.nonEmpty).mkString(", ")
    val access = place.visitMode.fold("")(m => s"""<span class="visit-mode">${esc(m.label)}</span>""")
    val resource = if kind == "organization" && place.category == "Banking & credit unions" then
      "Financial institution"
    else if kind == "organization" then "Community organization"
    else Domain.resourceTypes(kind)
    s"""<article id="place-$key" tabindex="-1" aria-labelledby="name-$key">
       |<div class="card-head"><span class="symbol ${esc(kind)}">${icon(kind)}</span>
       |<div class="description"><small>${esc(resource)}</small>
       |<h3 id="name-$key">$name</h3></div>$control</div>
       |<p class="category">${esc(place.category)}$access</p><p class="address">${esc(location)}</p>$links</article>""".stripMargin

  private def mapPanel(rows: Vector[Place]): String =
    // Same equirectangular projection as the offline Boston illustration.
    val width = 1440
    val height = 1650
    val pins = for
      (place, i) <- rows.zipWithIndex
      lat <- place.latitude
      lon <- place.longitude
    yield
      val x = (lon + 71.50) * width / (71.50 - 70.85)
      val y = (42.70 - lat) * height / (42.70 - 42.15)
      val key = esc(place.id)
      s"""<a href="#place-$key" data-pin="$key" data-x="$x" data-y="$y"
         |aria-label="${i + 1}. ${esc(place.name)}, ${esc(place.town)}"><span>${i + 1}</span></a>""".stripMargin
    s"""<section class="map-pane js-only" id="map" aria-label="Map of results">
       |<div class="viewport" tabindex="0" aria-label="Greater Boston map. Use arrow keys to move and plus or minus to zoom.">
       |<div class="land" data-width="$width" data-height="$height"><img alt="" src="/static/boston.svg" width="$width" height="$height"></div>
       |<div class="pins">${pins.mkString}</div></div>
       |<div class="controls"><button id="fit" title="Fit results" aria-label="Fit results">${icon("fit")}</button>
       |<button id="zoom-in" aria-label="Zoom in">${icon("plus")}</button>
       |<button id="zoom-out" aria-label="Zoom out">${icon("minus")}</button></div>
       |<span class="key">${pins.size} of ${rows.size} mapped · Schematic</span>
       |<div class="popup" hidden><a id="pin-info"></a><button aria-label="Close map detail" type="button">×</button></div>
       |</section>""".stripMargin

  def render(
      rows: Vector[Place], filters: Map[String, String], sample: Boolean, memberToken: Option[String] = None
  ): String =
    def field(key: String) = filters.getOrElse(key, "")
    val target = if sample then "/sample" else "/"
    val filtered = List("q", "category", "town", "resource_type", "visit_mode").exists(key => field(key).nonEmpty)
    val banner =
      if sample then """<div class="demo">Sample view · All examples and pins are fictional.</div>""" else ""
    val pilot = memberToken.fold("") { csrf =>
      s"""<div class="pilot-strip"><span class="pilot-label">${icon("lock")} Private pilot</span>
         |<form method="post" action="/logout"><input type="hidden" name="token" value="${esc(csrf)}">
         |<button>Sign out</button></form></div>""".stripMargin
    }
    val results =
      if rows.nonEmpty then rows.zipWithIndex.map((place, i) => card(place, i + 1, sample)).mkString
      else if filtered then
        s"""<section class="empty"><h3>No matching places</h3>
           |<p>Try a different town or a broader search.</p><a href="$target">Clear all filters</a></section>""".stripMargin
      else
        s"""<section class="empty"><div class="illustration"><img alt="" width="280" height="157" src="/static/neighborhood.svg"></div>
           |<h3>Help build the directory</h3><p>Know a business, club, or organization we should include?</p>
           |<a href="/submit">Suggest a place ${icon("next")}</a>
           |<a class="sample-link" href="/sample">Explore the map with sample data</a></section>""".stripMargin
    val count = s"${rows.size} ${if sample then "sample " else ""}place${if rows.size == 1 then "" else "s"}"
    val reset = if filtered then s"""<a class="reset" href="$target">Clear filters</a>""" else ""
    val view = filters.get("view").filter(Set("list", "map", "both")).getOrElse("")
    val body = s"""$pilot$banner<section class="intro"><h1>Explore Greater Boston<span>.</span></h1>
       |<p>Discover Asian-owned businesses and local resources, from chess clubs to credit unions.</p></section>
       |<form class="search" role="search" action="$target" method="get">
       |<input type="hidden" name="view" value="$view">
       |<label class="query">Search<span>${icon("search")}<input name="q" type="search" maxlength="150" placeholder="Name, category, or town" value="${esc(field("q"))}"></span></label>
       |${select("category", "Category", categories, field("category"), "All categories")}
       |${select("town", "Town", towns, field("town"), "All towns")}
       |${select("resource_type", "Type", Domain.resourceTypes, field("resource_type"), "All types")}
       |${select("visit_mode", "How to visit", VisitMode.values.toVector.map(m => m.key -> m.label), field("visit_mode"), "All options")}
       |<button class="btn">Search ${icon("next")}</button></form>
       |<div class="toolbar"><h2>$count</h2>$reset
       |<div class="switch js-only" role="group" aria-label="Display results">
       |<button data-view="list">${icon("list")} List</button><button data-view="map">${icon("map")} Map</button>
       |<button data-view="both">${icon("both")} Both</button></div></div>
       |<div class="results"><section id="list" aria-label="Places">$results</section>${mapPanel(rows)}</div>""".stripMargin
    page("Discover Greater Boston", body, script = true, sample = sample)

  def about(): String =
    page("How it works", s"""<section class="sheet">
       |<a href="/">${icon("back")} Directory</a><h1>How listings work</h1>
       |<h2>Businesses</h2><p>We look for an explicit public statement from an owner or a credible source confirming current Asian ownership. Names, appearances, languages, and cuisines never establish ownership.</p>
       |<h2>Community resources</h2><p>We check credit unions, chess clubs, and community organizations against their official sources. These listings make no claim about ownership or ethnicity.</p>
       |<h2>Review and corrections</h2><p>For the private pilot, two reviewers check sources and permission. Businesses confirm a contact channel and choose whether to allow a map pin and export. Listings expire at the earlier 90-day review or consent deadline. Use the correction or removal link on a listing to send a private request.</p>
       |<h2>Map and privacy</h2><p>Only public addresses with reviewed coordinates receive pins. Delivery, online and mobile services show the town they serve. A visit label describes the primary way to use a place. Check its website for current hours and availability. The map is a schematic overview. Street map links open OpenStreetMap and share that public address when you click. No device location is collected.</p>
       |<p>This local preview stores suggestions and requests on the computer running ROOTs. Keep personal details out of forms.</p>
       |<a href="/sample">Try sample data ${icon("next")}</a></section>""".stripMargin)

  def intake(
      token: String, kind: String, listingId: String = "", error: String = "",
      values: Map[String, String] = Map.empty, listingName: String = ""
  ): String =
    require(kind == "submit" || kind == "correction")
    val title = if kind == "submit" then "Suggest a place" else "Correction or removal"
    def field(name: String) = esc(values.getOrElse(name, ""))
    val fields =
      if kind == "submit" then
        s"""${select("resource_type", "Type", Domain.resourceTypes, values.getOrElse("resource_type", "business"), "Choose type", true)}
           |<label>Place name<input name="name" required maxlength="300" value="${field("name")}"></label>
           |${select("category", "Category", categories, values.getOrElse("category", ""), "Choose category", true)}
           |${select("town", "Town", towns, values.getOrElse("town", ""), "Choose town", true)}
           |<label>Official HTTPS website<input aria-describedby="site-hint" name="website" type="url" maxlength="1000" placeholder="https://" value="${field("website")}"></label>
           |<small id="site-hint">Suggestions can omit a website. To verify a business for the private pilot, we need its official website.</small>
           |<label>Public address (optional)<input name="address" maxlength="300" value="${field("address")}"></label>""".stripMargin
      else
        val requests = Vector("correction" -> "Correction", "removal" -> "Removal")
        s"""<p>${esc(listingName)}</p><input type="hidden" name="id" value="${esc(listingId)}">
           |${select("kind", "Request type", requests, values.getOrElse("kind", "correction"), "Choose request", true)}
           |<label>What needs changing?<textarea name="note" maxlength="1000" required>${field("note")}</textarea></label>""".stripMargin
    val alert = if error.isEmpty then "" else s"""<p class="error" role="alert">${esc(error)}</p>"""
    page(title, s"""<section class="sheet"><a href="/">${icon("back")} Directory</a>
       |<h1>$title</h1><p>Only include public information. Leave out home addresses, personal details, and identity documents. A human reviews each request.</p>
       |$alert<form class="intake" method="post" action="/$kind">
       |<input type="hidden" name="token" value="${esc(token)}">$fields<button class="btn">Send for review ${icon("next")}</button></form></section>""".stripMargin)

  def received(): String =
    page("Received", """<section class="sheet"><h1>Request received</h1>
       |<p>We check requests for duplicates. A reviewer must approve any change to the directory.</p>
       |<a href="/">Return to the directory</a></section>""".stripMargin)
