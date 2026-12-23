import asyncio
from types import SimpleNamespace

import pytest
from aiokafka.errors import KafkaConnectionError
from fastapi.testclient import TestClient

from app import topics
from app.config.settings import load_settings
from app.consumer.kafka import PING, handle
from app.main import create_app
from tests.test_contracts import CONTRACTS


class FakeLink:
    def __init__(self, ready):
        self.ready = ready

    def start(self):
        pass

    async def stop(self):
        pass

    async def is_ready(self):
        return self.ready


class FakeProducer:
    def __init__(self, failures=0):
        self.failures = failures
        self.sent = []

    async def send_and_wait(self, topic, key=None, value=None, headers=None):
        if self.failures and topic == topics.DIAGNOSTIC_PING_COMPLETED:
            self.failures -= 1
            raise KafkaConnectionError("down")
        self.sent.append((topic, value, dict(headers or [])))


def record(value):
    return SimpleNamespace(topic=topics.DIAGNOSTIC_PING_REQUESTED, partition=0, offset=7, key=b"k", value=value)


def valid_ping():
    path = CONTRACTS / "fixtures/events" / topics.DIAGNOSTIC_PING_REQUESTED / "valid/example.json"
    return path.read_bytes()


@pytest.mark.parametrize("ready,status", [(True, 200), (False, 503)])
def test_readiness_follows_kafka_but_liveness_does_not(ready, status):
    with TestClient(create_app(FakeLink(ready))) as client:
        assert client.get("/health/live").status_code == 200
        response = client.get("/health/ready")
        assert response.status_code == status
        assert response.json()["model"] == "LOADED"


def test_missing_configuration_is_reported(monkeypatch):
    monkeypatch.delenv("KAFKA_BOOTSTRAP_SERVERS", raising=False)
    with pytest.raises(RuntimeError, match="KAFKA_BOOTSTRAP_SERVERS"):
        load_settings()


def test_valid_ping_is_answered():
    producer = FakeProducer()
    asyncio.run(handle(record(valid_ping()), producer, PING))
    assert [s[0] for s in producer.sent] == [topics.DIAGNOSTIC_PING_COMPLETED]


@pytest.mark.parametrize("value", [b"not json", b"{}", None])
def test_malformed_event_goes_to_the_dlq_unchanged(value):
    producer = FakeProducer()
    asyncio.run(handle(record(value), producer, PING))
    topic, body, headers = producer.sent[0]
    assert topic == "rg.dlq.diagnostic.ping.requested.v1"
    assert body == value
    assert headers["rg-error-code"] == b"CONTRACT_VIOLATION"


def test_transient_failure_is_retried_then_dead_lettered():
    recovered = FakeProducer(failures=2)
    asyncio.run(handle(record(valid_ping()), recovered, PING, delays=(0, 0, 0)))
    assert recovered.sent[0][0] == topics.DIAGNOSTIC_PING_COMPLETED
    exhausted = FakeProducer(failures=4)
    asyncio.run(handle(record(valid_ping()), exhausted, PING, delays=(0, 0, 0)))
    headers = exhausted.sent[0][2]
    assert headers["rg-error-code"] == b"RETRIES_EXHAUSTED"
    assert headers["rg-correlation-id"].decode() in valid_ping().decode()
    assert len(headers["rg-correlation-id"]) == 36
