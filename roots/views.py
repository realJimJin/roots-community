"""Server-rendered directory, map and intake. Only pass public fields to render()."""
from html import escape
from urllib.parse import urlencode

from .basemap import basemap, project, VIEW_WIDTH, VIEW_HEIGHT
from .core import CATEGORIES, RESOURCE_TYPES, TOWNS


def esc(value):
    return escape(str(value), quote=True)


_ICONS = {
    "search": '<circle cx="10.5" cy="10.5" r="7"/><path d="m16 16 5 5"/>',
    "pin": '<path d="M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0Z"/><circle cx="12" cy="10" r="2.6"/>',
    "plus": '<path d="M5 12h14M12 5v14"/>',
    "minus": '<path d="M5 12h14"/>',
    "map": '<path d="m2 5 7-3 6 3 7-3v17l-7 3-6-3-7 3zM9 2v17M15 5v17"/>',
    "list": '<path d="M8 6h13M8 12h13M8 18h13M3 6h.4M3 12h.4M3 18h.4"/>',
    "both": '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M12 4v16"/>',
    "fit": '<path d="M3 9V3h6M15 3h6v6M21 15v6h-6M9 21H3v-6"/><circle cx="12" cy="12" r="3"/>',
    "next": '<path d="M4 12h16m-7-7 7 7-7 7"/>',
    "back": '<path d="M4 12h16M11 5l-7 7 7 7"/>',
    "check": '<path d="M12 2 3 6v5c0 5 4 9 9 11 5-2 9-6 9-11V6zM8 12l3 3 5-6"/>',
    "business": '<path d="M3 10 5 4h14l2 6M3 10c0 5 6 5 6 0 0 5 6 5 6 0 0 5 6 5 6 0M5 14v7h14v-7M10 21v-5h4v5"/>',
    "organization": '<circle cx="9" cy="7" r="4"/><path d="M2 21v-2a7 6 0 0 1 14 0v2m0-17a4 4 0 0 1 0 7m2 3q4 1 4 7"/>',
    "credit_union": '<path d="M2 9h20L12 3zM2 21h20M4 18h16M6 12v5M12 12v5M18 12v5"/>',
    "chess_club": '<path d="M5 21h15M6 18h13l-1-9C17 4 12 2 9 2l1 3-3 1-4 7 3 2 6-4c-1 3-5 4-6 7ZM10 8h.2"/>',
    "external": '<path d="M7 17 19 5M8 5h11v11"/>',
}


def icon(key):
    return ('<svg class="icon" aria-hidden="true" viewBox="0 0 24 24" fill="none" '
            'stroke="currentColor" stroke-width="1.8" stroke-linecap="round" '
            'stroke-linejoin="round">' + _ICONS[key] + '</svg>')


def page(title, body, *, script=False, sample=False):
    header_action = (f'<a class="btn" href="/">{icon("back")} Exit sample</a>' if sample else
                     f'<a class="btn" href="/submit">{icon("plus")} Suggest a place</a>')
    js = '<script defer src="/static/map.js"></script>' if script else ''
    return f'''<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{esc(title)} · ROOTs</title><link rel="stylesheet" href="/static/roots.css">{js}</head>
<body><a class="skip" href="#main">Skip to content</a>
<header><div class="bar wrap">
<a class="brand" href="/" aria-label="ROOTs home">
<svg width="39" height="42" viewBox="0 0 42 46" aria-hidden="true" fill="currentColor">
<path d="M21 28C1 29 2 11 2 11c14-1 19 6 19 17M23 24C21 6 38 3 40 3c1 18-10 21-17 21"/>
<circle cx="15" cy="6" r="5" fill="#df633a"/>
<path d="M22 23v20M22 29C18 38 9 34 5 42M22 29c4 9 13 5 17 13M16 35l-3 8m15-8 3 8" stroke="currentColor" stroke-width="3" stroke-linecap="round" fill="none"/>
</svg>ROOTs</a>
<span class="region">{icon("pin")} Greater Boston</span>
<nav aria-label="Main"><a class="about" href="/about">How it works</a>
{header_action}</nav>
</div></header>
<main id="main" class="wrap">{body}</main>
<footer class="wrap"><span>ROOTs · Greater Boston</span><a href="/about">Review process &amp; privacy</a></footer>
</body></html>'''


def select(name, label, values, selected, first, required=False):
    entries = values.items() if isinstance(values, dict) else ((v, v) for v in values)
    options = [f'<option value="">{esc(first)}</option>']
    for key, text in entries:
        selected_attr = " selected" if key == selected else ""
        options.append(f'<option value="{esc(key)}"{selected_attr}>{esc(text)}</option>')
    return (f'<label>{esc(label)}<select name="{name}"{" required" if required else ""}>'
            + "".join(options) + '</select></label>')


def card(row, number, sample):
    key, kind = esc(row["id"]), row["resource_type"]
    name, town, category = (esc(row[k]) for k in ("name", "town", "category"))
    mapped = row["latitude"] is not None and row["longitude"] is not None
    if mapped:
        control = (f'<button class="locate js-only" data-locate="{key}" '
                   f'aria-label="Show {name} on map">{icon("pin")} {number}</button>')
    else:
        control = '<span class="list-only">List only</span>'
    if sample:
        body = '<span class="sample-label">Sample only</span>'
    else:
        links = []
        if row["website"]:
            links.append(f'<a href="{esc(row["website"])}">Website {icon("external")}</a>')
        if row["address"]:
            query = urlencode({"query": f'{row["address"]}, {row["town"]}, Massachusetts'})
            links.append(f'<a href="https://www.openstreetmap.org/search?{esc(query)}">Street map {icon("external")}</a>')
        if not links:
            links.append(f'<a href="{esc(row["source_url"])}">Public source {icon("external")}</a>')
        evidence = "Ownership evidence" if kind == "business" else "Organization source"
        body = f'''<div class="actions">{"".join(links)}</div>
        <details><summary>{icon("check")} {evidence}</summary>
        <p>{esc(row["basis"]).capitalize()} · checked {esc(row["checked_on"])}</p>
        <a href="{esc(row["source_url"])}">View public source {icon("external")}</a></details>
        <a class="correct" href="/correction?{esc(urlencode({"id":row["id"]}))}">Request correction or removal</a>'''
    address = f'{esc(row["address"])}, ' if row.get("address") else ''
    return f'''<article id="place-{key}" tabindex="-1" aria-labelledby="name-{key}">
      <div class="card-head"><span class="symbol {kind}">{icon(kind)}</span>
      <div class="description"><small>{esc(RESOURCE_TYPES[kind])}</small><h3 id="name-{key}">{name}</h3></div>{control}</div>
      <p class="category">{category}</p><p class="address">{address}{town}</p>{body}</article>'''


def map_panel(rows):
    pins = []
    for n, row in enumerate(rows, 1):
        if row["latitude"] is None or row["longitude"] is None:
            continue
        x, y = project(row["latitude"], row["longitude"])
        key = esc(row["id"])
        pins.append(f'''<a href="#place-{key}" data-pin="{key}" data-x="{x:.3f}" data-y="{y:.3f}"
            aria-label="{n}. {esc(row["name"])}, {esc(row["town"])}"><span>{n}</span></a>''')
    return f'''<section class="map-pane js-only" id="map" aria-label="Map of results">
      <div class="viewport" tabindex="0" aria-label="Greater Boston map. Use arrow keys to move and plus or minus to zoom.">
        <div class="land" data-width="{VIEW_WIDTH}" data-height="{VIEW_HEIGHT}">{basemap()}</div>
        <div class="pins">{"".join(pins)}</div>
      </div>
      <div class="controls"><button id="fit" title="Fit results" aria-label="Fit results">{icon("fit")}</button>
      <button id="zoom-in" aria-label="Zoom in">{icon("plus")}</button>
      <button id="zoom-out" aria-label="Zoom out">{icon("minus")}</button></div>
      <span class="key">{len(pins)} of {len(rows)} mapped · Schematic</span>
      <div class="popup" hidden><a id="pin-info"></a><button aria-label="Close map detail" type="button">×</button></div>
      </section>'''


def render(rows, q, category, town, resource_type="", *, sample=False, view=""):
    target = "/sample" if sample else "/"
    filtered = any((q, category, town, resource_type))
    banner = ('''<div class="demo">Sample view · All examples and pins are fictional.</div>''' if sample else "")
    controls = select("category", "Category", CATEGORIES, category, "All categories")
    controls += select("town", "Town", sorted(TOWNS), town, "All towns")
    controls += select("resource_type", "Type", RESOURCE_TYPES, resource_type, "All types")
    if rows:
        results = "".join(card(row, n, sample) for n, row in enumerate(rows, 1))
    elif filtered:
        results = f'''<section class="empty"><h3>No matching places</h3>
          <p>Try a different town or a broader search.</p><a href="{target}">Clear all filters</a></section>'''
    else:
        results = f'''<section class="empty"><div class="illustration"><img alt="" width="280" height="157" src="/static/neighborhood.svg"></div>
          <h3>Help build the directory</h3><p>Know a business, club, or organization we should include?</p>
          <a href="/submit">Suggest a place {icon("next")}</a>
          <a class="sample-link" href="/sample">Explore the map with sample data</a></section>'''
    count = f'{len(rows)} {"sample " if sample else ""}place{"s" if len(rows)!=1 else ""}'
    reset = f'<a class="reset" href="{target}">Clear filters</a>' if filtered else ""
    view = view if view in ("map", "list", "both") else ""
    return page("Discover Greater Boston", f'''
      {banner}<section class="intro"><h1>Explore Greater Boston<span>.</span></h1>
      <p>Discover Asian-owned businesses and local resources, from chess clubs to credit unions.</p></section>
      <form class="search" role="search" action="{target}" method="get">
        <input type="hidden" name="view" value="{view}">
        <label class="query">Search<span>{icon("search")}<input name="q" type="search" maxlength="150" placeholder="Name, category, or town" value="{esc(q)}"></span></label>
        {controls}<button class="btn">Search {icon("next")}</button>
      </form>
      <div class="toolbar"><h2>{count}</h2>{reset}
        <div class="switch js-only" role="group" aria-label="Display results">
          <button data-view="list">{icon("list")} List</button><button data-view="map">{icon("map")} Map</button>
          <button data-view="both">{icon("both")} Both</button>
        </div>
      </div>
      <div class="results"><section id="list" aria-label="Places">{results}</section>{map_panel(rows)}</div>
      ''', script=True, sample=sample)


def about_page():
    return page("How it works", f'''<section class="sheet">
      <a href="/">{icon("back")} Directory</a><h1>How listings work</h1>
      <h2>Businesses</h2><p>We look for an explicit public statement from an owner or a credible source confirming current Asian ownership. Names, appearances, languages, and cuisines never establish ownership.</p>
      <h2>Community resources</h2><p>We check credit unions, chess clubs, and community organizations against their official sources. These listings make no claim about ownership or ethnicity.</p>
      <h2>Review and corrections</h2><p>A reviewer checks the source, location, and permission to share each listing. Evidence expires after 90 days. Use the correction or removal link on a listing to send a private request.</p>
      <h2>Map and privacy</h2><p>Only public addresses with reviewed coordinates receive pins. The map is a schematic overview. Street map links open OpenStreetMap and share that public address when you click. No device location is collected.</p>
      <p>This local preview stores suggestions and requests on the computer running ROOTs. Keep personal details out of forms.</p>
      <a href="/sample">Try sample data {icon("next")}</a></section>''')


def intake_page(token, kind, listing_id="", error="", values=None, listing_name=""):
    values = values or {}
    title = "Suggest a place" if kind == "submit" else "Correction or removal"
    if kind == "submit":
        fields = select("resource_type", "Type", RESOURCE_TYPES, values.get("resource_type", "business"), "Choose type", True)
        fields += f'<label>Place name<input name="name" required maxlength="300" value="{esc(values.get("name",""))}"></label>'
        fields += select("category", "Category", CATEGORIES, values.get("category"), "Choose category", True)
        fields += select("town", "Town", sorted(TOWNS), values.get("town"), "Choose town", True)
        fields += f'''<label>Official HTTPS website (optional)<input name="website" type="url" maxlength="1000" placeholder="https://" value="{esc(values.get("website",""))}"></label>
        <label>Public address (optional)<input name="address" maxlength="300" value="{esc(values.get("address",""))}"></label>'''
    else:
        fields = f'<p>{esc(listing_name)}</p><input type="hidden" name="id" value="{esc(listing_id)}">'
        fields += select("kind", "Request type", {"correction":"Correction", "removal":"Removal"}, values.get("kind","correction"), "Choose request", True)
        fields += f'<label>What needs changing?<textarea name="note" maxlength="1000" required>{esc(values.get("note",""))}</textarea></label>'
    alert = f'<p class="error" role="alert">{esc(error)}</p>' if error else ''
    return page(title, f'''<section class="sheet"><a href="/">{icon("back")} Directory</a>
      <h1>{title}</h1><p>Only include public information. Leave out home addresses, personal details, and identity documents. A human reviews each request.</p>
      {alert}<form class="intake" method="post" action="/{kind}">
      <input type="hidden" name="token" value="{esc(token)}">{fields}<button class="btn">Send for review {icon("next")}</button></form></section>''')


def received():
    return page("Received", '''<section class="sheet"><h1>Request received</h1>
      <p>We check requests for duplicates. A reviewer must approve any change to the directory.</p>
      <a href="/">Return to the directory</a></section>''')
