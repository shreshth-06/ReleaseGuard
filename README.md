# ReleaseGuard

**From a written requirement to a verified bug fix, with evidence at every step.**

ReleaseGuard is a software quality engineering platform. It reads a requirement, proposes test cases with AI, runs the approved ones in a real browser, explains failures with cited evidence, and helps a person decide whether a bug is really fixed. It runs entirely on one Mac with Docker.

![A failed test: expected ₹2,250, observed ₹2,025, with a screenshot, browser trace, console log and network summary](docs/portfolio/screenshots/failed-test.png)

*A real defect in the demo shop: the coupon is taken off twice. The test finds it and keeps the evidence.*

## What makes it interesting
- **The AI proposes, people decide.** The AI can only refer to page elements that were really discovered, and its answers are checked against a strict schema. Nothing runs before a person approves it.
- **The browser is contained.** Run requests are signed. The Browser Worker cannot reach the database, and Chromium is pinned to one approved address.
- **Four kinds of truth stay apart:** what the browser observed, what a model suggests, what the AI suspects, and what a person confirmed.
- **Evidence is safe.** Secrets are masked and scanned for. On any doubt, a file is discarded before it is stored.
- **A false fix is caught.** When a bug is called resolved but the defect is still there, the regression run fails, and the page does not offer to call the fix verified.

It is a production-quality local demonstration, not a commercial product. It has had no independent audit and no real users.

## How it fits together
![Architecture](docs/portfolio/architecture.svg)

| Part | Technology | Job |
|---|---|---|
| Web app | React 19, TypeScript | Every screen, usable with the keyboard alone |
| Core Service | Java 21, Spring Boot, Spring AI, Spring Security | Business data, sign-in, approval, AI calls, orchestration |
| Browser Worker | Java 21, Playwright | Discovers pages and runs approved tests in Chromium |
| QA Intelligence | Python, FastAPI, scikit-learn | Suggests the cause of a failure, finds flaky tests |
| Infrastructure | PostgreSQL, Kafka, Redis, SeaweedFS (S3), Docker Compose | Data, events, sessions, evidence |
| BuggyShop | React, Node | A demo shop with eight defects that can be switched on |

The web app talks to Core over REST and live updates. Core, the Browser Worker and QA Intelligence talk through Kafka, with every message checked against a schema in [`contracts/`](contracts/). Only Core writes to the database.

## What happens, step by step
1. **Discover:** the Worker opens the approved pages and lists the elements it finds.
2. **Generate:** from a requirement and that list, the AI proposes test cases.
3. **Review:** a person edits, approves or rejects each one. An approved version can never change.
4. **Run:** Core signs the request. The Worker checks the signature and runs the test in Chromium.
5. **Explain:** a failed test keeps its screenshot, trace, console and network summary. The model suggests a cause, and the AI investigates with cited evidence.
6. **Report:** a person confirms the cause and creates a bug report.
7. **Prove the fix:** regression tests run again. A person decides whether the bug can be closed.

The first fix below did not work, and the regression run caught it. The second one was verified:

![A bug whose first fix failed and whose second fix was verified](docs/portfolio/screenshots/verified-fix.png)

More pictures: [screenshots](docs/portfolio/screenshots/). In them, the tests and investigations labelled "Simulated result" were written by fixed rules, not by an AI. See [AI: free by default](#ai-free-by-default).

## Security
- Passwords use Argon2id. Sessions stay on the server, and repeated failed sign-ins are limited.
- Roles and workspaces are checked in Core on every request. Changes are kept in a permanent audit trail.
- Only addresses in `ALLOWED_TARGETS` can be tested. The Worker checks the address again and pins the browser to it.
- Separate Docker networks keep the Worker away from the database, Redis, Core and the internet.
- Test passwords are stored as names such as `QA_PASSWORD`, never as values. They are not sent to the AI.
- Generated code is never executed. A test is a list of allowed actions, not a script.

## Start it
You need a Mac with Docker Desktop and about 8 GB of memory for it. Nothing else is needed to run it.

```bash
infra/init-env.sh
```
```bash
infra/compose.sh --profile app --profile demo up -d --build --wait
```
The first build downloads images and libraries; it took about 6 minutes here. Later starts take about 20 seconds.

Open http://localhost:3000 and sign in with `ADMIN_EMAIL` and `ADMIN_PASSWORD` from the file `.env`, which the first command made with random secrets. BuggyShop is at http://localhost:3001.

## Try it with a real defect
Start BuggyShop with a coupon that is taken off twice:
```bash
BUGGYSHOP_DEFECTS=BUG-04 infra/compose.sh --profile app --profile demo up -d --wait
```
1. Create a project with the base URL `http://buggyshop:3001`, the routes `/login`, `/products`, `/cart` and the health path `/health`.
2. In **Application map**, add a journey `cart-filled`: open `/products`, click *Add Trail Backpack to cart*, click *Cart*. Approve it and discover.
3. Write a requirement, "One coupon per order", mark it ready and generate tests.
4. Add a test of your own: fill the cart as above, enter `SAVE10`, apply it, and expect the test ID `total` to show `₹2,250`. Approve and run it.
5. It fails with ₹2,025. Investigate it, confirm the cause and create a bug.
6. Fix the shop with the command below, set the bug to **Resolved**, and run its regression tests.
```bash
BUGGYSHOP_DEFECTS= infra/compose.sh --profile demo up -d --wait buggyshop
```

The other defects: `BUG-01` invalid email accepted, `BUG-02` no error for a wrong password, `BUG-03` quantity does not change the total, `BUG-05` search skips a result, `BUG-06` empty cart can be ordered, `BUG-07` cart lost on refresh, `BUG-08` some stock checks are slow.

## Stop it
```bash
infra/compose.sh --profile app --profile demo down
```
Your data stays. Adding `-v` deletes it for good.

## Back up and repair
| To | Run |
|---|---|
| Save database and evidence to `backups/` | `infra/backup.sh` |
| Restore a backup | `infra/restore.sh backups/<time>` |
| See the state of every service | `infra/compose.sh --profile app --profile demo ps` |
| Read a log | `infra/compose.sh logs --tail 100 core-service` |

A backup does not contain `.env`. Keep a copy of that file in a safe place. Every setting is explained in [.env.example](.env.example).

## AI: free by default
Without any key, fixed rules write the tests and investigations, labelled **Simulated result**. This shows the workflow, not what an AI can do. Nothing is sent anywhere.
To use OpenAI, add your own `OPENAI_API_KEY` to `.env`, set `LLM_PROVIDER=openai` and start again. You pay OpenAI for each request. The mode never changes by itself. One live request has been made so far, so the quality of real answers is **not known**.

### What the AI receives
- **To write tests:** the requirement with its criteria, your guidance, the discovered pages and elements, and the names of test data.
- **To investigate:** a numbered, cleaned list of evidence about one failed result.
- **Never:** passwords, keys, cookies, or which BuggyShop defects are switched on. A build test keeps prompt code away from such data, and each prompt is checked again before it is sent.

## Test it
With the app running, the most telling check is the whole product in 17 steps, with a real defect, a fix that fails and one that works:
```bash
infra/tests/verify-journey.sh
```
Every push also runs the tests of each part on GitHub: [`tests.yml`](.github/workflows/tests.yml).

Run `npm ci` in `apps/buggyshop` and `frontend/releaseguard-ui` first. More end-to-end checks are in [`infra/tests/`](infra/tests/). Run them one at a time: several stop a service for a moment.

Tests of each part, with the results of 23 December 2026:

| Part | Command | Passed |
|---|---|---|
| Core | `(cd services/core-service && ./mvnw verify)` | 372 unit, 193 integration |
| Browser Worker | `(cd services/browser-worker && ./mvnw verify)` | 241 unit, 13 integration |
| QA Intelligence | `(cd services/qa-intelligence && python3 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt -c constraints.txt && .venv/bin/python -m pytest)` | 294 |
| Web app | `(cd frontend/releaseguard-ui && npm ci && npm run build && npm test)` | 121 |
| Accessibility | Part of `infra/tests/verify-journey.sh` | 260 checks on 37 pages |

These need Java 21, Node 24 or later and Python 3.14 or later. The Java integration tests also need Docker. Maven is included.

## Work on it
| Path | Contents |
|---|---|
| `frontend/releaseguard-ui/` | Web app |
| `services/core-service/` | Core Service |
| `services/browser-worker/` | Browser Worker |
| `services/qa-intelligence/` | QA Intelligence, with the dataset and training scripts |
| `contracts/` | OpenAPI, JSON Schemas, Kafka topics and fixtures, shared by all services |
| `infra/` | Docker Compose, operator scripts and end-to-end checks |
| `apps/buggyshop/` | Demo shop |

To run services from an IDE, start only the infrastructure. This opens its ports on 127.0.0.1:
```bash
DEV_PORTS=1 infra/compose.sh --profile infra up -d --wait
```
Then, for example:
```bash
(set -a; . ./.env; cd services/core-service && SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run)
```
```bash
(cd frontend/releaseguard-ui && npm ci && npm run dev)
```

## How it was built
I built ReleaseGuard with an AI coding assistant, which wrote most of the code. I set the requirements, chose between design options, reviewed each milestone and decided what to accept.

## Known limits
- Local use by a few people. One Core Service, one Kafka broker and no encryption between containers.
- Only approved addresses can be tested. That means BuggyShop until you add others.
- Chromium only, one test at a time.
- No search, notifications, AI settings page or requirement analysis by AI.
- Kafka has no accounts, and results sent back to Core are not signed.
- The failure model is an early one, shown as a suggestion only. On kinds of faults it had never seen, 49% of its answers were right; always guessing the same of the four causes would give 25%. It answered "unknown" for 43% ([evaluation](services/qa-intelligence/models/failure-classifier/evaluation.json)).
- Real AI quality has not been measured.
- Tested on Apple Silicon only. A screen reader has not been tried by a person.

## More
- [REST API](contracts/openapi/core-v1.yaml)
- [Screenshots](docs/portfolio/screenshots/)
- [License: MIT](LICENSE)
