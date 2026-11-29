# Kavach Fraud Guard (Java backend)

Real-time fraud screening for Indian digital payments. Plain Java, no external libraries, no database server.

## Run
Needs JDK 17 or newer (check with `javac -version`).

* Windows: double-click `run.bat`
* macOS / Linux: `./run.sh`

Open http://localhost:8080/ . For another port: `run.bat 9090` or `./run.sh 9090`.

## Test
    javac -d out src/com/kavach/*.java test/SelfTest.java
    java -cp out SelfTest

## Structure
| File | Role |
|---|---|
| `src/com/kavach/Main.java` | Starts the application |
| `ApiServer.java` | HTTP server, REST API, serves `web/` |
| `FraudService.java` | Business logic, validation, demo data |
| `ScoringEngine.java` | Features, scoring, explanations, training |
| `IsolationForest.java` | Anomaly detection |
| `Model.java` | Data classes |
| `DataStore.java` | Saves to `data/db.json` |
| `FxService.java` | Currency rates (live, with fallback) |
| `Json.java` | JSON reading and writing |
| `web/` | Browser side (display only) |

## API
| Method | Path | Body |
|---|---|---|
| GET | `/api/state` | |
| GET | `/api/fx` | |
| GET | `/api/export.csv` | |
| POST | `/api/transactions` | amount, currency, merchant, category, location, device, hour, burst |
| POST | `/api/transactions/{id}/respond` | response: `me` or `fraud` |
| POST | `/api/transactions/{id}/review` | decision: `CONFIRMED_FRAUD` or `FALSE_POSITIVE` |
| POST | `/api/simulate` | count (1-50) |
| POST | `/api/config` | full configuration |
| POST | `/api/rescore` | `{}` |
| POST | `/api/model/train` | algorithm, learningRate, notes |
| POST | `/api/model/activate` | version |
| POST | `/api/reset` | `{}` |

POST requests must use `Content-Type: application/json`.

## How scoring works
Six signals, each from 0 to 1: amount, location, device, velocity, category, late-night time.

* **Logistic Regression**: trained by gradient descent.
* **Isolation Forest**: 100 random trees; unusual points are isolated sooner.
* **Hybrid Ensemble**: 40% logistic + 40% weighted rules + 20% isolation forest.

Score = result x 100 x sensitivity. Amounts over the limit or too many rapid payments always raise at least an alert.
"Why this score" removes one signal at a time and measures the drop (occlusion). It is not SHAP, and the
drops are small when a score is close to 100.

Retraining updates the logistic regression part (also used by the ensemble). The Isolation Forest is unsupervised
and is not changed by feedback.

## Limitations (say these in your viva)
* Training data and demo transactions are **synthetic**. Precision and recall shown are not real-world accuracy.
* Metrics are measured on reviewed cases only, including cases the model was trained on.
* There is no login or password. User and Admin are a view switch, so do not host this publicly.
* The server listens on this computer only. GitHub Pages cannot run a Java backend.
* Data is stored in a JSON file, which suits a demo but not a bank.
