import hashlib
import io
import json
import warnings
from dataclasses import dataclass
from pathlib import Path

import joblib
import sklearn

from app.classification import features

FOLDER = Path(__file__).resolve().parents[2] / "models/failure-classifier"
UNKNOWN = "UNKNOWN"


class ModelError(Exception):
    pass


@dataclass(frozen=True)
class Answer:
    category: str
    score: float
    reason: str
    signals: list[str]


class Classifier:

    def __init__(self, model, info: dict):
        self._model = model
        self.info = info

    @classmethod
    def load(cls, folder: Path = FOLDER) -> "Classifier":
        try:
            info = json.loads((folder / "model.json").read_text())
            binary = (folder / "model.joblib").read_bytes()
        except (OSError, ValueError) as error:
            raise ModelError("The model or its description is missing or cannot be read") from error
        # Shreshth :: A joblib file can run code when it is opened, so its checksum is compared first.
        if "sha256:" + hashlib.sha256(binary).hexdigest() != info.get("modelSha256"):
            raise ModelError("The model is not the file that its description names")
        if info.get("featureVersion") != features.VERSION:
            raise ModelError("The model was trained with other features")
        if info.get("scikitLearnVersion") != sklearn.__version__:
            raise ModelError("The model was trained with another version of scikit-learn")
        try:
            with warnings.catch_warnings():
                warnings.simplefilter("error")
                model = joblib.load(io.BytesIO(binary))
            if [str(c) for c in model.classes_] != info["categories"] or not 0 < info["threshold"] < 1 or not info["modelVersion"]:
                raise ModelError("The model and its description do not fit together")
        except ModelError:
            raise
        except Exception as error:
            raise ModelError("The model cannot be opened") from error
        return cls(model, info)

    def classify(self, failure: dict) -> Answer:
        row = features.extract(failure)
        chances = self._model.predict_proba([row])[0]
        best = int(chances.argmax())
        score = round(float(chances[best]), 5)
        if row["facts"]["error"] not in self.info["supportedErrors"]:
            category, reason = UNKNOWN, "UNSUPPORTED_ERROR"
        elif score < self.info["threshold"]:
            category, reason = UNKNOWN, "SCORE_BELOW_THRESHOLD"
        else:
            category, reason = str(self._model.classes_[best]), "SCORE_REACHED_THRESHOLD"
        return Answer(category, score, reason, signals(failure))


def signals(failure: dict) -> list[str]:
    found = [f"Action: {failure['failedAction']}", f"Error: {failure['errorType']}"[:100]]
    if (matches := failure.get("locatorMatchCount")) is not None:
        found.append(f"Matching elements: {matches}")
    if failure["timeout"]:
        found.append("Time limit reached")
    if failure["networkFailure"]:
        found.append("A connection failed")
    found += [f"Answers with status {group}: {n}" for group, n in sorted(failure["httpStatusCounts"].items()) if n]
    found.append(f"Console errors: {failure['consoleErrorCount']}")
    return found
