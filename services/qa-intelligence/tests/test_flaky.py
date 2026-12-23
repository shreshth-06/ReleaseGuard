import pytest

from app.flaky import rule


def history(outcomes: str, **changes):
    names = {"P": "PASSED", "F": "FAILED", "T": "TIMED_OUT", "E": "ERROR", "C": "CANCELLED", "S": "SKIPPED"}
    return [{"outcome": names[o], "browser": "CHROMIUM", "environmentVersion": 1, "buildLabel": "1.0"} | changes for o in outcomes]


@pytest.mark.parametrize("outcomes,runs,enough,flaky", [
    ("", 0, False, False),
    ("F", 1, False, False),
    ("FPFP", 4, False, False),
    ("FPFPF", 5, True, True),
    ("FFFFF", 5, True, False),
    ("PPPPP", 5, True, False),
    ("FPPPPPPPPP", 10, True, True),
    ("FFFFFFFFFP", 10, True, True),
    ("FFFFFFFFFFP", 10, True, False),
    ("TPPPP", 5, True, True),
    ("FPECS", 2, False, False),
    ("FPPPE", 4, False, False),
    ("EFPPPP", 5, True, True),
])
def test_boundaries(outcomes, runs, enough, flaky):
    verdict = rule.judge(history(outcomes))
    assert (verdict.runs, verdict.enough, verdict.flaky) == (runs, enough, flaky)
    assert verdict.passes + verdict.failures == runs
    assert (verdict.risk is None) == (not enough)
    assert ((verdict.risk or 0) > 0) == flaky


@pytest.mark.parametrize("change", [{"buildLabel": "2.0"}, {"environmentVersion": 2}, {"browser": "FIREFOX"}, {"buildLabel": None}])
def test_runs_under_other_conditions_do_not_count(change):
    verdict = rule.judge(history("FFF") + history("PPPPP", **change))
    assert (verdict.runs, verdict.flaky) == (3, False)


def test_without_a_build_label_nothing_is_comparable():
    unlabelled = [{k: v for k, v in run.items() if k != "buildLabel"} for run in history("FPFPFP")]
    assert rule.judge(unlabelled).runs == 0


def test_risk_grows_with_balance_and_changes():
    risk = lambda outcomes: rule.judge(history(outcomes)).risk
    assert risk("FFFFF") == 0 and risk("FPFPFPFPFP") == 1
    assert risk("FPPPPPPPPP") < risk("FFFPPPPPPP") < risk("FPFPFPPPPP")
