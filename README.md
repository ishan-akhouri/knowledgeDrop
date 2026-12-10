# KnowledgeDrop

KnowledgeDrop is a REST API that works like a drop box for knowledge. The service lets client programs upload documents, indexes extracted text for semantic and keyword retrieval, answers questions with citations, summarizes documents, and finds similar documents. Comparison and evaluation route mappings are commented out; they are not part of the supported API. The current implementation and limitations are described below.

## AI Disclosure

#### Models used
- Codex (OpenAI)
- Claude (Anthropic)

### Token usage
- Estimated token usage: 40m per person (monthly plan)

#### AI contributions
Our team used various AI models throughout development to assist with creating the initial project structure, implementing features, debugging code, reviewing changes, generating and refining tests, and improving code readability. AI also supported documentation, including API descriptions, architecture and database diagrams, README updates, setup instructions, and explanations of implemented functionality and known limitations.
Prompts generally involved translating requirements into code, explaining implementation choices, investigating errors, suggesting fixes, identifying edge cases, generating tests, and revising documentation to match the project’s behavior. Specific prompt histories and token usage totals were not recorded in this disclosure.

This documentation update used OpenAI Codex for the requests “update the stale documentation, also go through and create the client/service E2E checklist in the readme” and “remove the unimplemented /eval and /compare endpoints”. Codex reconciled the READMEs with source, wrote the manual checklist, commented out the two route annotations while retaining their service/DTO code and historical placeholder tests, and added the marked retired-route regression test. A complete checklist run has not been recorded; selected user-supplied manual testing screenshots are included below. Exact token usage for this update is unavailable.

## Project Management

[Jira task log — KnowledgeDrop](https://ishancolumbiacs.atlassian.net/jira/software/projects/KD/list?jql=project%20%3D%20KD%20ORDER%20BY%20cf%5B10019%5D%20ASC)

We organize development in Jira around the six initiatives listed below. The counts include tasks and stories from the October 25, 2026 issue snapshot; they describe planned work, not release completion.

| Epic | Related tasks/stories | Initiative |
|---|---:|---|
| **Project Setup (D-2)** | 3 | Establish quality gates, configuration management for secrets and providers, and GitHub Actions CI. |
| **Document Management (KD-11)** | 5 | Build document creation, reading, listing, deletion, and the supporting metadata model. |
| **RAG/Retrieval (KD-14)** | 11 | Develop ingestion, keyword and vector search, hybrid ranking, retrieval orchestration, and embedding/LLM integrations. |
| **Evaluation (KD-24)** | 4 | Compare retrieval strategies using recall@k and MRR, labeled questions, sample documents, and a results write-up. |
| **Client Management (KD-33)** | 2 | Implement client registration and client deletion. |
| **Miscellaneous (KD-40)** | 1 | Add application logging. |

One additional task covers selecting embedding/LLM providers (KD-8), bringing the total to **27 tasks/stories across the listed initiatives and standalone work**. Individual assignments and progress are tracked in the linked Jira task log.

## Current functionality and limitations

Authenticated document upload, download, listing, replacement and deletion are implemented, along with asynchronous extraction/embedding/indexing, question answering, similarity search, and summarization. See the [implementation status](#implementation-status) and [API reference](#api-reference) for endpoint details. The [Harborline portal](client/README.md) exercises the service as a client; use the [manual E2E checklist](#clientservice-end-to-end-checklist) below to test the combined workflow.

Register a client first and send its bearer token on protected requests. Upload before searching, asking or summarizing; poll `document/list` until the document is `ready`. Original-file downloads do not require ingestion to finish. Same-name uploads replace the active document with a **new ID**. Delete a client only after completing all other calls with its token.

### Known limitations

- **Scope change: comparison and evaluation routes are disabled.** `/compare` and `/eval` were unimplemented research/evaluation utilities, not part of the portal's upload/answer/summary workflow. Their `@PostMapping` annotations are commented out in `SearchController`, preserving the implementation files for future work; authenticated requests now return 404. Keyword, vector and hybrid retrieval remain available through `/similarity`, and hybrid retrieval powers `/ask`. `MetricsCalculator` remains a tested standalone utility, not a public evaluation API. This is an omission from the original proposal, not completed evaluation functionality.
- **Dependency health is a stub.** `/knowledgeDrop/health` currently returns HTTP 200 with `{"status":"up","elasticsearch":"up"}` without contacting Elasticsearch. `/health` is a separate, implemented liveness endpoint. Neither proves ingestion or LLM readiness.
- **Extraction has no OCR.** Image-only files and scanned PDFs without extractable text can become `failed`. Failed or processing documents cannot be used for answers or summaries.
- **Deletion is soft.** Document deletion and replacement queue asynchronous chunk cleanup; failures are logged and the scheduled cleanup job retries. Retrieval filters deleted records immediately. Original files remain on disk. Client deletion soft-deletes its records and documents; the cleanup job later purges their indexed chunks.
- **LLM calls need configuration.** Ask and summarize require a working `LLM_API_KEY`; missing keys return 503 and provider failures can return 502. Long summaries use sequential map/reduce calls and may exceed proxy timeouts.
- **Known ingestion regressions remain tracked.** Three disabled tests in `IngestionServiceBugTest` cover Unicode chunk boundaries, embedding-count validation and extraction-error classification. Passing coverage does not resolve these known issues.

### Deployment target

The previously documented cloud service address is `http://130.211.46.32:80/knowledgeDrop`. Its availability and deployed revision were **not verified during this documentation update**. Register a fresh disposable client for testing rather than relying on old demo credentials. The same requests below work against that service by changing `BASE`. For portal connection settings, see [connecting to a remote service](client/README.md#connecting-to-a-remote-service).

### Demonstrating the implemented workflow

Follow **Local Development** below to start the dependencies and application. These commands use a fresh client so the filename is new. Copy `clientToken` and `clientId` from the registration response into the indicated variables.

```bash
BASE=http://localhost:8080/knowledgeDrop
curl -i -X POST "$BASE/client/register" \
  -H 'Content-Type: application/json' -d '{"name":"service-demo"}'
# Expected: 201, with clientId and clientToken.

TOKEN='paste-clientToken-here'
CLIENT_ID='paste-clientId-here'
printf 'KnowledgeDrop demo document.\n' > /tmp/knowledgedrop-demo.txt
curl -i -X POST "$BASE/document/create" \
  -H "Authorization: Bearer $TOKEN" \
  -F 'file=@/tmp/knowledgedrop-demo.txt;type=text/plain'
# Expected: 202, with documentId and status processing; poll document/list until ready before retrieval.

curl -i "$BASE/document/list" -H "Authorization: Bearer $TOKEN"
# Expected: 200, with the uploaded document's metadata.

curl -i -G "$BASE/document/read" -H "Authorization: Bearer $TOKEN" \
  --data-urlencode 'documentName=knowledgedrop-demo.txt'
# Expected: 200, with the original text as the response body.

# Bad usage: protected request without a token.
curl -i "$BASE/document/list"
# Expected: 401.

# Bad usage: read a filename that this client has not uploaded.
curl -i -G "$BASE/document/read" -H "Authorization: Bearer $TOKEN" \
  --data-urlencode 'documentName=missing.txt'
# Expected: 404, with a JSON error and reason.

curl -i -X DELETE "$BASE/client/delete" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"clientId\":\"$CLIENT_ID\"}"
# Expected: 200; client and document records are soft-deleted.

curl -i "$BASE/document/list" -H "Authorization: Bearer $TOKEN"
# Expected: 401 because the client has been deleted.
```

### Style Report

We use Checkstyle with Google Java Style (`google_checks.xml`), configured in `pom.xml`, to check application and test code.

Run: `./mvnw checkstyle:check`

![Checkstyle: 80 files checked, zero violations](reports/style/style-report-20261025.png)

[Historical Checkstyle XML report](reports/style/checkstyle-result.xml)
— zero violations in the October 25 snapshot. The current local verification result is linked under [Quality gates](#quality-gates); this image is not evidence for the final tagged release.

## Why Hybrid Retrieval

Vector search is strong at meaning (for example, "How do I cancel?" matching a termination policy) but weak at exact terms such as error codes, IDs, and names. Keyword search (Elasticsearch BM25) is the opposite. KnowledgeDrop runs both inside Elasticsearch (semantic vector search over `dense_vector` embeddings, plus BM25 over the chunk text) and merges the result lists with Reciprocal Rank Fusion (RRF), to combine the two rankings. The disabled comparison/evaluation endpoints do not provide measurements; no evaluation result is claimed here.

## Architecture

```mermaid
flowchart TB
    C[Client program] -->|REST + JSON<br/>Bearer token| API[Spring Boot API]

    API -->|create| Ingest
    API -->|registerClient / read / list| REC
    API -->|delete / deleteClient| Stores
    API -->|ask: hybrid<br/>similarity: selectable mode| Retrieval
    API -->|summarize| SUM[Summarize<br/>map-reduce]

    subgraph Ingest["Ingestion"]
        direction TB
        X[Extract text<br/>Apache Tika] --> CH[Split into chunks]
        CH --> EMB[Embed chunks]
    end

    subgraph Stores["Datastores"]
        direction LR
        REC[(PostgreSQL<br/>service records<br/>clients<br/>documents<br/>status)]
        E[(Elasticsearch<br/>chunks + BM25<br/>embeddings + kNN)]
    end

    EMB --> E
    CH --> E
    Ingest -->|status| REC

    E --> Retrieval
    E -->|chunks in order| SUM
    REC -.->|ownership + status| SUM

    subgraph Retrieval["Retrieval"]
        direction TB
        V[Vector search] --> RRF[Merge with RRF]
        K[Keyword search<br/>BM25] --> RRF
    end

    RRF -->|top K chunks<br/>ask only| LLM[LLM<br/>answers<br/>citations<br/>summaries]
    SUM -->|chunk groups,<br/>then final summary| LLM
```

- **Spring Boot:** REST endpoints, request validation, client authentication, and the service's own records of clients and documents.
- **PostgreSQL:** stores those records (owner, name, type, upload time, status) through JPA.
- **Elasticsearch:** stores chunk text, metadata, and chunk embeddings. It serves semantic vector search (kNN over `dense_vector` fields) and keyword search (BM25).
- **LLM:** generates answers from retrieved context and produces summaries.
- **Scoping:** every query is filtered by client, so one client never sees another client's data.

The API uses REST and JSON responses. Registration takes a system name in a JSON request body.

## Database Schema

PostgreSQL stores two tables: `clients` for registered API clients and `documents` for uploaded document metadata. One client can own zero or many documents; each document records one owner's ID.

```mermaid
erDiagram
    clients ||..o{ documents : "owns (logical relationship)"

    clients {
        uuid id PK "Generated UUID"
        varchar name "Required; client system name"
        timestamptz deleted_at "Optional; null means not deleted"
        varchar token_hash UK "Required; unique SHA-256 token hash"
        timestamptz created_at "Required; registration time"
    }

    documents {
        uuid id PK "Generated UUID"
        uuid owner_id "Required; refers to clients.id logically"
        varchar name "Required; original filename"
        varchar doc_type "Required; MIME type, up to 127 characters"
        varchar status "Required; PROCESSING, READY, or FAILED"
        varchar failure_reason "Optional; up to 1000 characters"
        bigint file_bytes "Content size in bytes; never negative"
        varchar content_hash "40-character lowercase SHA-1 hex digest"
        timestamptz uploaded_at "Required; upload time"
        timestamptz deleted_at "Optional; null means not deleted"
        timestamptz chunks_purged_at "Last successful scheduled chunk purge"
        varchar active_key UK "Derived; ownerId/name while not deleted, null once deleted; up to 320 characters"
    }
```

- **Keys and ownership:** `PK` = primary key; `UK` = unique column. The ownership relationship is logical: `owner_id` has no declared foreign key or cascading deletion.
- **Document names:** `(owner_id, name)` is unique among non-deleted documents. The database enforces this through the unique `active_key` column (constraint `uk_documents_active_owner_name`) rather than a plain unique constraint on `(owner_id, name)`, which would block re-uploading a deleted name.
- **`active_key`:** derived by `DocumentRecord`, never set directly. It holds `ownerId/name` while `deleted_at` is null and becomes null when the document is soft-deleted. Unique constraints allow multiple nulls, so any number of deleted documents may share a name. Clearing `deleted_at` claims the name again and fails at save time if another non-deleted document already holds it.
- **Soft deletion:** `deleted_at IS NULL` identifies non-deleted records. Queries must apply this filter explicitly; ingestion `status` is independent. `DocumentRecord.setDeletedAt` keeps `active_key` in sync.
- **Content metadata:** `file_bytes` and `content_hash` are computed by `DocumentService` at upload and validated by the `DocumentRecord` constructor (size must not be negative; hash must be 40 lowercase hex characters). `document/read` recomputes the stored file's SHA-1 and fails with HTTP 500 if it does not match `content_hash`.
- **Status lifecycle:** a new record starts as `PROCESSING`. `markReady` and `markProcessing` clear `failure_reason`; `markFailed` stores the reason, truncated to 1000 characters.
- **Storage:** PostgreSQL holds metadata, not file contents. Chunk text and embeddings live in Elasticsearch, keyed by document ID.
- **Schema source:** [ClientRecord](src/main/java/dev/coms4156/knowledgedrop/model/ClientRecord.java) and [DocumentRecord](src/main/java/dev/coms4156/knowledgedrop/model/DocumentRecord.java) define the mappings. [application.yml](src/main/resources/application.yml) enables `ddl-auto: update` at startup; obsolete columns or constraints may remain in existing databases. Rows created before `active_key` existed have it null and are not covered by the name constraint; for local development, wipe the data volumes (see Client Registration).

## Conventions

- **Authentication:** the client token returned by `client/register` is sent as `Authorization: Bearer <token>` on every endpoint except `client/register` and `health`. Invalid or missing tokens return HTTP 401. Only a SHA-256 hash of the token is stored.
- **Document status:** each document is `processing` (being ingested), `ready` (searchable), or `failed`. Search, `ask`, `similarity`, and `summarize` only use `ready` documents.
- **Document names:** a document's name is the original filename of the uploaded file. `read` and `delete` identify a document by its name (the `documentName` query parameter), so names are unique per client among non-deleted documents. Soft-deleted documents are ignored by name lookups, so a deleted name can be reused by a later `create`. Uploading a file whose name matches one of the client's existing documents soft-deletes that document and stores the upload as a new document with a new document ID, which is then ingested. `create` returns HTTP 400 if the upload has no filename.
- **Upload requirements:** an uploaded file must not be empty, must not be larger than 10 GB, and must have a non-blank filename (the filename becomes the document name). `create` rejects any upload that breaks these rules.
- **Ingestion pipeline:** ingestion runs in the background after `create` commits, so `create` returns `202 Accepted` with status `processing`. `IngestionService` then:
  1. Skips the document if it was deleted in the meantime.
  2. Extracts text with Apache Tika, which detects the format (PDF, Word, Excel, PowerPoint, plain text, and more) from the content and filename. There is no OCR, so scanned PDFs and images yield no text.
  3. Splits the text into fixed-size character chunks (`knowledgedrop.ingestion.chunk-size`, default 800) where consecutive chunks share `chunk-overlap` characters (default 100). Chunks are cut across the whole text, so page numbers are not kept (citations report page 0).
  4. Embeds every chunk, then writes the chunks and embeddings to the Elasticsearch vector store and the chunk text to the BM25 keyword index.
  5. Marks the document `ready`. If any step fails (the file cannot be read or parsed, no text was found, embedding or indexing failed), it removes any chunks already written and marks the document `failed` with a `failure_reason`.
- **Handled service errors:** JSON `{"error":"<HTTP status description>","reason":"<explanation>"}`; for example `{"error":"Not Found","reason":"Document not found or has been deleted"}`. Unmapped routes and proxy errors may use a different body.

## API Reference

All paths are under `/knowledgeDrop`. Document management endpoints are grouped under the `/knowledgeDrop/document` prefix (for example `POST /knowledgeDrop/document/create`). This reference describes current behavior. Compare and eval are not supported routes; see the scope change above.

### Client Registration

| Method | Endpoint | Inputs | Behavior |
|---|---|---|---|
| POST | `/knowledgeDrop/client/register` | JSON body with a required `name` field | Returns HTTP 201 with `clientId` (UUID) and `clientToken`. Stores only the SHA-256 token hash. Names may repeat; invalid or missing fields return HTTP 400. |
| DELETE | `/knowledgeDrop/client/delete` | Bearer token, JSON body with required `clientId` (UUID) | Only the token owner can delete itself (otherwise HTTP 403). Returns HTTP 200 with a confirmation; soft-deletes the client and all owned documents in one transaction using the same timestamp. |

Registration replaces the former `/knowledgeDrop/registerClient` JSON-body endpoint.
The system name must be nonblank and at most 255 characters; surrounding whitespace is removed.
New clients have `deleted_at = NULL`; deleted clients cannot authenticate.
Delete requests use `Content-Type: application/json` with a body such as
`{"clientId":"123e4567-e89b-42d3-a456-426614174000"}` and the client's bearer token.
Deleting a client sets `deleted_at` on every owned document, including previously deleted
documents, to the client deletion timestamp. Rows, token hashes, files, and Elasticsearch
data are initially retained; the scheduled cleanup job later removes indexed chunks for deleted documents. Subsequent requests using the deleted client’s token return HTTP 401.

Local development data is disposable. If your database still uses the former `first_name`,
`last_name`, or `is_active` columns, stop the application and run `docker compose down -v` to wipe the PostgreSQL and
Elasticsearch data volumes, then run `docker compose up -d` and restart the application.
Hibernate creates the current schema in the fresh database; no migration is needed.

#### Client tokens

Registration uses Java's `SecureRandom` to generate 32 random bytes (256 bits), encoded as
URL-safe Base64 without padding. This original token is returned once as `clientToken`.
The database stores only its SHA-256 hash in `clients.token_hash` (64 lowercase hexadecimal
characters), never the plaintext token.

Clients send the original token as `Authorization: Bearer <clientToken>` on protected requests.
The server hashes that token with SHA-256 and looks up the matching client. The same token always
produces the same hash, so no decryption is needed. Authentication succeeds only if a matching
client exists and its `deleted_at` is null; otherwise the request returns HTTP 401.
Clients can only delete themselves. The supplied `clientId` must match the client associated
with the bearer token; attempting to delete another client returns HTTP 403.
Registration and health checks require no token.

### Document Management

| Method | Endpoint | Inputs | Behavior |
|---|---|---|---|
| POST | `/knowledgeDrop/document/create` | Token, file (a multipart `file` part) | Uses the file's original filename as the document name and its content type (for example, `application/pdf` or `text/plain`) as the MIME type. If the client already has a non-deleted document with that name, soft-deletes it and creates the new document in the same transaction; once that commits, queues asynchronous removal of the old document's chunks and embeddings (via `IngestionService.deleteChunks`). Retrieval excludes the soft-deleted record immediately. Always creates a new document with a new document ID, saves the file to disk (overwriting any earlier file stored under the same client and name), records its SHA-1 hash and size, starts the background ingestion pipeline, and returns HTTP 202 with the new document ID and status `processing`. Returns HTTP 400 for a missing or blank filename or empty content, and HTTP 413 for a file larger than 10 GB. |
| GET | `/knowledgeDrop/document/read` | Token, `documentName` | Looks up the client's non-deleted document with that name. Returns the stored file itself as the raw response body (a Spring `ResponseEntity<InputStreamResource>`, streamed from storage), not a JSON object. The `Content-Type` header is the document's stored MIME type (or `application/octet-stream` if missing, blank or invalid) and `Content-Length` is its size in bytes. Before streaming, recomputes the stored file's SHA-1 and returns HTTP 500 if it does not match the hash recorded at upload. Returns HTTP 404 (JSON error body) if there is none (including if it was deleted), or HTTP 400 if `documentName` is missing or blank. Use `document/list` to get a document's ID, type, upload time, and status. |
| DELETE | `/knowledgeDrop/document/delete` | Token, `documentName` | Soft-deletes the client's non-deleted document with that name by setting `deleted_at` on its record, then queues `IngestionService.deleteChunks` to remove its Elasticsearch chunk entries and embeddings asynchronously. Retrieval excludes deleted documents even before cleanup completes. The stored file is kept, and the name can be reused by a later `create`. Returns HTTP 200 with a confirmation message, HTTP 404 if there is none, or HTTP 400 if `documentName` is missing or blank. |
| GET | `/knowledgeDrop/document/list` | Token, optional `status`, `limit`, `offset` (query parameters) | Returns a JSON array of the client's non-deleted documents, newest upload first. Each entry has `documentId`, `filename`, `type`, `uploadTime`, and `status`. `status` filters by `processing`, `ready`, `failed`, or `all` (case-insensitive; omitted, blank, or `all` returns every status); any other value returns HTTP 400. `limit` is the page size and `offset` is the number of documents to skip. A missing, zero, or negative `limit` defaults to 1000, and a missing or negative `offset` is treated as 0. Returns an empty list if there are none. |

### Question Answering and Similarity

| Method | Endpoint | Inputs | Behavior |
|---|---|---|---|
| POST | `/knowledgeDrop/ask` | Token, question, optional `k` (default 5) | Runs hybrid retrieval (vector plus BM25, merged with RRF) over the client's `ready` documents, passes the top `k` chunks to an LLM that may answer only from them, and returns the answer with citations (document ID, filename, page, snippet) for the chunks the answer cites. If nothing relevant is retrieved, or the LLM finds no answer in the chunks, returns HTTP 200 with "The answer was not found in your documents." and no citations. Returns HTTP 409 if the client has no `ready` documents, HTTP 400 for a blank question or `k` outside 1–10000, and the LLM client's HTTP 502/503 errors. |
| POST | `/knowledgeDrop/similarity` | Token, text to compare, optional `k` (default 5), optional `mode` (default `vector`) | Searches with vector, keyword, or hybrid retrieval, and returns the top `k` documents with ID, filename, similarity score, and best-matching snippet. |

#### Similarity requests

Send JSON with nonblank `text` and an optional integer `k` between 1 and 10000. Omitted or null `k`
uses `knowledgedrop.retrieval.default-k` (5 by default). The optional JSON field `mode` accepts
`vector`, `keyword`, or `hybrid` (lowercase); omitted or null means `vector`.
For example: `{"text":"The passage to check","k":5,"mode":"hybrid"}`.

```bash
curl -s -X POST localhost:8080/knowledgeDrop/similarity \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"text":"The passage to check for similar content.","k":5}'
```

```json
{"results":[{"documentId":"123e4567-e89b-42d3-a456-426614174000","filename":"essay.txt","score":0.92,"snippet":"The best matching stored chunk."}]}
```

The endpoint uses the selected shared retrieval method (no LLM):

| Mode | Retrieval | Meaning of `score` |
|---|---|---|
| `vector` (default) | Embeds the input once and searches chunk vectors | Cosine similarity, -1 to 1 |
| `keyword` | Searches chunk text; no embedding call | BM25 relevance score |
| `hybrid` | Combines vector and keyword rankings | Reciprocal rank fusion (RRF) score |

Scores from different modes are not directly comparable; use mode-specific thresholds.
It checks document ownership, `ready` status, and absence of soft deletion against the database.
Each document appears once, scored by its highest-scoring retrieved chunk; `snippet` is that
chunk's full text. Results are sorted by descending score for the selected mode; ties use
document ID. A score is a retrieval relevance measure, not a plagiarism probability or a verdict.

Like the shared retrieval pipeline, this uses a finite chunk candidate pool (vector search uses
approximate nearest neighbors): `max(k, knowledgedrop.retrieval.candidate-pool)` (pool default 50).
Vector and keyword return up to this many eligible chunks. Hybrid groups the complete fused
union of both pools, without truncating that union before document grouping.
Grouping and eligibility filtering happen before the document limit, but fewer than `k` documents
can be returned if that pool contains too few distinct eligible documents. Increase the pool for
collections with many chunks per document. No matches returns HTTP 200 with `{"results":[]}`.
Missing or invalid bearer tokens return 401. Missing, null, empty, or whitespace-only `text`,
out-of-range `k`, unsupported `mode`, and malformed JSON return 400 with an `error` and a readable `reason`.
Elasticsearch must be running; vector and hybrid also require the embedding service. Uploaded
documents must finish ingestion before they can appear in results.

### Summarization

| Method | Endpoint | Inputs | Behavior |
|---|---|---|---|
| POST | `/knowledgeDrop/summarize` | Token, document ID, optional `length` (`short` or `detailed`) | Verifies ownership and that the document is `ready`. For long documents, summarizes groups of chunks first, then combines them into a final summary (map-reduce). Returns HTTP 200 with `summary`, `documentId` and `chunksUsed`; omitted/null `length` defaults to `short`. Missing/invalid input returns 400, missing/deleted/not-owned documents 404, processing/failed documents 409, index failures 500, and LLM failures 502/503. |

### Service Health

| Method | Endpoint | Behavior |
|---|---|---|
| GET | `/knowledgeDrop/health` | **Stub:** no token required; always returns HTTP 200 and `{"status":"up","elasticsearch":"up"}`. The controller supports 503 for a down status, but `HealthService` does not currently check dependencies. |

`GET /health` (outside the `/knowledgeDrop` prefix) returns HTTP 200 with an empty body while the application is running; it checks no dependencies.

## Example Client Programs

- **Insurance coverage lookup:** a program in a hospital's billing system that uploads plan documents and payer contracts with `create`, calls `ask` with coverage questions, and attaches the returned citations to the claim record. It uses `list` and `delete` to keep plan documents current.
- **Essay originality checker:** a program in a school's submission system that calls `similarity` on each submitted essay and flags the submission when the top score exceeds a threshold. It then calls `create` to add the accepted essay to the collection. It never calls `ask`.
- **Insurance analyst portal (built, in [`client/`](client/README.md)):** a React app for internal analysts and customer-service staff at a fictional insurer. It calls `ask`, `summarize`, `health`, `document/*` and `client/register` through a same-origin proxy. Its own data (accounts, question history, saved answers, document owners) lives in a separate `insurance_portal` schema in the same Postgres, served by PostgREST. Its service operations use the documented HTTP API; deployment currently shares PostgreSQL infrastructure, and the portal runs on its own port (`:3000`).

## Client/service end-to-end checklist

**Manual procedure; full execution not yet recorded.** Selected demonstration results appear in the [screenshots below](#clientservice-e2e-screenshots). Run this through the actual Harborline portal and service, without mocked network calls. Record each result as PASS, FAIL or BLOCKED, with the observed outcome. The automated service suite and client component tests do not substitute for this checklist. AI-assisted documentation: OpenAI Codex.

### Preparation and fixed inputs

1. Use a dedicated test portal/database and disposable service client, not a shared production portal. Registering another client in Setup replaces the portal-wide token. Record the Git commit (`git rev-parse HEAD`), service origin, portal URL, browser versions, tester and date. If testing cloud deployment, record its deployed revision separately.
2. Follow [Local Development](#local-development) and [client setup](client/README.md#running-it-locally). Start PostgreSQL, Elasticsearch and embedding with `docker compose up -d --wait` from the root. Configure the service's `LLM_API_KEY` in its `.env`, then start `./mvnw spring-boot:run` in a separate terminal. Start the portal in server mode from `client/` with `docker compose up -d --build`; open `http://localhost:3000`. For remote service testing, configure the [proxy origin](client/README.md#connecting-to-a-remote-service).
3. Sign in with the configured portal admin. Create two analyst accounts: usernames `e2e-analyst-a` and `e2e-analyst-b`, display names `E2E Analyst A` and `E2E Analyst B`, role Analyst. Set test-only passwords of at least eight characters and record them privately. On a repeat run, reuse these accounts or reset their passwords through Analyst accounts. Use a new company service client each run.
4. Keep browser DevTools Network open with **Preserve log** enabled and filter by `knowledgeDrop`. Record HTTP status and relevant response fields; do not commit bearer tokens, passwords, JWTs or unredacted network exports. For this checklist, allow up to 180 seconds for each small upload to become ready and 300 seconds for each LLM response; a timeout is a failed/blocked case to investigate, not a pass. Exact LLM wording may vary; required facts and citations below are the acceptance criteria.
5. Create these UTF-8 fixtures using a terminal (Bash/zsh), and select the resulting files through the portal. Run this block again before each test run to restore the original contents:

```bash
mkdir -p /tmp/knowledgedrop-e2e
printf '%s\n' 'Harborline E2E policy: Project Juniper.' \
  'Project Juniper reimburses exactly 73 dollars for an approved taxi claim.' \
  'Submit the receipt within 12 days to the Juniper Claims Desk.' \
  > /tmp/knowledgedrop-e2e/juniper-policy.txt
printf '%s\n' 'Harborline E2E directory.' \
  'Project Cedar uses the Cedar Help Desk at extension 8426.' \
  > /tmp/knowledgedrop-e2e/cedar-directory.txt
: > /tmp/knowledgedrop-e2e/empty.txt
printf ' \n\t\n' > /tmp/knowledgedrop-e2e/whitespace.txt
```

The portal uses one service client/token per company. Analyst IDs/JWTs distinguish portal accounts; analysts intentionally share that company's service documents. Use separate browser profiles (or a private window) to avoid sharing login state. For the multi-machine check, open `http://<portal-host>:3000` from the second machine, with that port reachable.

### Run in order

All service paths in the table are relative to `/knowledgeDrop`. Run service operations through the portal; DevTools is for observing the resulting requests.

| Done | ID / action and exact input | Expected outcome |
|---|---|---|
| [ ] | E01 — As admin, **knowledgeDrop setup → Register a new client**, name `Harborline E2E`. Record the returned client ID privately. | `POST /client/register` returns 201 with a new `clientId` and nonempty `clientToken`; Setup displays the client and saves it. Library is empty for this new tenant. |
| [ ] | E02 — Click **Check service health**. | `GET /health` under the API prefix returns 200 with `status: up` and `elasticsearch: up`; Setup displays both. This verifies portal wiring only: the dependency-health implementation is a known stub. |
| [ ] | E03 — Sign out; sign in as analyst A. In Ask, use `What does Project Juniper reimburse?`, Sources to use `5`, before uploading anything. | `POST /ask` returns 409. Portal displays the error and History records the failed attempt. No answer or citations are fabricated. |
| [ ] | E04 — Upload `juniper-policy.txt` and `cedar-directory.txt` using **Upload → Choose files**. Stay on Upload while it polls. | Each `POST /document/create` returns 202 and a distinct document ID. Subsequent `GET /document/list` calls show both becoming `ready`; no owner-recording error appears. Record IDs for replacement checks. A fast run may skip visibly displaying the processing state. |
| [ ] | E05 — Open Library. Set Status to **Ready**, then **Failed**, then **All**. | Ready lists both files; Failed lists neither; All lists both, with owner E2E Analyst A. Requests use `limit=25`, `offset=0`, and the selected status where applicable. |
| [ ] | E06 — Click **Download** for `juniper-policy.txt`. Compare downloaded bytes with the original using `cmp /tmp/knowledgedrop-e2e/juniper-policy.txt <downloaded-path>` (substitute the actual path). | `GET /document/read?documentName=juniper-policy.txt` returns 200; `cmp` exits 0 with no output. Download is the original file, not extracted text or JSON. |
| [ ] | E07 — Ask `How many dollars does Project Juniper reimburse for an approved taxi claim?`, Sources to use `1`. | `POST /ask` body has that question and `k:1`; response is 200. Answer states **73 dollars** and citations include `juniper-policy.txt` with its current ID and a supporting snippet. **Download source** retrieves the same original bytes as E06. |
| [ ] | E08 — Ask `How many days do I have to submit a Project Juniper receipt?`, Sources to use `10`. Click **Save answer**, note `Juniper E2E receipt deadline`, then **Save**. | Request has `k:10`; 200 answer states **12 days** with the Juniper source. History contains the answer; Saved contains it with the note. Portal DB requests succeed without a history/bookmark warning. |
| [ ] | E09 — Ask `What is the name of Project Juniper's chief astronomer?` with Sources to use `5`. Then enter only spaces in the question box. | The first request returns 200, answer `The answer was not found in your documents.`, and empty citations. The whitespace-only input disables Ask and sends no request. If the model invents an answer, record FAIL. |
| [ ] | E10 — In Library, open Juniper **Summary**, first **Short**, then **Detailed**. Close/reopen it; if cached, click **Regenerate**. | Each uncached length and Regenerate issues `POST /summarize` for the current document ID, returns 200 with nonempty `summary` and `chunksUsed > 0`. Summary agrees with the 73-dollar/12-day policy and introduces no contradictory facts. Reopening a cached length displays the saved summary without a new summarize request; that cache hit alone is not an E2E service test. |
| [ ] | E11 — Keep A signed in. On a second machine/browser session sign in as B. A asks the 73-dollar question while B asks `What extension does the Cedar Help Desk use?`, both with `k=5`. | Both requests return 200 with their respective facts (73 and **8426**) and supporting files. Both sessions see the shared library. B's History/Saved does not show A's questions or bookmark; A's History does not show B's question. Both use the same company service token, distinct portal identities. |
| [ ] | E12 — After both uploads are ready, stop and restart **only the Java service process**, preserving Docker volumes and `data/files`. Reload both sessions; sign in again if needed. Open Library, History and Saved; ask the Juniper reimbursement question again and download Juniper. | Same service client/document IDs and files persist. A's history/bookmark persist. Fresh ask returns 73 with citations; fresh download remains byte-identical. Record a failure if data only survived in browser memory. |
| [ ] | E13 — Upload `empty.txt`, then `whitespace.txt` as A. | Empty file: create returns 400, Upload shows an error, no active document is created. Whitespace file: create returns 202, then polling shows `failed`. Library Failed filter shows whitespace; its Summary button is disabled. |
| [ ] | E14 — Replace the Juniper fixture locally using the command below, then upload **the same filename** again as A. Wait for ready, refresh B's Library, then ask the reimbursement question again. | Create returns 202 with a **new document ID**. Only one active Juniper row exists. Download now matches the replacement; the fresh answer states **91 dollars**, cites the new ID and does not cite the old ID. Opening Summary uses the new ID rather than the old cached summary. Existing saved/history answers remain historical snapshots and are not expected to rewrite themselves. |
| [ ] | E15 — As admin in Setup, privately retain the current ID/token, then use **Use an existing client** with the same ID and token `invalid-e2e-token`. Sign out/in as A and refresh Library. Restore the original token as admin, then sign out/in as A again. | With invalid token, list returns 401 and Library shows an error. After restoration, list returns 200 and the documents are available. Health may still report up because it is public; do not treat that as valid authentication. |
| [ ] | E16 — As A, delete `juniper-policy.txt` from Library and confirm. Refresh B's Library. Attempt **Download source** on A's previously saved Juniper answer. | Delete returns 200, Juniper disappears from both libraries. The old citation's download returns 404 and shows an error. Old saved text remains historical; it does not imply the deleted source is available. |
| [ ] | E17 — Delete Cedar and whitespace through Library. Ask the Juniper reimbursement question again. | Deletions return 200; All/Ready/Failed filters show no documents. Fresh ask returns 409 because this disposable tenant has no ready documents. No deleted source is used. |

Replacement command for E14 (run only when you reach that step):

```bash
printf '%s\n' 'Harborline E2E policy: Project Juniper.' \
  'Project Juniper reimburses exactly 91 dollars for an approved taxi claim.' \
  'Submit the receipt within 12 days to the Juniper Claims Desk.' \
  > /tmp/knowledgedrop-e2e/juniper-policy.txt
```

### Cleanup, reruns and evidence

Delete only this run's documents as above. Remove test history/bookmarks through the portal if desired. If retiring the disposable service client entirely, use the documented `DELETE /client/delete` API with its own ID/token after all tests; the portal does not expose that operation. Do not delete a shared client. Restore any prior test-portal configuration and sign out both sessions. Do not wipe database volumes as part of this checklist. Before rerunning, restore the fixtures using the preparation block and register a fresh service client in the dedicated test portal; old history entries can be distinguished by timestamp.

For each run, copy the following into a dated result file under `reports/e2e/` and link the completed evidence here. **No complete E01–E17 run is included yet; the screenshots below document selected scenarios.** Never check a case off merely because the automated suite passed.

```text
Run date/time and tester:
Git commit / dirty changes:
Deployed service revision (if different):
Service origin / portal URL:
Browsers and machines used:
LLM model and dependency configuration (no secrets):
Case ID | PASS / FAIL / BLOCKED | Actual HTTP status and observed outcome | Evidence / issue
E01     |                     |                                        |
... include every case through E17 ...
Cleanup completed / remaining test data:
```

This covers every service endpoint used by the portal: registration, health, create, list, read, delete, ask and summarize. The separate similarity and client-deletion endpoints require service API tests; they are not portal workflows. Compare and eval have disabled route mappings.

### Client/service E2E screenshots

These user-supplied screenshots show selected manual scenarios in the deployed Harborline portal. They use the existing policy library rather than the Juniper/Cedar fixtures above. Captions describe the visible inputs and results; the images do not record HTTP statuses or establish a complete E01–E17 checklist pass.

<!-- E2E: portal sign-in form with a masked password. -->
![Portal login page with a username entered and password masked](reports/e2e/login.png)

**Portal login:** The sign-in page accepts an analyst username and password, with the password masked. This shows the login step used before accessing the portal workflows; the image captures the form before sign-in, not the authentication result.

<!-- E2E: administrator prepares an analyst account and selects its role. -->
![Administrator creating an analyst account with username, display name, department and role](reports/e2e/user-creation.png)

**User creation:** The administrator fills in username `Joe1`, display name `Joe Smith`, department `Accounting`, and a masked temporary password. The role selector offers **Analyst** and **Administrator**, with **Analyst** selected. This demonstrates the account-creation form used to prepare separate portal users; the screenshot precedes clicking **Create account** and does not show a completed creation. These are portal accounts, separate from the company's knowledgeDrop service client.

<!-- E2E: question input and source-count selection before submission. -->
![Ask form with the 340B claims question and five sources selected](reports/e2e/ask-question.png)

**Question submission:** The user enters “What are the submission requirements for 340B claims?” with **Sources to use: 5**. This shows the portal inputs for the question-answering workflow exercised in E07/E08; the resulting answer is shown next.

<!-- E2E: returned answer, numbered citations and source excerpts. -->
![Answer to the 340B question with numbered citations and policy excerpts](reports/e2e/ask-answer-sources.png)

**Answer with sources:** The portal displays an answer with `[1]` and `[2]` citations, excerpts from `340b-claims-policy.md`, and **Download source** links. This demonstrates rendering the service's answer and supporting citations. The screenshot shows the download controls, not a verified file download.

<!-- E2E: no-answer response for a question outside the document library. -->
![Weather question returning no answer and no relevant internal documentation](reports/e2e/ask-no-answer.png)

**No answer in the documents:** Asking “test tell me the weather” displays “The answer was not found in your documents.” and “No relevant internal documentation found.” This demonstrates the no-answer behavior covered by E09, using a different question.

<!-- E2E: library state and visible confirmation after document deletion. -->
![Document library showing Ready documents and confirmation that test.txt was deleted](reports/e2e/library-deletion.png)

**Document listing and deletion:** The library displays documents with **Ready** status and the confirmation `Deleted “test.txt”.` This demonstrates the visible listing and deletion outcomes relevant to E05/E16. Cross-session removal and subsequent download rejection require the separate checklist checks.

## Tech Stack

- **Language and framework:** Java 17, Spring Boot
- **Datastores:** PostgreSQL (service records), Elasticsearch (semantic vector store and keyword search)
- **Embeddings:** `all-MiniLM-L6-v2` (384 dimensions, open source) from a local sentence-transformers service, so no API key or per-call cost
- **LLM:** Gemini Flash (free tier is enough for development) behind the `LlmClient` interface; the API key lives in `.env` only
- **Local infrastructure:** Docker Compose
- **Data format:** JSON

## Local Development

Requires JDK 17 (newer JDKs break PMD) and Docker Desktop. No Maven install needed; use the wrapper.

```bash
docker compose up -d --wait  # PostgreSQL, Elasticsearch, embedding service
./mvnw verify            # compile, test, JaCoCo report and minimum, Checkstyle, PMD (all enforced)
./mvnw spring-boot:run   # start on http://localhost:8080
docker compose down      # stop the datastores (add -v to wipe their data)
```

Defaults match `src/main/resources/application.yml`. Tests default to in-memory H2 (`application-test.yml`); the same suite can also be run manually on an isolated PostgreSQL database (see the integration guide). Retrieval integration tests need Elasticsearch and the embedding service running, so run `docker compose up -d` before `./mvnw verify`.

If `./mvnw` says permission denied, run `chmod +x mvnw`.

### Configuration

Settings and secrets live in a local `.env` file, which is gitignored. Copy the template and edit it:

```bash
cp .env.example .env
```

Spring loads `.env` on startup (`spring.config.import`) and Docker Compose reads it too, so one file drives both. A missing `.env` is fine: every value has a local default.

| Variable | Used for |
|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL (also the Postgres container's credentials) |
| `ELASTICSEARCH_URIS` | Elasticsearch |
| `EMBEDDING_BASE_URL`, `EMBEDDING_MODEL`, `EMBEDDING_DIMENSION` | Embedding service |
| `LLM_PROVIDER`, `LLM_API_KEY`, `LLM_MODEL` | Hosted LLM |

Never commit `.env`. Add new variables to `.env.example` with a safe placeholder.

### Try it

```bash
curl -s -X POST localhost:8080/knowledgeDrop/client/register \
  -H 'Content-Type: application/json' \
  -d '{"name":"billing-system"}'
# => {"clientId":"...","clientToken":"..."}   (token is shown once)

TOKEN=<clientToken>
curl -s localhost:8080/knowledgeDrop/document/list -H "Authorization: Bearer $TOKEN"

# list: filter by status and paginate (the 2nd page of 10 ready documents)
curl -s -G localhost:8080/knowledgeDrop/document/list -H "Authorization: Bearer $TOKEN" \
  --data-urlencode 'status=ready' --data-urlencode 'limit=10' --data-urlencode 'offset=10'
# => [{"documentId":"...","filename":"policy.pdf","type":"application/pdf","uploadTime":"...","status":"ready"}]

# create: a single file part; the document name is the file's name (policy.pdf)
curl -s -X POST localhost:8080/knowledgeDrop/document/create -H "Authorization: Bearer $TOKEN" \
  -F 'file=@policy.pdf;type=application/pdf'

# read: returns the file itself, so save it to disk with -o
curl -s -G localhost:8080/knowledgeDrop/document/read -H "Authorization: Bearer $TOKEN" \
  --data-urlencode 'documentName=policy.pdf' -o policy-downloaded.pdf
```

`create` uses `multipart/form-data` with a binary `file` part. The document name is the file's original filename, and the MIME type is the file's content type as sent by the client. Original files are stored at `{storageDir}/{clientId}/{fileName}` (default `./data/files`). Uploading again with the same filename soft-deletes the earlier document and creates a new one with a new document ID.

### Implementation status

The table reflects the current source, not a guarantee about a previously deployed revision. Some comments and disabled `EndpointTodoTests` still describe earlier iterations; they must not be used as evidence of current behavior.

| Endpoint/component | Current status | Implementation |
|---|---|---|
| `POST client/register` | Built: returns 201 and credentials | `ClientService.register` |
| `POST document/create` | Built: storage, same-name replacement with new ID, async ingestion; returns 202 | `DocumentService.create` |
| `GET document/read` | Built: original-file download with integrity check | `DocumentService.read` |
| `DELETE document/delete` | Built: soft deletion and async index cleanup; returns 200 | `DocumentService.delete` |
| `GET document/list` | Built: status filter and pagination | `DocumentService.list` |
| `DELETE client/delete` | Built: soft deletion and token invalidation; scheduled chunk cleanup, files retained | `ClientService.delete`, `ChunkCleanupJob` |
| `GET /health` | Built: application liveness only | `HealthController.liveness` |
| `GET /knowledgeDrop/health` | Stub: always reports up; no dependency probe | `HealthService.check` |
| Ingestion and chunk cleanup | Built: Tika, chunking, embeddings, indexes, status; scheduled retry/stuck-ingestion cleanup | `IngestionService`, `ChunkCleanupJob` |
| `POST ask` | Built: hybrid retrieval and LLM answer with citations | `AskService.ask` |
| `POST similarity` | Built: vector, keyword or hybrid document ranking | `AskService.similarity` |
| `POST summarize` | Built: sequential map/reduce over chunks | `SummarizationService.summarize` |
| Keyword, vector, hybrid retrieval and RRF | Built and wired into ingestion/ask/similarity | `retrieval/` package |

### Code layout

```
src/main/java/dev/coms4156/knowledgedrop/
  api/          controllers (wiring, params, status codes) + api/dto request/response records
  service/      business logic, ingestion and scheduled cleanup
  retrieval/    VectorStore, KeywordIndex, EmbeddingClient, LlmClient, RrfMerger, RetrievalService
  model/        JPA entities (ClientRecord, DocumentRecord) and enums
  repository/   Spring Data JPA repositories (always scoped to the owning client)
  security/     AuthInterceptor (Bearer token -> client), TokenUtils (generate + SHA-256 hash)
  exception/    ApiException, ErrorResponse, GlobalExceptionHandler
  config/       WebConfig (auth on /knowledgeDrop/**), AsyncConfig, KnowledgeDropProperties
```

Adding an endpoint: fill in the service method (the controller, DTOs, auth, and error handling are already wired). `ClientService.register` plus `ClientServiceTest` and `ApiAuthIntegrationTest` show the pattern.

## Test partitions, integrations and CI evidence

The [equivalence partition and boundary matrix](docs/testing/partitions.md) maps supported endpoints and major units to exact executable test methods, including invalid inputs, boundaries, state transitions and known gaps.

The [class/integration and CI guide](docs/testing/integrations.md) identifies real collaborators versus doubles, explains reuse of the same suite on H2 and PostgreSQL, and gives reproduction commands. CI retains the original single-job Maven/JaCoCo workflow: H2 with real Elasticsearch and embedding services, plus filesystem and loopback HTTP integration tests. It uploads the existing `jacoco-report` artifact and a separate `verification-reports` artifact containing Surefire, Checkstyle and PMD reports. PostgreSQL verification is a documented manual run, not a second CI job.

A remote run of the changed workflow and a tagged-release report still require committing/pushing this work. Hosted Gemini checks are manual: set `LLM_API_KEY` and `LLM_MODEL` in the local environment and follow the integration guide. No hosted-provider run is claimed without that evidence.

AI disclosure for this update: OpenAI Codex responded to “can you do number 2 and 5?” by authoring the test matrix, integration guide, marked tests, test database configuration, CI workflow. Added cases cover API name/size/limit boundaries, document lifecycle and tenant isolation, summarize validation, real file storage, embedding batches, cleanup cutoff equality, real HTTP retry behavior, and PostgreSQL committed reads. Exact token usage is unavailable.

## Development Tools

| Category | Tool |
|---|---|
| Continuous integration | GitHub Actions (`.github/workflows/ci.yml`) |
| Build and dependency manager | Maven (Maven Wrapper) |
| Unit testing | JUnit 5 (Spring Boot Starter Test), MockMvc |
| API testing over the network | Postman, curl |
| Mocking | Mockito (Spring Boot Starter Test) |
| Test coverage | JaCoCo (`target/site/jacoco/index.html`) |
| Style checker | Checkstyle (Google Java Style) |
| Static analysis | PMD |
| Local infrastructure | Docker Compose |
| Project management | Jira Kanban board |
| IDE | Visual Studio Code |

### Quality gates

Checkstyle, PMD, and JaCoCo are enforced: `./mvnw verify` (and CI) fails on any Checkstyle or PMD violation, when overall service branch coverage or the `dev.coms4156.knowledgedrop.api` package branch coverage is below **80%**, or when line coverage is below 50%. JaCoCo measures all compiled service classes without coverage exclusions. The settings live in `pom.xml` `<properties>`:

```xml
<quality.failOnViolation>true</quality.failOnViolation>
<quality.checkstyle.severity>warning</quality.checkstyle.severity>
<jacoco.line.coverage.min>0.50</jacoco.line.coverage.min>
<jacoco.branch.coverage.min>0.80</jacoco.branch.coverage.min>
<jacoco.api.branch.coverage.min>0.80</jacoco.api.branch.coverage.min>
```

Coverage is a ratchet: do not lower these minimums as features and tests land. Each feature PR includes its own tests.

Reproduce the full verification run (Java 17 and Docker required):

```bash
docker compose up -d --wait elasticsearch embedding
./mvnw -B -ntp clean verify
```

The test profile defaults to H2; manual PostgreSQL runs reuse the same suite using the dedicated TEST_DB_* settings described in the integration guide. Both variants use real local Elasticsearch and embedding services for their integration tests. Live Gemini tests require an API key and are skipped when none is configured. Disabled placeholder and known-bug tests also remain skipped; they do not count as executed coverage. Open `target/site/jacoco/index.html` after verification to inspect covered and missed branches. The single CI job runs the same `verify` gates and uploads coverage, test and quality reports.

**Verified December 8, 2026:** `clean verify` passed with **91.57% overall branch coverage (456/498 branches)**, **100% API-package branch coverage (10/10 branches)**, and **94.44% overall line coverage (1,257/1,331 lines)**. The PostgreSQL run reported 659 test cases: 618 executed, 41 skipped, zero failures, and zero errors. The H2 run also passed: 617 executed and 42 skipped (the extra skip is the PostgreSQL-only persistence test). Checkstyle reported zero violations and PMD passed in both runs. This is a local verification snapshot, not a tagged-release or GitHub Actions report. JaCoCo's HTML view truncates the overall branch percentage to 91%; the XML counters give the precise value above.

![JaCoCo report showing 100% API-package and 91% overall branch coverage, above both enforced 80% minimums](reports/coverage/branch-coverage-2026-12-08.png)

Supporting coverage evidence: [JaCoCo XML](reports/coverage/jacoco.xml) and the screenshot above. Maven generates test and quality reports under `target/` when verification runs.

The coverage follow-up used OpenAI Codex to configure the gate and add marked regression cases to the existing `AskServiceRetrievalTest` and `RetrievalServiceReadinessTest` fixtures and create `ControllerBranchTest`. The request was: “enforce the 80% branch coverage, run it and make sure it all works, then take a screen shot of the branch coverage and put it in the readme too”. These tests cover missing/blank inputs and model output, inclusive result limits, malformed citation markers, document eligibility changes during retrieval, and invalid candidate-pool boundaries. The follow-up request asked to raise API-package coverage above 80% and refresh this evidence. `ControllerBranchTest` adds HTTP-level checks for download media-type fallback, missing/blank document names, and healthy/unhealthy status mapping, using real controllers with mocked services. Exact token usage for this session is unavailable and is not estimated here.

## Retrieval Metrics

`MetricsCalculator` (in `retrieval/`) scores a ranked result list against the documents labeled relevant for a question. It is a pure class with no Spring or datastore dependencies, and is retained as a tested standalone utility; there is no public `/eval` endpoint.

| Metric | Definition |
|---|---|
| recall@k | relevant documents found in the top k / total relevant documents |
| MRR | mean over questions of 1 / (rank of the first relevant result), 0 if none is found |

Ranks start at 1 and follow the list exactly as given, so pass document IDs to get document-level ranks. A relevant document counts once for recall even if it appears several times. Empty results, a question with no relevant documents, and no questions at all return 0.0 instead of failing. A k larger than the list uses the whole list, and k must be positive.

Example: with relevant = {A}, the results [X, Y, A] give recall@2 = 0, recall@3 = 1 and reciprocal rank 1/3.
## Design decisions

- **Empty retrieval results are successful responses.** A valid, authenticated similarity request
  returns HTTP 200 with `{"results":[]}` when the caller has no ready, non-deleted documents
  or no eligible matches. This applies to vector, keyword, and hybrid modes and deliberately
  replaces the original TODO requiring an error. An empty collection is a normal search outcome;
  clients should be able to use the same response shape for empty and populated collections.
- **Ask distinguishes "no documents" from "no answer".** A client with no ready, non-deleted
  documents gets HTTP 409 with a reason, because there is nothing to answer from. A client with
  ready documents whose question matches nothing, or whose matches do not contain the answer,
  gets HTTP 200 with "The answer was not found in your documents." and an empty `citations`
  list. The LLM is told to answer only from the numbered chunks and cite them as `[n]`; only the
  cited chunks are returned as citations (all retrieved chunks if the answer cites none), and the
  answer's markers are renumbered to their positions in that list, so `[n]` in the answer always
  means the n-th citation.
## Design Assumptions

- Spring Boot 4.1 on Java 17; package `dev.coms4156.knowledgedrop`.
- Records (clients, documents) in PostgreSQL via JPA; `ddl-auto: update` for dev, so add Flyway (or similar) migrations before a real deployment. Original uploads go under `./data/files`.
- Disabled compare/eval routes are absent from the API; requests with a valid bearer token return 404.

## LLM client

`GeminiLlmClient` calls Gemini Flash (free tier) through the Gemini REST API. Put `LLM_API_KEY` and
`LLM_MODEL` in `.env`; the key is sent in a header and never logged. Without a key, LLM calls fail
with HTTP 503. Provider errors, timeouts and rate limits return HTTP 502 (one retry on 429 and 503).

The free tier may use prompts to improve Google products, so do not send sensitive documents
through `ask` or `summarize`.

Two tests call the real API and run only when the key is in your shell environment (a key that is only in `.env` does not enable them, but `AskLiveTest` can still run with a key from `.env`):

```bash
set -a; . ./.env; set +a
./mvnw -Dtest=GeminiLlmClientLiveTest test
docker compose up -d   # SummarizeLiveTest also needs Elasticsearch and the embedding service
./mvnw -Dtest=SummarizeLiveTest test
```

`AskLiveTest` checks that the model follows the ask prompt: it answers only from the given
excerpts, cites them as `[n]`, and replies with the exact not-found sentence when the excerpts
lack the answer. It reads the key from `.env` and is skipped without one. Its prompt tests need only
the key; its end-to-end test also needs Elasticsearch and the embedding service (5 Gemini calls):

```bash
docker compose up -d
./mvnw -Dtest=AskLiveTest test
```

## Embedding service

Embeddings come from a local sentence-transformers service (`embedding-service/`, model
all-MiniLM-L6-v2, 384 dimensions). `docker compose up -d` builds and starts it on
http://localhost:5001. The first build downloads PyTorch and the model, so allow a few minutes.

```bash
curl -s localhost:5001/health
curl -s -X POST localhost:5001/embed -H 'Content-Type: application/json' \
  -d '{"texts": ["How do I cancel my subscription?"]}'
```

The Java side is `SentenceTransformersEmbeddingClient`. Its integration and end-to-end tests need
this service and Elasticsearch running. Changing `EMBEDDING_MODEL` needs a matching
`EMBEDDING_DIMENSION`, a rebuild (`docker compose up -d --build embedding`), and re-embedding every
chunk into a fresh `kd-vectors` index.

## Team

- Daniel Krasner (dk3460)
- Patrick Salsbury (prs2153)
- Ishan Akhouri (ia2659)
