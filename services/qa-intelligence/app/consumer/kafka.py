import asyncio
import json
import logging
import re
from collections.abc import Callable
from dataclasses import dataclass

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, TopicPartition
from aiokafka.errors import KafkaError
from pydantic import ValidationError

from app import topics
from app.classification.model import Classifier
from app.classification.service import answer
from app.config.settings import Settings
from app.schemas.events import ClassificationRequested, Envelope, PingRequested, reply_to

log = logging.getLogger("qa_intelligence.kafka")
RETRY_DELAYS = (1, 5, 25)
CORRELATION_ID = re.compile(rb'"correlationId"\s*:\s*"([0-9a-fA-F-]{36})"')


@dataclass(frozen=True)
class Route:
    topic: str
    group: str
    event: type[Envelope]
    reply_topic: str
    reply: Callable[[Envelope], Envelope]
    key: Callable[[Envelope], str]


PING = Route(topics.DIAGNOSTIC_PING_REQUESTED, "rg.qa-intelligence.diagnostics", PingRequested, topics.DIAGNOSTIC_PING_COMPLETED, reply_to,
             lambda event: str(event.payload.pingId))


def classification(classifier: Classifier) -> Route:
    return Route(topics.FAILURE_CLASSIFICATION_REQUESTED, "rg.qa-intelligence.classification", ClassificationRequested,
                 topics.FAILURE_CLASSIFICATION_COMPLETED, lambda event: answer(event, classifier), lambda event: str(event.payload.resultId))


class KafkaLink:

    def __init__(self, settings: Settings, classifier: Classifier | None):
        self._settings = settings
        self._routes = ([classification(classifier)] if classifier else []) + ([PING] if settings.diagnostics_enabled else [])
        self._producer: AIOKafkaProducer | None = None
        self._reading = 0
        self._task: asyncio.Task | None = None

    def start(self) -> None:
        self._task = asyncio.create_task(self._run())

    async def stop(self) -> None:
        if self._task:
            self._task.cancel()
            await asyncio.gather(self._task, return_exceptions=True)

    async def is_ready(self) -> bool:
        if self._producer is None or self._reading < len(self._routes):
            return False
        try:
            return bool(await asyncio.wait_for(self._producer.client.force_metadata_update(), 2.5))
        except (KafkaError, TimeoutError, OSError):
            return False

    async def _run(self) -> None:
        while True:
            try:
                await self._session()
            except* (KafkaError, OSError) as lost:
                log.warning("Kafka connection lost (%s); retrying", type(lost.exceptions[0]).__name__)
            await asyncio.sleep(2)

    async def _session(self) -> None:
        producer = AIOKafkaProducer(bootstrap_servers=self._settings.kafka_bootstrap_servers, acks="all", enable_idempotence=True)
        try:
            await producer.start()
            self._producer = producer
            async with asyncio.TaskGroup() as readers:
                for route in self._routes:
                    readers.create_task(self._read(route, producer))
                if not self._routes:
                    readers.create_task(asyncio.Event().wait())
        finally:
            self._producer = None
            await asyncio.gather(producer.stop(), return_exceptions=True)

    async def _read(self, route: Route, producer: AIOKafkaProducer) -> None:
        consumer = AIOKafkaConsumer(route.topic, bootstrap_servers=self._settings.kafka_bootstrap_servers, group_id=route.group,
                                    enable_auto_commit=False, auto_offset_reset="earliest")
        counted = False
        try:
            await consumer.start()
            self._reading += 1
            counted = True
            async for record in consumer:
                await handle(record, producer, route)
                # Shreshth :: Commit only now. After a crash the request is read again and gets the same answer ID.
                await consumer.commit({TopicPartition(record.topic, record.partition): record.offset + 1})
        finally:
            self._reading -= counted
            await asyncio.gather(consumer.stop(), return_exceptions=True)


def written(event: Envelope) -> bytes:
    document = event.model_dump(mode="json")
    document["payload"] = event.payload.model_dump(mode="json", exclude_none=True)
    return json.dumps(document, ensure_ascii=False).encode()


async def handle(record, producer, route: Route, delays=RETRY_DELAYS) -> None:
    try:
        event = route.event.model_validate_json(record.value or b"")
    except ValidationError:
        await dead_letter(record, producer, route.group, "CONTRACT_VIOLATION")
        return
    context = {"correlationId": str(event.correlationId)}
    for delay in (*delays, None):
        try:
            await producer.send_and_wait(route.reply_topic, key=route.key(event).encode(), value=written(route.reply(event)))
            log.info("%s answered", route.key(event), extra=context)
            return
        except Exception as error:
            log.warning("No answer to %s yet: %s", route.key(event), type(error).__name__, extra=context)
            if delay is None:
                await dead_letter(record, producer, route.group, "RETRIES_EXHAUSTED")
                return
            await asyncio.sleep(delay)


async def dead_letter(record, producer, group: str, code: str) -> None:
    correlation = CORRELATION_ID.search(record.value or b"")
    log.error("Event sent to the DLQ: %s", code, extra={"correlationId": correlation.group(1).decode() if correlation else ""})
    await producer.send_and_wait(
        topics.dlq_for(record.topic),
        key=record.key,
        value=record.value,
        headers=[
            ("rg-source-topic", record.topic.encode()),
            ("rg-source-partition", str(record.partition).encode()),
            ("rg-source-offset", str(record.offset).encode()),
            ("rg-consumer-group", group.encode()),
            ("rg-error-code", code.encode()),
            ("rg-correlation-id", correlation.group(1) if correlation else b""),
        ],
    )
