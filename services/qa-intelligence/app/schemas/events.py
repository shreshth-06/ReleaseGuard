from datetime import UTC, datetime
from typing import Annotated, Any, Literal
from uuid import UUID, uuid4

from pydantic import BaseModel, ConfigDict, Field, PlainSerializer

PRODUCER = "qa-intelligence"


def _utc(value: datetime) -> str:
    return value.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


Timestamp = Annotated[datetime, PlainSerializer(_utc, when_used="json")]


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Envelope(Strict):
    eventId: UUID = Field(default_factory=uuid4)
    eventType: str = Field(pattern=r"^[A-Z]+(_[A-Z]+){2,}$")
    schemaVersion: Literal[1] = 1
    occurredAt: Timestamp = Field(default_factory=lambda: datetime.now(UTC))
    producer: Literal["core-service", "browser-worker", "qa-intelligence"]
    correlationId: UUID
    causationId: UUID | None
    workspaceId: UUID
    idempotencyKey: str = Field(min_length=1, max_length=200)
    payload: dict[str, Any]


class PingRequestedPayload(Strict):
    pingId: UUID
    message: str = Field(min_length=1, max_length=100)


class PingRequested(Envelope):
    eventType: Literal["DIAGNOSTIC_PING_REQUESTED"]
    producer: Literal["core-service"]
    payload: PingRequestedPayload


class PingCompletedPayload(Strict):
    pingId: UUID
    respondedBy: Literal["browser-worker", "qa-intelligence"]


class PingCompleted(Envelope):
    eventType: Literal["DIAGNOSTIC_PING_COMPLETED"] = "DIAGNOSTIC_PING_COMPLETED"
    producer: Literal["browser-worker", "qa-intelligence"] = PRODUCER
    payload: PingCompletedPayload


def reply_to(ping: PingRequested) -> PingCompleted:
    return PingCompleted(
        correlationId=ping.correlationId,
        causationId=ping.eventId,
        workspaceId=ping.workspaceId,
        idempotencyKey=f"{ping.payload.pingId}:{PRODUCER}",
        payload=PingCompletedPayload(pingId=ping.payload.pingId, respondedBy=PRODUCER),
    )


Category = Literal["APPLICATION_BUG", "TEST_SCRIPT_ERROR", "ENVIRONMENT_FAILURE", "NETWORK_FAILURE", "UNKNOWN"]
Outcome = Literal["PASSED", "FAILED", "ERROR", "SKIPPED", "TIMED_OUT", "CANCELLED"]
Count = Annotated[int, Field(ge=0)]


class Exact(Strict):
    model_config = ConfigDict(extra="forbid", strict=True)


class Failure(Exact):
    failedAction: str = Field(min_length=1, max_length=40)
    errorType: str = Field(min_length=1, max_length=120)
    errorMessageRedacted: str = Field(max_length=2000)
    timeout: bool
    networkFailure: bool
    httpStatusCounts: dict[Annotated[str, Field(pattern="^[1-5]xx$")], Count]
    consoleErrorCount: Count
    durationMs: Count
    locatorMatchCount: Count = None


class PastRun(Exact):
    outcome: Outcome
    browser: Literal["CHROMIUM"]
    environmentVersion: int = Field(ge=1)
    buildLabel: str = Field(None, min_length=1, max_length=120)


class ClassificationRequestedPayload(Exact):
    resultId: UUID
    runId: UUID
    attempt: int = Field(ge=1, le=3)
    failure: Failure
    history: list[PastRun] = Field(max_length=10)


class ClassificationRequested(Envelope):
    eventType: Literal["FAILURE_CLASSIFICATION_REQUESTED"]
    producer: Literal["core-service"]
    payload: ClassificationRequestedPayload


class FlakyRisk(Exact):
    status: Literal["INSUFFICIENT_HISTORY", "CALCULATED"]
    comparableRuns: int = Field(ge=0, le=10)
    riskScore: float = Field(None, ge=0, le=1)


class ClassificationCompletedPayload(Exact):
    classificationId: UUID
    resultId: UUID
    attempt: int = Field(ge=1, le=3)
    category: Category
    classificationSource: Literal["ML"] = "ML"
    modelVersion: str = Field(min_length=1, max_length=100)
    score: float = Field(ge=0, le=1)
    scoreType: Literal["MODEL_CONFIDENCE_NOT_CALIBRATED_PROBABILITY"] = "MODEL_CONFIDENCE_NOT_CALIBRATED_PROBABILITY"
    isLowConfidence: bool
    signals: list[Annotated[str, Field(min_length=1, max_length=100)]] = Field(max_length=30)
    featureSummary: dict[str, Any] = Field(max_length=30)
    createdAt: Timestamp
    flakyRisk: FlakyRisk


class ClassificationCompleted(Envelope):
    eventType: Literal["FAILURE_CLASSIFICATION_COMPLETED"] = "FAILURE_CLASSIFICATION_COMPLETED"
    producer: Literal["qa-intelligence"] = PRODUCER
    payload: ClassificationCompletedPayload
