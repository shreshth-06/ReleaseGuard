import asyncio
import copy
import json
from types import SimpleNamespace

import pytest
from aiokafka.errors import KafkaConnectionError
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app import topics
from app.classification.model import Classifier
from app.consumer.kafka import classification, handle
from app.main import create_app
from app.schemas.events import ClassificationCompletedPayload, ClassificationRequested
from tests.test_contracts import CONTRACTS, valid
from tests.test_service import FakeLink

MODEL = Classifier.load()
ROUTE = classification(MODEL)
REQUESTS = CONTRACTS / "fixtures/events" / topics.FAILURE_CLASSIFICATION_REQUESTED
EXAMPLE = json.loads((REQUESTS / "valid/example.json").read_text())


class Producer:
    def __init__(self, failures=0):
        self.failures, self.sent = failures, []

    async def send_and_wait(self, topic, key=None, value=None, headers=None):
        if self.failures and topic == topics.FAILURE_CLASSIFICATION_COMPLETED:
            self.failures -= 1
            raise KafkaConnectionError("down")
        self.sent.append((topic, key, value, dict(headers or [])))


def send(value, producer=None, route=ROUTE):
    producer = producer or Producer()
    value = value if isinstance(value, (bytes, type(None))) else json.dumps(value).encode()
    record = SimpleNamespace(topic=topics.FAILURE_CLASSIFICATION_REQUESTED, partition=1, offset=4, key=b"k", value=value)
    asyncio.run(handle(record, producer, route, delays=(0, 0, 0)))
    return producer.sent


def with_history(outcomes, **failure):
    event = copy.deepcopy(EXAMPLE)
    event["payload"]["history"] = [{"outcome": o, "browser": "CHROMIUM", "environmentVersion": 3, "buildLabel": "1.0.0+none"} for o in outcomes]
    event["payload"]["failure"] |= failure
    return event


def answer(event):
    [(topic, key, value, _)] = send(event)
    assert topic == topics.FAILURE_CLASSIFICATION_COMPLETED and key.decode() == event["payload"]["resultId"]
    document = json.loads(value)
    assert valid("events/" + topic, document)
    return document


@pytest.mark.parametrize("path", sorted((REQUESTS / "valid").glob("*.json")), ids=lambda p: p.stem)
def test_every_valid_request_gets_a_valid_answer_with_the_same_ids(path):
    event = json.loads(path.read_text())
    reply = answer(event)
    assert (reply["correlationId"], reply["causationId"], reply["workspaceId"]) == (event["correlationId"], event["eventId"], event["workspaceId"])
    payload = reply["payload"]
    assert (payload["resultId"], payload["attempt"], payload["modelVersion"]) == (event["payload"]["resultId"], event["payload"]["attempt"], MODEL.info["modelVersion"])
    assert reply["idempotencyKey"] == payload["classificationId"]
    assert payload["isLowConfidence"] == (payload["category"] == "UNKNOWN")


@pytest.mark.parametrize("path", sorted((REQUESTS / "invalid").glob("*.json")), ids=lambda p: p.stem)
def test_every_invalid_request_goes_to_the_dlq_unchanged(path):
    raw = path.read_bytes()
    [(topic, key, value, headers)] = send(raw)
    assert (topic, key, value) == ("rg.dlq.failure.classification.requested.v1", b"k", raw)
    assert headers["rg-error-code"] == b"CONTRACT_VIOLATION" and headers["rg-consumer-group"] == b"rg.qa-intelligence.classification"


CHANGES = [("attempt", 0), ("attempt", 4), ("attempt", "1"), ("resultId", "x"), ("history", None), ("more", 1), ("failure.timeout", "false"), ("failure.timeout", 1), ("failure.durationMs", -1),
           ("failure.durationMs", 1.5), ("failure.httpStatusCounts", {"200": 1}), ("failure.httpStatusCounts", {"2xx": -1}), ("failure.errorType", ""), ("failure.errorType", "x" * 121),
           ("failure.errorMessageRedacted", "x" * 2001), ("failure.locatorMatchCount", None), ("failure.password", "x"),
           ("history", [{"outcome": "GREEN", "browser": "CHROMIUM", "environmentVersion": 1}]), ("history", [{"outcome": "PASSED", "browser": "FIREFOX", "environmentVersion": 1}]),
           ("history", [{"outcome": "PASSED", "browser": "CHROMIUM", "environmentVersion": 0}])]


@pytest.mark.parametrize("field,value", CHANGES, ids=lambda v: str(v)[:30])
def test_python_and_the_schema_refuse_the_same_requests(field, value):
    event = copy.deepcopy(EXAMPLE)
    place, *rest = field.split(".")
    if rest:
        event["payload"][place][rest[0]] = value
    else:
        event["payload"][place] = value
    assert not valid("events/" + topics.FAILURE_CLASSIFICATION_REQUESTED, event)
    with pytest.raises(ValidationError):
        ClassificationRequested.model_validate_json(json.dumps(event))


def test_a_repeated_request_gets_the_same_number():
    first, again = answer(EXAMPLE), answer(EXAMPLE)
    assert first["payload"]["classificationId"] == again["payload"]["classificationId"] and first["eventId"] != again["eventId"]
    other = copy.deepcopy(EXAMPLE)
    other["payload"]["attempt"] = 2
    assert answer(other)["payload"]["classificationId"] != first["payload"]["classificationId"]


def test_flaky_status_is_separate_from_the_category():
    flaky = answer(with_history(["FAILED", "PASSED", "FAILED", "PASSED", "PASSED"]))["payload"]
    steady = answer(with_history(["FAILED"] * 5))["payload"]
    short = answer(with_history(["FAILED", "PASSED", "FAILED", "PASSED"]))["payload"]
    assert flaky["flakyRisk"]["status"] == "CALCULATED" and flaky["flakyRisk"]["riskScore"] > 0
    assert steady["flakyRisk"] == {"status": "CALCULATED", "comparableRuns": 5, "riskScore": 0}
    assert short["flakyRisk"] == {"status": "INSUFFICIENT_HISTORY", "comparableRuns": 4}
    assert (flaky["featureSummary"]["comparablePasses"], flaky["featureSummary"]["comparableFailures"]) == (3, 2)
    assert {(p["category"], p["score"], p["classificationSource"]) for p in (flaky, steady, short)} == {(flaky["category"], flaky["score"], "ML")}
    with pytest.raises(ValidationError):
        ClassificationCompletedPayload.model_validate(flaky | {"category": "FLAKY_TEST"})


def test_nothing_of_the_message_is_sent_back():
    value = send(with_history([], errorMessageRedacted="Step A1: MARKER-123. Expected: Says “MARKER-456”. Actual: MARKER-789."))[0][2]
    assert b"MARKER" not in value


def test_a_short_outage_is_retried_and_a_long_one_ends_in_the_dlq():
    assert [s[0] for s in send(EXAMPLE, Producer(failures=3))] == [topics.FAILURE_CLASSIFICATION_COMPLETED]
    [(topic, _, _, headers)] = send(EXAMPLE, Producer(failures=4))
    assert (topic, headers["rg-error-code"], headers["rg-correlation-id"].decode()) == ("rg.dlq.failure.classification.requested.v1", b"RETRIES_EXHAUSTED", EXAMPLE["correlationId"])


def test_an_error_inside_the_model_does_not_end_the_service():
    class Broken:
        info = MODEL.info

        def classify(self, failure):
            raise RuntimeError("broken")

    [(topic, _, _, headers)] = send(EXAMPLE, route=classification(Broken()))
    assert topic.startswith("rg.dlq.") and headers["rg-error-code"] == b"RETRIES_EXHAUSTED"


def test_model_info_and_readiness():
    with TestClient(create_app(FakeLink(True))) as client:
        info = client.get("/internal/v1/model-info")
        assert info.status_code == 200 and info.json()["modelVersion"] == MODEL.info["modelVersion"]
        assert "not calibrated" in info.json()["note"]
    with TestClient(create_app(FakeLink(True), load=lambda: None)) as client:
        assert client.get("/health/live").status_code == 200
        assert client.get("/health/ready").status_code == 503 and client.get("/health/ready").json()["model"] == "UNAVAILABLE"
        assert client.get("/internal/v1/model-info").status_code == 503
