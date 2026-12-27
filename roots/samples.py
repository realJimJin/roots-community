"""Opt-in UI exercise. Generic examples have no evidence, addresses or identities."""
from .core import RESOURCE_TYPES

# Approximate area points used to test the map. Never load these into the database.
_EXAMPLES = (
    ("Chess club", "chess_club", "Chess & recreation", "Cambridge", 42.377, -71.119),
    ("Community center", "organization", "Education", "Quincy", 42.251, -71.005),
    ("Credit union", "credit_union", "Banking & credit unions", "Boston", 42.354, -71.060),
    ("Grocery store", "business", "Groceries", "Somerville", 42.388, -71.095),
    ("Home design studio", "business", "Home & design", "Newton", 42.330, -71.205),
    ("Martial arts gym", "business", "Fitness", "Brookline", 42.332, -71.126),
    ("Restaurant", "business", "Food & drink", "Boston", 42.321, -71.060),
    ("Tutoring service", "business", "Education", "Boston", None, None),
)


def sample_rows(q="", category="", town="", resource_type=""):
    for index, (name, kind, field, city, lat, lon) in enumerate(_EXAMPLES):
        if (category and category != field) or (town and town != city):
            continue
        if resource_type and resource_type != kind:
            continue
        text = " ".join((name, field, city, RESOURCE_TYPES[kind])).casefold()
        if all(word in text for word in q.casefold().split()):
            yield dict(id=f"sample-{index}", name=name, resource_type=kind,
                       category=field, town=city, latitude=lat, longitude=lon)
