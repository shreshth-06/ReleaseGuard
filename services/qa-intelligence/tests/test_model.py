import copy
import hashlib
import json
import shutil

import joblib
import pytest

from app.classification import features
from app.classification.model import FOLDER, UNKNOWN, Classifier, ModelError
from training import dataset, train

MODEL = Classifier.load()
EVALUATION = json.loads((FOLDER / "evaluation.json").read_text())
ROWS = dataset.load()


def failure(**changes):
    return {"failedAction": "ASSERT_TEXT", "errorType": "ASSERTION_MISMATCH", "timeout": False, "networkFailure": False, "httpStatusCounts": {"2xx": 8},
            "errorMessageRedacted": "Step A1: The page shows something else. Expected: Says “$90.00”. Actual: $81.00.", "consoleErrorCount": 0, "durationMs": 4210,
            "locatorMatchCount": 1} | changes


def test_features_are_repeatable_and_leave_their_input_alone():
    given = failure()
    before = copy.deepcopy(given)
    assert features.extract(given) == features.extract(given)
    assert given == before


def test_names_prices_and_numbers_of_the_application_do_not_reach_the_model():
    a = features.extract(failure())
    b = features.extract(failure(errorMessageRedacted="Step A1: The page shows something else. Expected: Says “$12.50”. Actual: $11.25."))
    assert a["text"] == b["text"]
    assert "90" not in json.dumps(a) and (a["facts"]["wanted"], a["facts"]["seen"]) == ("price", "price")


@pytest.mark.parametrize("error,kind", [("HTTP_500", "HTTP 500"), ("HTTP_502", "HTTP gateway"), ("HTTP_504", "HTTP gateway"), ("HTTP_403", "HTTP refused"),
                                        ("HTTP_404", "HTTP 404"), ("HTTP_418", "HTTP 4xx"), ("HTTP_507", "HTTP 5xx"), ("NOT_VISIBLE", "NOT_VISIBLE")])
def test_error_kinds(error, kind):
    assert features.error_kind(error) == kind


@pytest.mark.parametrize("message", ["", "x" * 2000, "Step A1: ", "Expected: . Actual: .", "Step S1: a Expected: “”. Actual: “.", "\x00 ´ 漢字", "Expected: Says “a”. Actual: b.\nnext."])
def test_any_message_is_accepted(message):
    answer = MODEL.classify(failure(errorMessageRedacted=message))
    assert 0 <= answer.score <= 1


def test_missing_optional_and_empty_fields():
    given = failure(httpStatusCounts={})
    del given["locatorMatchCount"]
    facts = features.extract(given)["facts"]
    assert facts["matches"] == "not counted" and facts["noAnswer"] == 1.0


def test_below_the_threshold_is_unknown_and_above_it_is_not():
    strict = Classifier(MODEL._model, MODEL.info | {"threshold": 0.99999})
    loose = Classifier(MODEL._model, MODEL.info | {"threshold": 0.00001})
    assert (strict.classify(failure()).category, strict.classify(failure()).reason) == (UNKNOWN, "SCORE_BELOW_THRESHOLD")
    assert loose.classify(failure()).category in dataset.LABELS
    exact = Classifier(MODEL._model, MODEL.info | {"threshold": MODEL.classify(failure()).score})
    assert exact.classify(failure()).reason == "SCORE_REACHED_THRESHOLD"


@pytest.mark.parametrize("error", ["WORKER_STOPPED", "SOMETHING_NEW", "HTTP_999"])
def test_an_error_never_seen_in_training_is_unknown_whatever_the_score(error):
    always = Classifier(MODEL._model, MODEL.info | {"threshold": 0.00001})
    answer = always.classify(failure(errorType=error))
    assert (answer.category, answer.reason) == (UNKNOWN, "UNSUPPORTED_ERROR")


def test_both_kinds_of_answer_happen_on_the_test_rows():
    answers = [MODEL.classify(r["failure"]) for r in ROWS if r["split"] == "test"]
    assert {a.category == UNKNOWN for a in answers} == {True, False}
    assert all((a.category == UNKNOWN) == (a.score < MODEL.info["threshold"] or a.reason == "UNSUPPORTED_ERROR") for a in answers)


def test_signals_fit_the_contract_and_hold_no_message():
    found = MODEL.classify(failure(errorType="E" * 120, timeout=True, networkFailure=True, httpStatusCounts={f"{i}xx": 3 for i in range(1, 6)})).signals
    assert len(found) <= 30 and all(1 <= len(s) <= 100 for s in found)
    assert "$81.00" not in " ".join(found)


@pytest.fixture
def folder(tmp_path):
    for name in ("model.json", "model.joblib"):
        shutil.copy(FOLDER / name, tmp_path / name)
    return tmp_path


def describe(folder, **changes):
    path = folder / "model.json"
    path.write_text(json.dumps(json.loads(path.read_text()) | changes))


class Trap:
    def __init__(self, path):
        self.path = path

    def __reduce__(self):
        return open, (str(self.path), "w")


def test_a_replaced_model_is_never_opened(folder, tmp_path):
    joblib.dump(Trap(tmp_path / "opened"), folder / "model.joblib")
    with pytest.raises(ModelError, match="not the file"):
        Classifier.load(folder)
    assert not (tmp_path / "opened").exists()


@pytest.mark.parametrize("change,message", [({"featureVersion": "features-0"}, "other features"), ({"scikitLearnVersion": "1.0"}, "another version"),
                                            ({"categories": ["A"]}, "fit together"), ({"threshold": 0}, "fit together")])
def test_a_model_that_does_not_fit_is_refused(folder, change, message):
    describe(folder, **change)
    with pytest.raises(ModelError, match=message):
        Classifier.load(folder)


def test_a_missing_or_unreadable_model_is_refused(folder):
    (folder / "model.joblib").write_bytes(b"no model")
    describe(folder, modelSha256="sha256:" + hashlib.sha256(b"no model").hexdigest())
    with pytest.raises(ModelError, match="cannot be opened"):
        Classifier.load(folder)
    (folder / "model.joblib").unlink()
    with pytest.raises(ModelError, match="missing"):
        Classifier.load(folder)


def test_evaluation_model_and_dataset_belong_together():
    digest = dataset.digest(dataset.FOLDER / "dataset.jsonl")
    assert EVALUATION["datasetSha256"] == MODEL.info["datasetSha256"] == digest
    assert EVALUATION["modelVersion"] == MODEL.info["modelVersion"] and digest[7:15] in MODEL.info["modelVersion"]
    assert EVALUATION["threshold"] == MODEL.info["threshold"] and EVALUATION["featureVersion"] == features.VERSION


def test_reported_numbers_are_what_the_saved_model_does():
    for part in ("validation", "test"):
        rows = [r for r in ROWS if r["split"] == part]
        assert train.measure([r["label"] for r in rows], [MODEL.classify(r["failure"]).category for r in rows]) == EVALUATION[part]["model"]


def test_winner_is_the_best_on_validation():
    tried = EVALUATION["candidatesMacroF1OnValidation"]
    assert EVALUATION["selected"] == max(tried, key=tried.get)


def test_model_beats_both_baselines_on_the_test_rows():
    test = EVALUATION["test"]
    assert test["model"]["macroF1"] > max(test["baselineMajority"]["macroF1"], test["baselineErrorType"]["macroF1"])


def test_the_page_tells_people_how_often_suggestions_were_right():
    page = (FOLDER.parents[3] / "frontend/releaseguard-ui/src/pages/Runs.tsx").read_text()
    assert "only about half of the suggestions were right" in page
    assert 0.4 <= EVALUATION["test"]["model"]["rightWhenAnswered"] <= 0.6, "Change the sentence on the result page"


def test_measure_counts_unknown_as_missed_but_not_as_wrong():
    m = train.measure(["APPLICATION_BUG", "APPLICATION_BUG", "NETWORK_FAILURE"], ["APPLICATION_BUG", UNKNOWN, "APPLICATION_BUG"])
    assert m["perCategory"]["APPLICATION_BUG"] == {"precision": 0.5, "recall": 0.5, "f1": 0.5, "rows": 2}
    assert (m["unknownRate"], m["rightWhenAnswered"], m["confusion"]["APPLICATION_BUG"][UNKNOWN]) == (0.333, 0.5, 1)


def test_threshold_rule():
    import numpy as np
    truth, scores = np.array(["a", "a", "b", "b"]), np.array([0.9, 0.8, 0.5, 0.4])
    assert train.choose_threshold(truth, np.array(["a", "a", "a", "a"]), scores) == 0.51
    assert train.choose_threshold(truth, np.array(["b", "a", "a", "a"]), scores) == 0.51
