import json
from collections import Counter, defaultdict

from app.schemas.events import Failure
from training import dataset

ROWS = dataset.load()
REAL = [json.loads(line) for line in (dataset.FOLDER / "real.jsonl").read_text().splitlines()]
MANIFEST = json.loads((dataset.FOLDER / "manifest.json").read_text())


def test_building_it_again_gives_the_same_rows():
    assert dataset.build() == ROWS


def test_description_fits_the_files():
    assert MANIFEST["sha256"] == dataset.digest(dataset.FOLDER / "dataset.jsonl")
    assert MANIFEST["realSha256"] == dataset.digest(dataset.FOLDER / "real.jsonl")
    assert (MANIFEST["rows"], MANIFEST["real"], MANIFEST["synthetic"]) == (len(ROWS), len(REAL), len(ROWS) - len(REAL))


def test_size_and_labels():
    assert len(ROWS) >= 400 and len({r["id"] for r in ROWS}) == len(ROWS)
    counts = Counter(r["label"] for r in ROWS)
    assert set(counts) == set(dataset.LABELS) and min(counts.values()) >= 80
    assert min(Counter(r["label"] for r in REAL).values()) >= 80


def test_every_row_is_a_failure_core_could_send():
    for row in ROWS:
        Failure.model_validate(row["failure"])


def test_no_family_and_no_parent_is_in_two_parts():
    parts = defaultdict(set)
    for row in ROWS:
        parts[row["label"], row["family"]].add(row["split"])
    assert all(len(p) == 1 for p in parts.values())
    by_id = {r["id"]: r for r in ROWS}
    for row in ROWS:
        if row["synthetic"]:
            parent = by_id[row["parent"]]
            assert (parent["label"], parent["split"], parent["synthetic"]) == (row["label"], row["split"], False)


def test_shares_are_60_20_20_overall_and_near_that_for_every_label():
    overall = Counter(r["split"] for r in ROWS)
    assert all(abs(overall[part] / len(ROWS) - share) <= 0.02 for part, share in (("train", 0.6), ("validation", 0.2), ("test", 0.2)))
    for label in dataset.LABELS:
        mine = Counter(r["split"] for r in ROWS if r["label"] == label)
        total = sum(mine.values())
        assert 0.55 <= mine["train"] / total <= 0.67
        assert 0.14 <= mine["validation"] / total <= 0.25 and 0.14 <= mine["test"] / total <= 0.25


def test_the_final_test_has_nothing_seen_during_development():
    assert {r["collection"] for r in ROWS if r["split"] == "test"} == {2}
    developed_on = {(r["label"], r["family"]) for r in ROWS if r["collection"] == 1}
    assert not developed_on & {(r["label"], r["family"]) for r in ROWS if r["split"] == "test"}


def test_synthetic_rows_are_marked_and_changed():
    by_id = {r["id"]: r for r in ROWS}
    for row in ROWS:
        assert row["synthetic"] == (row["origin"] == "SYNTHETIC_VARIATION") == (row["parent"] is not None)
        if row["synthetic"]:
            parent = by_id[row["parent"]]["failure"]
            assert row["failure"] != parent
            assert (row["failure"]["errorType"], row["failure"]["failedAction"]) == (parent["errorType"], parent["failedAction"])


def test_no_account_value_is_in_it():
    text = (dataset.FOLDER / "dataset.jsonl").read_text()
    assert "qa.shopper" not in text and "QA_PASSWORD=" not in text
