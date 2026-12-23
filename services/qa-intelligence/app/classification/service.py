from datetime import UTC, datetime
from uuid import UUID, uuid5

from app.classification.model import UNKNOWN, Classifier
from app.flaky import rule
from app.schemas.events import ClassificationCompleted, ClassificationCompletedPayload, ClassificationRequested, FlakyRisk

NAMESPACE = UUID("5f0c4a0e-6f0b-4f5e-9d0b-6b0f4f1c7a11")


def answer(event: ClassificationRequested, classifier: Classifier) -> ClassificationCompleted:
    request = event.payload.model_dump(mode="json", exclude_none=True)
    result = classifier.classify(request["failure"])
    flaky = rule.judge(request["history"])
    version = classifier.info["modelVersion"]
    risk = {"riskScore": flaky.risk} if flaky.enough else {}
    number = uuid5(NAMESPACE, f"{event.payload.resultId}:{event.payload.attempt}:{version}")
    return ClassificationCompleted(
        correlationId=event.correlationId,
        causationId=event.eventId,
        workspaceId=event.workspaceId,
        idempotencyKey=str(number),
        payload=ClassificationCompletedPayload(
            classificationId=number, resultId=event.payload.resultId, attempt=event.payload.attempt, category=result.category, modelVersion=version,
            score=result.score, isLowConfidence=result.category == UNKNOWN, signals=result.signals, createdAt=datetime.now(UTC),
            featureSummary={"featureVersion": classifier.info["featureVersion"], "threshold": classifier.info["threshold"], "reason": result.reason,
                            "comparablePasses": flaky.passes, "comparableFailures": flaky.failures},
            flakyRisk=FlakyRisk(status="CALCULATED" if flaky.enough else "INSUFFICIENT_HISTORY", comparableRuns=flaky.runs, **risk),
        ),
    )
