FAILURE_CLASSIFICATION_REQUESTED = "rg.failure.classification.requested.v1"
FAILURE_CLASSIFICATION_COMPLETED = "rg.failure.classification.completed.v1"
DIAGNOSTIC_PING_REQUESTED = "rg.diagnostic.ping.requested.v1"
DIAGNOSTIC_PING_COMPLETED = "rg.diagnostic.ping.completed.v1"

ALL = (
    FAILURE_CLASSIFICATION_REQUESTED,
    FAILURE_CLASSIFICATION_COMPLETED,
    DIAGNOSTIC_PING_REQUESTED,
    DIAGNOSTIC_PING_COMPLETED,
)


def dlq_for(topic: str) -> str:
    if not topic.startswith("rg.") or topic.startswith("rg.dlq."):
        raise ValueError(f"Not a ReleaseGuard source topic: {topic}")
    return "rg.dlq." + topic.removeprefix("rg.")


def event_type_for(topic: str) -> str:
    return "_".join(topic.split(".")[1:4]).replace("-", "_").upper()
