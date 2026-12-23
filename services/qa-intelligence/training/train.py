import argparse
import hashlib
import io
import json
import sys
from pathlib import Path

import joblib
import numpy as np
import pandas as pd
import sklearn
from sklearn.base import clone
from sklearn.dummy import DummyClassifier
from sklearn.ensemble import RandomForestClassifier
from sklearn.feature_extraction import DictVectorizer
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score, precision_recall_fscore_support
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.pipeline import make_pipeline, make_union
from sklearn.preprocessing import FunctionTransformer, MaxAbsScaler

from app.classification import features
from training import dataset

MODEL = Path(__file__).resolve().parents[1] / "models/failure-classifier"
UNKNOWN = "UNKNOWN"
LABELS = list(dataset.LABELS)
MIN_RIGHT = 0.80
MIN_ANSWERED = 0.50


def pipeline(classifier, with_text=True):
    facts = make_pipeline(FunctionTransformer(features.facts), DictVectorizer(), MaxAbsScaler())
    text = make_pipeline(FunctionTransformer(features.texts), TfidfVectorizer(ngram_range=(1, 2)))
    return make_pipeline(make_union(facts, text) if with_text else facts, classifier)


def candidates() -> dict:
    found = {}
    for strength in (10, 1, 0.1):
        for with_text in (False, True):
            name = f"Logistic Regression, penalty {strength}, {'facts and text' if with_text else 'facts'}"
            found[name] = pipeline(LogisticRegression(alpha=strength, max_iter=5000, random_state=dataset.SEED), with_text)
    for leaf in (1, 3, 5):
        found[f"Random Forest, 300 trees, leaf {leaf}, facts and text"] = pipeline(
            RandomForestClassifier(300, min_samples_leaf=leaf, random_state=dataset.SEED, n_jobs=1))
    return found


def macro(truth, answers) -> float:
    return float(f1_score(truth, answers, labels=LABELS, average="macro", zero_division=0))


def choose_threshold(truth, best, scores) -> float:
    fallback = (0.0, 0.0)
    for threshold in np.round(np.arange(0.30, 0.91, 0.01), 2):
        answered = scores >= threshold
        if not answered.any():
            break
        right = float((best[answered] == truth[answered]).mean())
        if right >= MIN_RIGHT:
            return float(threshold)
        if answered.mean() >= MIN_ANSWERED and right > fallback[0]:
            fallback = (right, float(threshold))
    return fallback[1]


def measure(truth, answers) -> dict:
    truth, answers = np.asarray(truth), np.asarray(answers)
    p, r, f, n = precision_recall_fscore_support(truth, answers, labels=LABELS, average=None, zero_division=0)
    answered = answers != UNKNOWN
    table = pd.crosstab(pd.Categorical(truth, LABELS), pd.Categorical(answers, [*LABELS, UNKNOWN]), dropna=False)
    return {
        "rows": len(truth),
        "perCategory": {label: {"precision": round(p[i], 3), "recall": round(r[i], 3), "f1": round(f[i], 3), "rows": int(n[i])} for i, label in enumerate(LABELS)},
        "macroF1": round(macro(truth, answers), 3),
        "weightedF1": round(float(f1_score(truth, answers, labels=LABELS, average="weighted", zero_division=0)), 3),
        "unknownRate": round(float(1 - answered.mean()), 3),
        "rightWhenAnswered": round(float((answers[answered] == truth[answered]).mean()), 3) if answered.any() else None,
        "confusion": {label: {str(k): int(v) for k, v in table.loc[label].items()} for label in LABELS},
    }


def spread(truth, answers, families, rounds=2000) -> list[float]:
    random = np.random.default_rng(dataset.SEED)
    names = np.unique(families)
    places = {n: np.flatnonzero(families == n) for n in names}
    values = [macro(truth[i], answers[i]) for i in (np.concatenate([places[n] for n in random.choice(names, len(names))]) for _ in range(rounds))]
    return [round(float(v), 3) for v in np.percentile(values, [2.5, 97.5])]


def run() -> tuple[bytes, dict, dict]:
    frame = pd.DataFrame(dataset.load())
    frame["x"] = frame["failure"].map(features.extract)
    frame["error"] = frame["x"].map(lambda x: x["facts"]["error"])
    frame["family"] = frame["label"] + "/" + frame["family"]
    part = {s: frame[frame["split"] == s] for s in dataset.SPLITS}
    train, validation, test = (part[s] for s in dataset.SPLITS)
    xs = {s: list(part[s]["x"]) for s in dataset.SPLITS}
    y = {s: part[s]["label"].to_numpy() for s in dataset.SPLITS}

    fitted, tried = {}, {}
    for name, model in candidates().items():
        fitted[name] = model.fit(xs["train"], y["train"])
        tried[name] = round(macro(y["validation"], model.predict(xs["validation"])), 3)
    winner = max(tried, key=tried.get)
    model = fitted[winner]
    supported = sorted(train["error"].unique())

    def ask(rows: pd.DataFrame, threshold: float):
        chances = model.predict_proba(list(rows["x"]))
        best, scores = model.classes_[chances.argmax(1)], chances.max(1)
        known = rows["error"].isin(supported).to_numpy()
        return best, scores, np.where(known & (scores >= threshold), best, UNKNOWN)

    best, scores, _ = ask(validation, 0)
    threshold = choose_threshold(y["validation"], best, np.where(validation["error"].isin(supported), scores, 0))

    common = train.groupby("error")["label"].agg(lambda s: s.mode()[0])
    majority = DummyClassifier(strategy="most_frequent").fit(xs["train"], y["train"])

    def report(rows: pd.DataFrame) -> dict:
        truth, (raw, _, answers) = rows["label"].to_numpy(), ask(rows, threshold)
        return {
            "model": measure(truth, answers), "modelWithoutUnknown": measure(truth, raw),
            "baselineMajority": measure(truth, majority.predict(list(rows["x"]))),
            "baselineErrorType": measure(truth, rows["error"].map(common).fillna(UNKNOWN)),
        }

    _, _, answers = ask(test, threshold)
    synthetic = test["synthetic"].to_numpy()
    seen = pd.concat([train, validation])
    folds = []
    for inside, outside in StratifiedGroupKFold(5, shuffle=True, random_state=dataset.SEED).split(seen, seen["label"], seen["family"]):
        again = clone(model).fit(list(seen["x"].iloc[inside]), seen["label"].iloc[inside])
        folds.append(round(macro(seen["label"].iloc[outside], again.predict(list(seen["x"].iloc[outside]))), 3))

    digest = dataset.digest(dataset.FOLDER / "dataset.jsonl")
    version = f"failure-classifier-1.0.0-{digest[7:15]}"
    evaluation = {
        "modelVersion": version, "datasetVersion": dataset.VERSION, "datasetSha256": digest, "featureVersion": features.VERSION, "seed": dataset.SEED,
        "candidatesMacroF1OnValidation": tried, "selected": winner, "threshold": threshold,
        "validation": report(validation), "test": report(test),
        "testRealOnly": measure(test["label"][~synthetic], answers[~synthetic]), "testSyntheticOnly": measure(test["label"][synthetic], answers[synthetic]),
        "testMacroF1Range95": spread(test["label"].to_numpy(), answers, test["family"].to_numpy()),
        "foldsMacroF1WithoutUnknown": folds,
        "testFamilies": {name: f"{int((rows['label'] == a).sum())} of {len(rows)} right, {int((a == UNKNOWN).sum())} unknown"
                         for name, rows in test.groupby("family") for a in [answers[test.index.get_indexer(rows.index)]]},
    }
    buffer = io.BytesIO()
    joblib.dump(model, buffer)
    meta = {
        "modelVersion": version, "modelSha256": "sha256:" + hashlib.sha256(buffer.getvalue()).hexdigest(), "algorithm": winner, "categories": [str(c) for c in model.classes_],
        "threshold": threshold, "featureVersion": features.VERSION, "supportedErrors": supported, "datasetVersion": dataset.VERSION, "datasetSha256": digest, "seed": dataset.SEED,
        "scikitLearnVersion": sklearn.__version__, "trainedOnRows": len(train), "testMacroF1": evaluation["test"]["model"]["macroF1"],
        "note": "Scores are not calibrated probabilities. The evaluation uses faults injected into BuggyShop and says nothing about production accuracy.",
    }
    return buffer.getvalue(), meta, evaluation


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    check = parser.parse_args().check
    binary, meta, evaluation = run()
    if check:
        saved, again = joblib.load(MODEL / "model.joblib")[-1], joblib.load(io.BytesIO(binary))[-1]
        same_model = type(saved) is type(again) and (not hasattr(saved, "coef_") or np.allclose(saved.coef_, again.coef_, atol=1e-6))
        same = json.loads((MODEL / "evaluation.json").read_text()) == json.loads(json.dumps(evaluation))
        print(f"Evaluation is {'the same' if same else 'DIFFERENT'}. Model is {'the same' if same_model else 'DIFFERENT'}.")
        return 0 if same and same_model else 1
    MODEL.mkdir(parents=True, exist_ok=True)
    (MODEL / "model.joblib").write_bytes(binary)
    (MODEL / "model.json").write_text(json.dumps(meta, indent=2) + "\n")
    (MODEL / "evaluation.json").write_text(json.dumps(evaluation, indent=2) + "\n")
    print(json.dumps(evaluation, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main())
