import json
import re
from pathlib import Path

import pytest
import yaml
from jsonschema import Draft202012Validator
from pydantic import ValidationError
from referencing import Registry, Resource

from app import topics
from app.schemas.events import Envelope, PingCompleted, PingRequested, reply_to

CONTRACTS = Path(__file__).resolve().parents[3] / "contracts"
FIXTURES = sorted((CONTRACTS / "fixtures").rglob("*.json"))
SCHEMAS = {p.relative_to(CONTRACTS).as_posix().removesuffix(".schema.json"): json.loads(p.read_text())
           for p in CONTRACTS.rglob("*.schema.json")}
REGISTRY = Registry().with_resources((s["$id"], Resource.from_contents(s)) for s in SCHEMAS.values())
TOPICS = json.loads((CONTRACTS / "events/topics.json").read_text())["topics"]


def valid(name: str, document) -> bool:
    return Draft202012Validator(SCHEMAS[name], registry=REGISTRY).is_valid(document)


@pytest.mark.parametrize("path", FIXTURES, ids=lambda p: "/".join(p.parts[-3:]))
def test_fixture(path):
    name = path.parents[1].relative_to(CONTRACTS / "fixtures").as_posix()
    assert valid(name, json.loads(path.read_text())) is (path.parent.name == "valid")


@pytest.mark.parametrize("path", sorted((CONTRACTS.parent / "apps/buggyshop/known-tests").glob("*.json")), ids=lambda p: p.stem)
def test_buggyshop_known_test_is_a_valid_executable_plan(path):
    assert valid("json-schema/executable-plan.v1", json.loads(path.read_text()))


@pytest.mark.parametrize("name", sorted(SCHEMAS))
def test_schema_is_well_formed_and_has_both_kinds_of_fixture(name):
    Draft202012Validator.check_schema(SCHEMAS[name])
    if name.endswith(("common.v1", "envelope.v1")):
        return
    for kind in ("valid", "invalid"):
        assert list((CONTRACTS / "fixtures" / name / kind).glob("*.json")), kind


def test_registry_follows_the_convention():
    names = [t["name"] for t in TOPICS]
    assert len(names) == len(set(names)) == 11
    for t in TOPICS:
        assert re.fullmatch(r"rg\.(execution|failure|worker|diagnostic)\.[a-z-]+\.[a-z-]+\.v[1-9]\d*", t["name"])
        assert t["dlq"] == topics.dlq_for(t["name"])
        assert t["eventType"] == topics.event_type_for(t["name"])
        assert t["schema"] == t["name"] + ".schema.json"
        assert SCHEMAS["events/" + t["name"]]["properties"]["eventType"]["const"] == t["eventType"]
    files = {n.removeprefix("events/") for n in SCHEMAS if n.startswith("events/rg.")}
    assert files == set(names)


def test_constants_match_the_registry():
    mine = {t["name"] for t in TOPICS if "qa-intelligence" in t["producers"] + t["consumers"]}
    assert set(topics.ALL) == mine


def test_pydantic_envelope_agrees_with_the_schema():
    for path in (CONTRACTS / "fixtures/events").rglob("valid/*.json"):
        Envelope.model_validate_json(path.read_text())
    for name in ("missing-correlation-id", "extra-top-level-field"):
        for path in (CONTRACTS / "fixtures/events").rglob(f"invalid/{name}.json"):
            with pytest.raises(ValidationError):
                Envelope.model_validate_json(path.read_text())


@pytest.mark.parametrize("model,topic", [(PingRequested, topics.DIAGNOSTIC_PING_REQUESTED),
                                         (PingCompleted, topics.DIAGNOSTIC_PING_COMPLETED)])
def test_pydantic_ping_models_agree_with_the_schema(model, topic):
    for path in (CONTRACTS / "fixtures/events" / topic).rglob("*.json"):
        if path.parent.name == "valid":
            model.model_validate_json(path.read_text())
        else:
            with pytest.raises(ValidationError):
                model.model_validate_json(path.read_text())


def test_produced_reply_conforms_and_keeps_the_correlation_id():
    source = CONTRACTS / "fixtures/events" / topics.DIAGNOSTIC_PING_REQUESTED / "valid/example.json"
    ping = PingRequested.model_validate_json(source.read_text())
    reply = json.loads(reply_to(ping).model_dump_json())
    assert valid("events/" + topics.DIAGNOSTIC_PING_COMPLETED, reply)
    assert reply["correlationId"] == str(ping.correlationId)
    assert reply["causationId"] == str(ping.eventId)


def test_openapi_inventory():
    spec = yaml.safe_load((CONTRACTS / "openapi/core-v1.yaml").read_text())
    operations = [o for p in spec["paths"].values() for m, o in p.items() if m != "parameters"]
    assert len(operations) == 92
    assert len({o["operationId"] for o in operations}) == 92
    assert all(o["x-status"] in ("IMPLEMENTED", "PLANNED") and o["x-roles"] for o in operations)
    assert [o["operationId"] for o in operations if o.get("security") == []] == ["postAuthLogin"]


def test_openapi_references_and_bodies():
    text = (CONTRACTS / "openapi/core-v1.yaml").read_text()
    spec = yaml.safe_load(text)
    for kind, name in set(re.findall(r"#/components/(\w+)/(\w+)", text)):
        assert name in spec["components"][kind], f"{kind}/{name} is missing"
    for path, item in spec["paths"].items():
        for method, operation in item.items():
            if method == "parameters" or operation["x-status"] != "IMPLEMENTED":
                continue
            for code, response in operation["responses"].items():
                if "$ref" in response:
                    response = spec["components"]["responses"][response["$ref"].rsplit("/", 1)[1]]
                assert code in ("204", "default") or "content" in response, f"{method} {path} has no body"
