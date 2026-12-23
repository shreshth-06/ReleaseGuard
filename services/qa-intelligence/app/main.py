import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, Response

from app.classification.model import Classifier, ModelError
from app.config.settings import load_settings
from app.consumer.kafka import KafkaLink


class _Context(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        record.correlationId = getattr(record, "correlationId", "")
        return True


def configure_logging() -> None:
    handler = logging.StreamHandler()
    handler.addFilter(_Context())
    handler.setFormatter(logging.Formatter(
        "%(asctime)s %(levelname)-5s [qa-intelligence] [%(correlationId)s] %(name)s : %(message)s"))
    logging.basicConfig(level=logging.INFO, handlers=[handler], force=True)


def open_model() -> Classifier | None:
    try:
        return Classifier.load()
    except ModelError as error:
        logging.getLogger("qa_intelligence.model").error("%s. No failure is classified until this is fixed", error)
        return None


def create_app(link: KafkaLink | None = None, load=open_model) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        configure_logging()
        app.state.model = load()
        app.state.kafka = link or KafkaLink(load_settings(), app.state.model)
        app.state.kafka.start()
        yield
        await app.state.kafka.stop()

    app = FastAPI(title="QA Intelligence", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)

    @app.get("/health/live")
    async def live() -> dict:
        return {"status": "UP"}

    @app.get("/health/ready")
    async def ready(response: Response) -> dict:
        kafka, model = await app.state.kafka.is_ready(), app.state.model is not None
        if not (kafka and model):
            response.status_code = 503
        return {"status": "UP" if kafka and model else "DOWN", "kafka": "UP" if kafka else "DOWN", "model": "LOADED" if model else "UNAVAILABLE"}

    @app.get("/internal/v1/model-info")
    async def model_info(response: Response) -> dict:
        if app.state.model is None:
            response.status_code = 503
            return {"status": "UNAVAILABLE"}
        return app.state.model.info

    return app


app = create_app()
