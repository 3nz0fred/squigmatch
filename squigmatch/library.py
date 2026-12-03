"""Your own lists: "My IEMs/headphones" (what you own) and Favourites, plus the filter used to search them.

Saved in ~/.squigmatch/library.json. Each item snapshots the index entry and the chosen variant, so
quick-select works instantly, before the squig.link index has even loaded.
"""
from __future__ import annotations

import json
import os
from dataclasses import dataclass, field, asdict

OWNED, FAVOURITES = "owned", "favourites"
LISTS = (OWNED, FAVOURITES)


@dataclass
class LibraryItem:
    kind: str                       # "iem" | "headphone"
    model: str
    brand: str = ""
    short: str = ""
    reviewer: str = ""
    rig: str = ""
    base_url: str = ""              # squig database ("" for a local file)
    variant: str = ""               # variant name, e.g. "tips: E-type", "mode: rumble"
    file: str = ""                  # squig variant file stem
    path: str = ""                  # local measurement file
    variants: list = field(default_factory=list)  # all variants of the entry, for the variant dropdown
    curve: str = ""                 # a target curve ("standard" / "reviewer"), not a measured IEM; file is "<name> Target.txt"

    @property
    def key(self) -> str:
        if self.path:
            return f"file|{os.path.normcase(os.path.abspath(self.path))}"
        # The file identifies the variant; names can repeat ("switch: 0111" twice in one phonebook).
        return f"{self.base_url}|{self.model.lower()}|{(self.file or self.variant).lower()}"

    @property
    def is_local(self) -> bool:
        return bool(self.path)

    @property
    def is_curve(self) -> bool:
        return bool(self.curve)

    def display(self) -> str:
        if self.curve:
            return f"◎ {self.model}  —  {self.reviewer} target | {self.rig}"
        v = f" [{self.variant}]" if self.variant and self.variant.lower() != "default" else ""
        src = "local file" if self.path else f"{self.reviewer} | {self.rig}"
        return f"{self.model}{v}  —  {src}"

    def entry(self) -> dict:
        """Rebuild an index entry so the normal download path can load this item."""
        variants = self.variants or [{"name": self.variant or "Default", "file": self.file}]
        return {"model": self.model, "brand": self.brand, "short": self.short or self.model,
                "reviewer": self.reviewer, "rig": self.rig, "kind": self.kind, "base_url": self.base_url,
                "variants": variants, "label": self.display()}

    def variant_dict(self) -> dict:
        i = self._find_variant(self.variants)
        return self.variants[i] if i is not None else {"name": self.variant or "Default", "file": self.file}

    def variant_index(self, variants) -> int:
        """Position of this item's variant in a variant list (e.g. a fresher one from the index); 0 if gone."""
        return self._find_variant(variants) or 0

    def _find_variant(self, variants):
        for field_name, want in (("file", self.file), ("name", self.variant)):
            for i, v in enumerate(variants):
                if want and v.get(field_name) == want:
                    return i
        return None

    def search_text(self) -> str:
        return " ".join([self.brand, self.model, self.variant, self.reviewer, self.rig,
                         " ".join(v.get("name", "") for v in self.variants)]).lower()


def item_from_entry(entry: dict, variant: dict | None = None) -> LibraryItem:
    variant = variant or entry["variants"][0]
    return LibraryItem(kind=entry.get("kind", "iem"), model=entry["model"], brand=entry.get("brand", ""),
                       short=entry.get("short") or entry["model"], reviewer=entry.get("reviewer", ""),
                       rig=entry.get("rig", ""), base_url=entry.get("base_url", ""),
                       variant=variant.get("name", ""), file=variant.get("file", ""),
                       variants=list(entry.get("variants", [])))


def item_from_measurement(m, kind: str, entry: dict | None = None) -> LibraryItem:
    if m.source_path:
        return LibraryItem(kind=kind, model=m.model, short=m.short or m.model, reviewer="Local file",
                           rig=m.rig, variant="", path=m.source_path)
    item = LibraryItem(kind=kind, model=m.model, brand=m.brand, short=m.short or m.model, reviewer=m.reviewer,
                       rig=m.rig, base_url=m.base_url, variant=m.variant, file=m.file)
    if entry is not None:
        return item_from_entry(entry, entry["variants"][item.variant_index(entry["variants"])])
    return item


class Library:
    def __init__(self, path):
        self.path = path
        self.items: dict[str, dict[str, list[LibraryItem]]] = {}
        self.load()

    # ---- persistence
    def load(self):
        self.items = {}
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            return
        # A hand-edited or damaged file must never stop the app: keep every item that is still usable.
        allowed = set(LibraryItem.__dataclass_fields__) - {"kind"}
        kinds = data.get("items") if isinstance(data, dict) else None
        for kind, lists in (kinds.items() if isinstance(kinds, dict) else ()):
            for name in LISTS:
                raws = lists.get(name) if isinstance(lists, dict) else None
                for raw in raws if isinstance(raws, list) else ():
                    if not (isinstance(raw, dict) and raw.get("model") and isinstance(raw["model"], str)):
                        continue
                    fields = {k: v for k, v in raw.items() if k in allowed}
                    if not isinstance(fields.get("variants", []), list):
                        fields.pop("variants")
                    fields["variants"] = [v for v in fields.get("variants", []) if isinstance(v, dict)]
                    if all(isinstance(v, str) for k, v in fields.items() if k != "variants"):
                        self._list(kind, name).append(LibraryItem(kind=kind, **fields))

    def save(self):
        data = {"version": 1, "items": {
            kind: {name: [asdict(i) for i in lists.get(name, [])] for name in LISTS}
            for kind, lists in self.items.items()}}
        os.makedirs(os.path.dirname(os.path.abspath(self.path)), exist_ok=True)
        tmp = f"{self.path}.tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=1)
        os.replace(tmp, self.path)

    # ---- queries
    def _list(self, kind, name) -> list[LibraryItem]:
        return self.items.setdefault(kind, {}).setdefault(name, [])

    def get(self, kind: str, name: str) -> list[LibraryItem]:
        return list(self._list(kind, name))

    def contains(self, kind: str, name: str, item: LibraryItem) -> bool:
        return any(i.key == item.key for i in self._list(kind, name))

    # ---- edits (each saves immediately)
    def add(self, kind: str, name: str, item: LibraryItem) -> bool:
        if self.contains(kind, name, item):
            return False
        self._list(kind, name).append(item)
        self.save()
        return True

    def remove(self, kind: str, name: str, item: LibraryItem) -> bool:
        lst = self._list(kind, name)
        before = len(lst)
        lst[:] = [i for i in lst if i.key != item.key]
        if len(lst) != before:
            self.save()
            return True
        return False

    def toggle(self, kind: str, name: str, item: LibraryItem) -> bool:
        """Returns True if the item is in the list afterwards."""
        if self.remove(kind, name, item):
            return False
        self.add(kind, name, item)
        return True


# ------------------------------------------------------------------------------------------
# Filtering (used by the library window for both the full index and your own lists)
# ------------------------------------------------------------------------------------------

@dataclass
class Filter:
    text: str = ""          # every word must appear in brand / model / variants / reviewer
    brand: str = ""         # exact brand (case-insensitive), "" = any
    tips: str = ""          # must appear in a variant name (e.g. "spinfit", "foam", "e-type")
    nozzle: str = ""        # must appear in a variant name (e.g. "rumble", "red", "deep", "bass")
    rig: str = ""           # "" = any
    variants_only: bool = False

    def is_empty(self) -> bool:
        return not (self.text or self.brand or self.tips or self.nozzle or self.rig or self.variants_only)


def _variant_names(variants) -> list[str]:
    return [str(v.get("name", "")) for v in variants or []]


def match_entry(entry: dict, f: Filter) -> list[int] | None:
    """Indexes of the entry's variants that pass the filter, or None if the entry doesn't match at all."""
    variants = entry.get("variants") or []
    names = _variant_names(variants)
    if f.brand and entry.get("brand", "").casefold() != f.brand.casefold():
        return None
    if f.rig and entry.get("rig") != f.rig:
        return None
    if f.variants_only and len(variants) < 2:
        return None
    if f.text:
        blob = " ".join([entry.get("brand", ""), entry.get("model", ""), entry.get("reviewer", ""), *names]).lower()
        if not all(tok in blob for tok in f.text.lower().split()):
            return None
    keep = list(range(len(variants))) or [0]
    for needle in (f.tips, f.nozzle):
        if needle:
            n = needle.lower()
            keep = [i for i in keep if i < len(names) and n in names[i].lower()]
    return keep or None


def match_item(item: LibraryItem, f: Filter) -> bool:
    entry = item.entry()
    entry["variants"] = [item.variant_dict()]  # a saved item is one specific variant
    if f.variants_only and len(item.variants) < 2:
        return False
    g = Filter(f.text, f.brand, f.tips, f.nozzle, f.rig, False)
    return match_entry(entry, g) is not None


def brands(entries) -> list[str]:
    """Distinct brands, merging case variants ('MOONDROP' / 'Moondrop') under the most common spelling."""
    counts: dict[str, dict[str, int]] = {}
    for e in entries:
        b = (e.get("brand") if isinstance(e, dict) else e.brand) or ""
        if b:
            counts.setdefault(b.casefold(), {}).setdefault(b, 0)
            counts[b.casefold()][b] += 1
    return sorted((max(v, key=v.get) for v in counts.values()), key=str.casefold)
