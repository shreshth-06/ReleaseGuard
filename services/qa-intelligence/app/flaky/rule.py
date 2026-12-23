from dataclasses import dataclass

LATEST = 10
AT_LEAST = 5
PASS = ("PASSED",)
FAIL = ("FAILED", "TIMED_OUT")


@dataclass(frozen=True)
class Verdict:
    runs: int
    passes: int
    failures: int
    enough: bool
    risk: float | None

    @property
    def flaky(self) -> bool:
        return self.enough and self.passes > 0 and self.failures > 0


def judge(history: list[dict]) -> Verdict:
    newest = next((run for run in history if run["outcome"] in PASS + FAIL), None)
    same = []
    if newest and newest.get("buildLabel"):
        same = [run["outcome"] in PASS for run in history if run["outcome"] in PASS + FAIL
                and all(run.get(key) == newest.get(key) for key in ("browser", "environmentVersion", "buildLabel"))][:LATEST]
    passes = sum(same)
    failures = len(same) - passes
    if len(same) < AT_LEAST:
        return Verdict(len(same), passes, failures, False, None)
    balance = 2 * min(passes, failures) / len(same)
    changes = sum(a != b for a, b in zip(same, same[1:])) / (len(same) - 1)
    return Verdict(len(same), passes, failures, True, round((balance + changes) / 2, 2))
