# Class, integration and CI verification

AI-generated documentation by OpenAI Codex. This describes executable tests and checked-in configuration, not an assertion that GitHub has run an unpushed workflow. The [partition matrix](partitions.md) maps individual methods and inputs to tests. Test classes are under [the service test source tree](../../src/test/java/dev/coms4156/knowledgedrop/).

## What is integrated

| Assembly / class test group | Real components | Doubles and setup/teardown | Evidence |
|---|---|---|---|
| API → authentication → service → repositories | Spring MVC, Bean Validation, AuthInterceptor, ClientService, JPA and database; document lifecycle also real filesystem | Per-case UUIDs; shared Spring contexts and `@BeforeEach` MockMvc. Some classes mock ingestion, index or LLM to isolate errors. | `ApiAuthIntegrationTest`, `DocumentListIntegrationTest`, `ClientDeletionIntegrationTest`, `DocumentLifecycleApiTest`, `ApiBoundaryPartitionsTest`, `AskControllerTest`, `SimilarityControllerTest`, `SummarizeControllerTest` |
| Client deletion transaction and row locking | ClientService, both repositories, actual DB transaction/locking | Spy injects document update failure; concurrent requests use a latch. Same tests run on both DB engines. | `ClientDeletionIntegrationTest`: rollback, simultaneous delete, token invalidation and other-owner isolation |
| DocumentService class lifecycle | create → read → replace → read → delete, filesystem bytes and hashes; public list/pageable navigation | Mock repository/transaction/index collaborators for unit failures; temporary storage for real file round trips | `DocumentServiceTest`, `DocumentServiceCreateEdgeCasesTest`, `DocumentServiceReadEdgeCasesTest`, `DocumentServiceDeleteTest`, `DocumentServiceListTest`, `DocumentServicePageableTest`; HTTP reuse in `DocumentLifecycleApiTest` |
| FileStorage class/external filesystem | Actual directory creation, binary read/write, replacement and missing files | JUnit `@TempDir` automatically removes files; no filesystem mock | `FileStorageTest`, real-storage cases in DocumentService tests |
| Ingestion vs deletion race | IngestionService and real repository conditional status updates | Controlled embeddings/index doubles trigger deletion at specific points; status is reloaded from DB | `IngestionDeleteRaceIntegrationTest` |
| Cleanup → repository state transitions | ChunkCleanupJob, DocumentRecord, real repository stale-row and guarded-update queries | Mock stores induce failure/retry, owned test rows cleaned after tests | `ChunkCleanupJobIntegrationTest`; constructor/order/error class tests in `ChunkCleanupJobTest` |
| Retrieval → JPA + real Elasticsearch | Vector/keyword indexes, shared retrieval, eligibility/ownership checks and database states | Disposable index names and test IDs; indices deleted in teardown | `RetrievalServiceIntegrationTest` |
| Keyword index and vector store class/external tests | Actual Elasticsearch index mappings, BM25/kNN search, replacement, ordered chunks, owner scoping and deletion | Unique throwaway indices; tiny fixed vectors for predictable scoring | `ElasticsearchKeywordIndexIntegrationTest`, `ElasticsearchVectorStoreIntegrationTest`; unit classes inject bad inputs and unreachable-service errors |
| Java embedding adapter → Python server/model | Real HTTP to the configured sentence-transformers service; batch order, vector dimension, normalization, relative semantic similarity | Fixed non-sensitive texts; the model is real, not mocked | `SentenceTransformersEmbeddingClientIntegrationTest` |
| Embedding → Elasticsearch → retrieval assembly | Real embedding service and both real stores | Fixed fixture chunks; unique test indices cleaned after each test | `EmbeddingRetrievalEndToEndTest` (service-internal integration, not the portal E2E checklist) |
| LLM adapter → real HTTP transport | GeminiLlmClient, RestClient, HTTP serialization/parser, Unicode and retry handling over a real loopback socket | JDK HttpServer emulates Gemini protocol; new ephemeral port per case, stopped in teardown; fake key | `GeminiHttpIntegrationTest`; reuses actual production client rather than substituting it. Hosted availability is not exercised. |
| Hosted Gemini → ask/summarize | Real provider; live service ingestion and retrieval in the end-to-end cases | Non-sensitive fixture documents. Some prompt-focused Ask cases use retrieval doubles; the upload/answer case uses real retrieval. Requires a key and model. | `GeminiLlmClientLiveTest`, `AskLiveTest`, `SummarizeLiveTest`; separate CI dispatch described below |
| PostgreSQL committed persistence | JPA repository writes, then reads using two newly opened physical JDBC connections (outside JPA's cache/pool), plus owner-scoped repository lookups | Dedicated disposable PostgreSQL DB; rows cleaned in finally. No surrounding test transaction. | `PostgresPersistenceIntegrationTest`; enabled only for PostgreSQL. This checks committed data across connections, not restarting the database/server process. |
| Remaining multi-method logic classes | AskService citation shaping, SummarizationService grouping/map-reduce, RetrievalService modes/grouping, RrfMerger and MetricsCalculator algorithms, model transitions | Shared fixtures/doubles within their test classes; parameterized boundaries; no test ordering dependency | Method-level links in [partitions.md](partitions.md) |

Test reuse is deliberate: the complete suite runs unchanged under both database configurations. Real repository calls, API validation, transaction tests and ownership assertions are reused rather than copied into a PostgreSQL-specific suite. Real-resource tests supplement, rather than replace, mocked failure cases. No normal suite test depends on a previous test method's execution order.

## Local reproduction

Use Java 17 and Docker. The test profile uses `ddl-auto: create-drop`: **never set TEST_DB_URL to your application/production database**. The dedicated Compose file creates `knowledgedrop_test` on port 5433 with test-only credentials and no application data volume. The service's normal PostgreSQL port 5432 is not used by this test setup.

From the repository root:

```bash
# Real dependencies used by both runs.
docker compose up -d --wait elasticsearch embedding
# Disposable PostgreSQL for the second run; does not use the application's DB volume.
docker compose -f docker-compose.test.yml up -d --wait postgres-test
python3 scripts/check-test-matrix.py

# H2 (default): ensure TEST_DB_* overrides are not set in this shell.
set -o pipefail
./mvnw -B -ntp clean verify 2>&1 | tee /tmp/kd-h2-verify.txt
python3 scripts/test-evidence.py --label h2 --log /tmp/kd-h2-verify.txt \
  --output reports/verification/local-h2

# Reuse all the same tests with PostgreSQL; this command replaces target/ reports.
TEST_DB_URL=jdbc:postgresql://localhost:5433/knowledgedrop_test \
TEST_DB_DRIVER=org.postgresql.Driver TEST_DB_USER=kd_test TEST_DB_PASSWORD=kd_test \
  ./mvnw -B -ntp clean verify 2>&1 | tee /tmp/kd-postgres-verify.txt
python3 scripts/test-evidence.py --label postgres --log /tmp/kd-postgres-verify.txt \
  --output reports/verification/local-postgres

# Stop/remove only the disposable test DB when finished, not the main application stack.
docker compose -f docker-compose.test.yml stop postgres-test
docker compose -f docker-compose.test.yml rm -f postgres-test
```

Without a live Gemini key, the historical placeholders, three known ingestion regressions and hosted-provider tests remain skipped. The PostgreSQL persistence test additionally skips on H2. A key in local `.env` enables AskLiveTest; two other live classes require the environment variable. For a strictly credential-free local baseline, use a checkout without `.env` or with an empty LLM_API_KEY. Do not hide failures by disabling real Elasticsearch/embedding integration tests: those dependencies must be running.

## CI execution and reports

[CI workflow](../../.github/workflows/ci.yml) runs on pull requests, main pushes, tag pushes and manual dispatch:

1. Provision Elasticsearch, the real embedding service and a disposable PostgreSQL database.
2. Validate the partition matrix's named test references against source.
3. Run `./mvnw -B -ntp clean verify` in separate H2 and PostgreSQL matrix jobs. This runs unit, API, class, internal integration, filesystem, embedding, Elasticsearch and loopback-HTTP tests, plus Checkstyle, PMD and both 80% branch gates.
4. Even on failure, produce a machine-readable summary and upload full Maven log, Surefire reports, JaCoCo HTML/XML/CSV, Checkstyle XML and PMD XML. Artifact names include database and commit SHA. Missing reports on a failed setup must not be interpreted as passing tests.

Hosted Gemini calls are separately available through **Actions → CI → Run workflow → run_live = true** on a trusted branch. Configure repository secret `LLM_API_KEY` and variable `LLM_MODEL` with your provisioned model first. The step fails clearly if either is missing; it runs all three live classes and uploads a separate `live-gemini-<sha>` artifact. Secrets are not sent to fork PRs. Deterministic transport/contract tests run in every normal CI job, but they do not replace actual hosted-provider evidence.

The workflow changes are local until committed/pushed; no new GitHub Actions run is claimed here. A release tag triggers verification but does not itself prove success. After the final tagged run passes, download its `verification-h2-<sha>` and `verification-postgres-<sha>` artifacts into a dated `reports/ci/` folder, include the generated summary's real run URL and commit, and link the reports from the README. Retain the live artifact too when making a hosted-integration claim. No branch push, release tag, repository secret or workflow dispatch was performed by this update.

## Checked-in evidence and remaining limits

- [Local H2 summary](../../reports/verification/local-h2/summary.json) and [verification excerpt](../../reports/verification/local-h2/verification.txt).
- [Local PostgreSQL summary](../../reports/verification/local-postgres/summary.json) and [verification excerpt](../../reports/verification/local-postgres/verification.txt).
- Each summary records counts, skipped methods, coverage, source commit and dirty-tree state. These are **local verification reports**, not remote CI or tagged-release evidence. Inspect `build_success` and failures/errors, not just test counts.
- The [manual portal E2E checklist](../../README.md#clientservice-end-to-end-checklist) remains unexecuted. Process restart persistence and multiple physical client machines belong to that checklist; the JDBC test does not claim to cover them.
- Three disabled known-bug regressions and the health stub remain documented. Tests expose these limitations rather than claiming they are fixed.
