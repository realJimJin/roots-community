"""Local trust boundary: approval is human, not automated identity inference."""
import sqlite3
from datetime import date, timedelta
from urllib.parse import urlsplit
from uuid import uuid4

CATEGORIES = ("Food & drink", "Groceries", "Fitness", "Healthcare", "Professional services", "Retail", "Education", "Banking & credit unions", "Chess & recreation", "Home & design", "Technology", "Other")
TOWNS = ("Boston", "Cambridge", "Somerville", "Quincy", "Brookline", "Malden", "Medford", "Newton", "Lexington", "Waltham", "Arlington", "Watertown", "Everett", "Revere", "Burlington", "Winchester", "Wellesley", "Concord", "Westford", "Andover", "Lowell")
BASIS = ("owner public self-identification", "explicit credible verification")
ORGANIZATION_BASIS = "official organization source"
RESOURCE_TYPES = {
    "business": "Business",
    "credit_union": "Credit union",
    "chess_club": "Chess club",
    "organization": "Community organization",
}
PUBLIC = ("id", "name", "category", "town", "website", "address", "basis", "source_url",
          "checked_on", "recheck_on", "resource_type", "latitude", "longitude")


def _upgrade_listings(db):
    """M04 entries are businesses. No old address is automatically mapped."""
    columns = {
        "resource_type": """TEXT NOT NULL DEFAULT 'business'
            CHECK(resource_type IN ('business','credit_union','chess_club','organization'))""",
        "latitude": "REAL",
        "longitude": "REAL",
        # The Python reference never grants a reviewed customer access mode.
        "visit_mode": "TEXT",
    }

    def existing_columns():
        return {row["name"] for row in db.execute("PRAGMA table_info(listings)")}

    if columns.keys() <= existing_columns():
        return
    with db:
        # Another process may have migrated the table while we waited.
        db.execute("BEGIN IMMEDIATE")
        existing = existing_columns()
        for column, definition in columns.items():
            if column not in existing:
                db.execute(f"ALTER TABLE listings ADD COLUMN {column} {definition}")


def connect(path):
    db = sqlite3.connect(path)
    if db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pilot_reviews'").fetchone():
        db.close()
        raise ValueError("Use authenticated Scala access for this pilot database")
    db.row_factory = sqlite3.Row
    db.execute("""CREATE TABLE IF NOT EXISTS listings(
      id TEXT PRIMARY KEY, name TEXT NOT NULL, category TEXT NOT NULL,
      town TEXT NOT NULL, website TEXT NOT NULL, address TEXT NOT NULL,
      status TEXT NOT NULL CHECK(status IN ('pending','approved','withdrawn')),
      basis TEXT, source_url TEXT, checked_on TEXT, recheck_on TEXT,
      reviewer_note TEXT)""")
    _upgrade_listings(db)
    db.execute("""CREATE TABLE IF NOT EXISTS corrections(
      id TEXT PRIMARY KEY, listing_id TEXT NOT NULL,
      kind TEXT NOT NULL CHECK(kind IN ('correction','removal')),
      note TEXT NOT NULL, received_on TEXT NOT NULL)""")
    return db

def clean(v, name, max_len=300, optional=False):
    if not isinstance(v, str) or len(v) > max_len or (not optional and not v.strip()):
        raise ValueError(f"Invalid {name}")
    return v.strip()

def url(v, name, optional=False):
    v = clean(v,name,1000,optional)
    if optional and not v: return v
    p = urlsplit(v)
    if p.scheme != "https" or not p.hostname or p.username or p.password or any(c.isspace() for c in v):
        raise ValueError(f"{name} must be an HTTPS URL without credentials")
    return v

class DuplicateSuggestion(ValueError):
    """Visible only to trusted operators. Browser responses avoid disclosing pending names."""


def submit(db, payload):
    name=clean(payload.get("name"),"name")
    resource_type = clean(payload.get("resource_type", "business"), "resource type")
    if resource_type not in RESOURCE_TYPES:
        raise ValueError("Unsupported resource type")
    category=payload.get("category")
    town=payload.get("town")
    if category not in CATEGORIES or town not in TOWNS:
        raise ValueError("Unsupported category or town")
    website=url(payload.get("website",""),"website",True)
    address=clean(payload.get("address",""),"public location address",optional=True)
    # Intake cannot supply map pins, status, or attestations.
    id=str(uuid4())
    with db:
        inserted = db.execute("""
            INSERT INTO listings(id, name, category, town, website, address, resource_type, status)
            SELECT ?, ?, ?, ?, ?, ?, ?, 'pending'
            WHERE NOT EXISTS (
                SELECT 1 FROM listings WHERE lower(name)=lower(?) AND town=? AND status!='withdrawn'
            )""", (id, name, category, town, website, address, resource_type, name, town))
        if inserted.rowcount != 1:
            raise DuplicateSuggestion("Possible duplicate. Review existing record.")
    return id


def _review_coordinates(evidence, address):
    latitude = evidence.get("latitude")
    longitude = evidence.get("longitude")
    if latitude is None and longitude is None:
        return None, None
    if not address.strip() or evidence.get("coordinates_verified") is not True:
        raise ValueError("Mapping requires a public address and verified coordinates")
    # Regional guard against typos and reversed axes. Reviewers check the exact address.
    if (type(latitude) not in (float, int) or type(longitude) not in (float, int)
            or not 42.15 <= latitude <= 42.70 or not -71.50 <= longitude <= -70.85):
        raise ValueError("Supply both latitude and longitude as numbers in Greater Boston")
    return float(latitude), float(longitude)


def review(db, id, evidence, today=None):
    today = today or date.today()
    listing = db.execute("SELECT resource_type, address FROM listings WHERE id=? AND status='pending'",
                         (id,)).fetchone()
    if listing is None:
        raise ValueError("Not a pending listing")
    if listing["resource_type"] == "business":
        if evidence.get("basis") not in BASIS:
            raise ValueError("Explicit ownership evidence required")
        attestation = "ownership_explicit"
    else:
        if evidence.get("basis") != ORGANIZATION_BASIS:
            raise ValueError("Official organization source required")
        attestation = "type_confirmed"
    source = url(evidence.get("source_url"), "source_url")
    checked = date.fromisoformat(clean(evidence.get("checked_on"), "checked_on", 10))
    if not today - timedelta(days=90) <= checked <= today:
        raise ValueError("Evidence must be recent and not future dated")
    for key in (attestation, "location_current", "publication_permitted", "address_public", "reviewed_by_human"):
        if evidence.get(key) is not True:
            raise ValueError(f"Required reviewer attestation: {key}")
    latitude, longitude = _review_coordinates(evidence, listing["address"])
    note = clean(evidence.get("reviewer_note"), "reviewer note", 2000)
    with db:
        updated = db.execute("""
            UPDATE listings SET status='approved', basis=?, source_url=?, checked_on=?, recheck_on=?,
                reviewer_note=?, latitude=?, longitude=?, visit_mode=NULL
            WHERE id=? AND status='pending' AND resource_type=? AND address=?
              AND NOT EXISTS (
                  SELECT 1 FROM corrections
                  WHERE listing_id=listings.id AND kind='removal'
              )
        """, (evidence["basis"], source, checked.isoformat(), (checked + timedelta(days=90)).isoformat(),
              note, latitude, longitude, id, listing["resource_type"], listing["address"]))
        if updated.rowcount != 1:
            if db.execute("SELECT 1 FROM corrections WHERE listing_id=? AND kind='removal'", (id,)).fetchone():
                raise ValueError("Resolve the outstanding removal request before approval")
            raise ValueError("Pending listing changed during review")

def withdraw(db,id):
    with db:
        cur=db.execute("""UPDATE listings SET status='withdrawn', reviewer_note=NULL, basis=NULL,
            source_url=NULL, checked_on=NULL, recheck_on=NULL, name='Removed', website='', address='',
            latitude=NULL, longitude=NULL, visit_mode=NULL WHERE id=? AND status!='withdrawn'""", (id,))
        if cur.rowcount!=1: raise ValueError("No active listing")

def discover(db, q="", category="", town="", today=None, resource_type=""):
    today=(today or date.today()).isoformat()
    if category and category not in CATEGORIES: return []
    if town and town not in TOWNS: return []
    if resource_type and resource_type not in RESOURCE_TYPES: return []
    rows=db.execute("SELECT "+",".join(PUBLIC)+" FROM listings WHERE status='approved' AND checked_on<=? AND recheck_on>=? ORDER BY name COLLATE NOCASE",(today,today))
    words=q.casefold().split()
    matches = []
    for row in rows:
        if category and row["category"] != category:
            continue
        if town and row["town"] != town:
            continue
        if resource_type and row["resource_type"] != resource_type:
            continue
        text = " ".join((row["name"], row["category"], row["town"], row["address"],
                         RESOURCE_TYPES[row["resource_type"]])).casefold()
        if all(word in text for word in words):
            matches.append(dict(row))
    return matches


def request_correction(db, listing_id, kind, note, today=None):
    """A request is not proof; only an operator may withdraw or approve."""
    day = (today or date.today()).isoformat()
    if kind not in ("correction", "removal"):
        raise ValueError("Choose correction or removal")
    note = clean(note, "description", 1000)
    request_id = str(uuid4())
    with db:
        # A single write statement checks visibility and capacity against the same
        # snapshot as the insertion, including after waiting for another writer.
        # Routine corrections must never crowd out a request for removal.
        saved = db.execute("""
            INSERT INTO corrections (id, listing_id, kind, note, received_on)
            SELECT :request_id, id, :kind, :note, :day FROM listings
            WHERE id=:listing_id AND status='approved' AND checked_on<=:day AND recheck_on>=:day
              AND (:kind='removal' OR (SELECT count(*) FROM corrections WHERE kind='correction') < 100)
        """, dict(request_id=request_id, listing_id=listing_id, kind=kind, note=note, day=day))
        if saved.rowcount != 1:
            if kind == "correction" and db.execute("""
                SELECT 1 FROM listings WHERE id=? AND status='approved' AND checked_on<=? AND recheck_on>=?
            """, (listing_id, day, day)).fetchone():
                raise ValueError("Correction queue is full. Contact the pilot coordinator.")
            raise ValueError("Listing is no longer available")
    return request_id

def resolve_correction(db, id):
    """Delete resolved intake after the operator has acted; no automatic listing edit."""
    with db:
        if db.execute("DELETE FROM corrections WHERE id=?", (id,)).rowcount != 1:
            raise ValueError("Unknown correction request")
