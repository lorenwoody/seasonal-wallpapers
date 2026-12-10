"""Read the shared calendar and select a collection for a Chicago date."""

from datetime import date, timedelta
import json
import re


LEGACY_COLLECTIONS = ("fall", "halloween", "christmas", "winter", "spring", "summer")


def thanksgiving(year):
    first = date(year, 11, 1)
    return first + timedelta(days=(3 - first.weekday()) % 7 + 21)


def boundary(value, year):
    if value == "after-thanksgiving":
        return thanksgiving(year) + timedelta(days=1)
    if value == "thanksgiving":
        return thanksgiving(year)
    if not isinstance(value, str) or not re.fullmatch(r"[0-9]{2}-[0-9]{2}", value):
        raise ValueError("Use MM-DD, thanksgiving, or after-thanksgiving for rule dates")
    month, day = map(int, value.split("-"))
    date(2000, month, day)
    if (month, day) == (2, 29):
        return date(year, 3, 1) - timedelta(days=1)
    return date(year, month, day)


def load_config(path, validate_playlist):
    config = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(config, dict) or type(config.get("version")) is not int or config["version"] != 1:
        raise ValueError("Unsupported wallpaper manager configuration")
    collections = config.get("collections")
    rules = config.get("rules")
    if not isinstance(collections, dict) or not collections or not isinstance(rules, list):
        raise ValueError("The schedule needs collections and a list of date rules")
    for collection_id, collection in collections.items():
        if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,79}", collection_id) or not isinstance(collection, dict):
            raise ValueError("Invalid collection")
        if not isinstance(collection.get("name"), str) or not collection["name"].strip():
            raise ValueError(f"Collection {collection_id} needs a name")
        if "items" in collection:
            if not isinstance(collection["items"], list):
                raise ValueError(f"Collection {collection_id} needs an item list")
            if collection["items"]:
                validate_playlist(collection["items"], allow_examples=True)
        elif collection_id not in LEGACY_COLLECTIONS:
            raise ValueError(f"Collection {collection_id} needs an item list")

    def require_collection(collection_id):
        if not isinstance(collection_id, str) or collection_id not in collections:
            raise ValueError("Calendar rules and the fallback must reference existing collections")
        if collections[collection_id].get("items") == []:
            raise ValueError(f"Scheduled collection {collection_id} is empty")

    require_collection(config.get("fallback"))
    for rule in rules:
        if not isinstance(rule, dict):
            raise ValueError("Invalid calendar rule")
        require_collection(rule.get("collection"))
        boundary(rule.get("start"), 2000)
        boundary(rule.get("end"), 2000)
    return config


def collection_for(config, day):
    for rule in config["rules"]:
        start = boundary(rule["start"], day.year)
        end = boundary(rule["end"], day.year)
        matches = start <= day <= end if start <= end else day >= start or day <= end
        if matches:
            return rule["collection"]
    return config["fallback"]
