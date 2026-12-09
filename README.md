# KnowledgeDrop

KnowledgeDrop is a REST API that works like a drop box for knowledge. The proposed service lets client programs upload documents (PDF, text, images), indexes them for semantic and keyword retrieval, answers questions with citations, summarizes documents, and finds similar documents. It also includes proposed tooling to compare and evaluate retrieval strategies. The first iteration implements the subset described below.

## AI Disclosure

#### Models used
- Codex (OpenAI)
- Claude (Anthropic)

### Token usage
- Estimated token usage: 40m per person (monthly plan)

#### AI contributions
Our team used various AI models throughout development to assist with creating the initial project structure, implementing features, debugging code, reviewing changes, generating and refining tests, and improving code readability. AI also supported documentation, including API descriptions, architecture and database diagrams, README updates, setup instructions, and explanations of implemented functionality and known limitations.
Prompts generally involved translating requirements into code, explaining implementation choices, investigating errors, suggesting fixes, identifying edge cases, generating tests, and revising documentation to match the project’s behavior. Specific prompt histories and token usage totals were not recorded in this disclosure.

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

## First Iteration MVP

The service stores documents, ingests them into Elasticsearch (text extraction, chunking, embeddings, BM25), and answers questions, finds similar documents, and summarizes documents over that index. Comparison and evaluation of retrieval modes are still to do, and the health check is a stub. This section and the implementation-status table identify what is available now; the API reference also describes the endpoints that are not built yet.

### Implemented scope

All paths below are relative to `/knowledgeDrop`.

| Endpoint | Available behavior |
|---|---|
| `POST /client/register` | Registers a client and returns its ID and bearer token. |
| `DELETE /client/delete` | Soft-deletes the authenticated client and its document records; subsequent requests with that token return HTTP 401. Files and Elasticsearch data are retained. |
| `POST /document/create` | Stores the original file and its metadata, returns HTTP 202 with status `processing`, and ingests the document in the background until it is `ready` (or `failed`). Uploading an existing name replaces that document. |
| `GET /document/read` | Returns the caller's stored original file by name, checking its content hash before streaming. Does not require ingestion to finish. |
| `GET /document/list` | Lists the caller's non-deleted document metadata, with status filtering and pagination. |
| `DELETE /document/delete` | Soft-deletes the document by name and removes its chunks from Elasticsearch. Returns HTTP 200. |
| `POST /ask` | Answers a question from the caller's `ready` documents with hybrid retrieval and an LLM, with citations. |
| `POST /similarity` | Returns the caller's documents most similar to a text, by vector, keyword, or hybrid retrieval. |
| `POST /summarize` | Summarizes one `ready` document (`short` or `detailed`). |

Protected endpoints require the token returned by registration. Register first, upload a file, wait until `document/list` shows it `ready`, then ask, search, or summarize. Delete the client only after completing other calls with its token. `ask` and `summarize` need `LLM_API_KEY` (see **LLM client**).

### Deferred features and known limitations

- **Comparison and evaluation are not built.** `POST /compare` and `POST /eval` return HTTP 501. `MetricsCalculator` (recall@k and MRR) is built and tested for `eval` to use.
- **The health check is a stub.** `GET /health` always reports Elasticsearch as up without pinging it.
- **Chunk cleanup can lag.** Deleting or replacing a document removes its chunks right away, but if Elasticsearch is down at that moment the failure is only logged. A scheduled job (see **Conventions**) purges leftover chunks later, so stale chunks may stay in the index until its next successful run. Retrieval checks each chunk's document against the database, so they are never returned.
- **Summarizing long documents can be slow.** `POST /knowledgeDrop/summarize` is built. A document whose text exceeds one LLM context (about 100,000 characters) is summarized with several LLM calls (map, then reduce) that run one after another to stay within free-tier rate limits, so the request can take long enough to hit a client or proxy timeout. Raise the client timeout when summarizing long documents.

### Deployed instance

The service is deployed at `http://130.211.46.32:80/knowledgeDrop`. A live demo client is already registered:

- `clientId`: `6c1a72d1-989e-4040-8799-a925feee606d`
- `clientToken`: `EXy4j2AWdaITNsDt0Ec517kkC5N8uuQrMGp76OK9mr8`

These single-line commands work in Windows cmd (and in bash). Run the upload from the directory containing `test.txt`.

```
curl -i -X POST "http://130.211.46.32:80/knowledgeDrop/document/create" -H "Authorization: Bearer EXy4j2AWdaITNsDt0Ec517kkC5N8uuQrMGp76OK9mr8" -F "file=@test.txt;type=text/plain"
curl -i "http://130.211.46.32:80/knowledgeDrop/document/list" -H "Authorization: Bearer EXy4j2AWdaITNsDt0Ec517kkC5N8uuQrMGp76OK9mr8"
curl -i -G "http://130.211.46.32:80/knowledgeDrop/document/read" -H "Authorization: Bearer EXy4j2AWdaITNsDt0Ec517kkC5N8uuQrMGp76OK9mr8" --data-urlencode "documentName=test.txt"
```

Do not call the delete endpoints with the demo client; `client/delete` permanently invalidates its token. To try deletion, register a throwaway client and use the `clientId` and `clientToken` from the registration response:

```
curl -i -X POST "http://130.211.46.32:80/knowledgeDrop/client/register" -H "Content-Type: application/json" -d "{\"name\":\"delete-demo\"}"
curl -i -X POST "http://130.211.46.32:80/knowledgeDrop/document/create" -H "Authorization: Bearer NEW_CLIENT_TOKEN" -F "file=@test.txt;type=text/plain"
curl -i -X DELETE "http://130.211.46.32:80/knowledgeDrop/document/delete?documentName=test.txt" -H "Authorization: Bearer NEW_CLIENT_TOKEN"
curl -i -X DELETE "http://130.211.46.32:80/knowledgeDrop/client/delete" -H "Authorization: Bearer NEW_CLIENT_TOKEN" -H "Content-Type: application/json" -d "{\"clientId\":\"NEW_CLIENT_ID\"}"
curl -i "http://130.211.46.32:80/knowledgeDrop/document/list" -H "Authorization: Bearer NEW_CLIENT_TOKEN"
```

Registration returns HTTP 201, the upload HTTP 202, and document deletion HTTP 200. Client deletion returns HTTP 200, and the final list returns HTTP 401 because the client has been deleted.

### Demonstrating the implemented workflow

Follow **Local Development** below to start the dependencies and application. These commands use a fresh client so the filename is new. Copy `clientToken` and `clientId` from the registration response into the indicated variables.

```bash
BASE=http://localhost:8080/knowledgeDrop
curl -i -X POST "$BASE/client/register" \
  -H 'Content-Type: application/json' -d '{"name":"iteration-one-demo"}'
# Expected: 201, with clientId and clientToken.

TOKEN='paste-clientToken-here'
CLIENT_ID='paste-clientId-here'
printf 'First iteration document.\n' > /tmp/knowledgedrop-demo.txt
curl -i -X POST "$BASE/document/create" \
  -H "Authorization: Bearer $TOKEN" \
  -F 'file=@/tmp/knowledgedrop-demo.txt;type=text/plain'
# Expected: 202, with documentId and status processing (ingestion runs in the background).

curl -i "$BASE/document/list" -H "Authorization: Bearer $TOKEN"
# Expected: 200, with the uploaded document's metadata; status becomes ready after ingestion.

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

[Full Checkstyle XML report](reports/style/checkstyle-result.xml)
— zero violations.

## Why Hybrid Retrieval

Vector search is strong at meaning (for example, "How do I cancel?" matching a termination policy) but weak at exact terms such as error codes, IDs, and names. Keyword search (Elasticsearch BM25) is the opposite. KnowledgeDrop runs both inside Elasticsearch (semantic vector search over `dense_vector` embeddings, plus BM25 over the chunk text) and merges the result lists with Reciprocal Rank Fusion (RRF), which retrieves better than either method alone. The `compare` and `eval` endpoints measure that claim with real numbers.

## Architecture

```mermaid
flowchart TB
    C[Client program] -->|REST + JSON<br/>Bearer token| API[Spring Boot API]

    API -->|create| Ingest
    API -->|registerClient / read / list| REC
    API -->|delete / deleteClient| Stores
    API -.->|health<br/>pings Elasticsearch| Stores
    API -.->|ask / compare / eval<br/>similarity: selectable mode| Retrieval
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
        varchar active_key UK "Derived; ownerId/name while not deleted, null once deleted; up to 320 characters"
        timestamptz chunks_purged_at "Optional; when the cleanup job removed this document's chunks"
    }
```

- **Keys and ownership:** `PK` = primary key; `UK` = unique column. The ownership relationship is logical: `owner_id` has no declared foreign key or cascading deletion.
- **Document names:** `(owner_id, name)` is unique among non-deleted documents. The database enforces this through the unique `active_key` column (constraint `uk_documents_active_owner_name`) rather than a plain unique constraint on `(owner_id, name)`, which would block re-uploading a deleted name.
- **`active_key`:** derived by `DocumentRecord`, never set directly. It holds `ownerId/name` while `deleted_at` is null and becomes null when the document is soft-deleted. Unique constraints allow multiple nulls, so any number of deleted documents may share a name. Clearing `deleted_at` claims the name again and fails at save time if another non-deleted document already holds it.
- **Soft deletion:** `deleted_at IS NULL` identifies non-deleted records. Queries must apply this filter explicitly; ingestion `status` is independent. `DocumentRecord.setDeletedAt` keeps `active_key` in sync.
- **Content metadata:** `file_bytes` and `content_hash` are computed by `DocumentService` at upload and validated by the `DocumentRecord` constructor (size must not be negative; hash must be 40 lowercase hex characters). `document/read` recomputes the stored file's SHA-1 and fails with HTTP 500 if it does not match `content_hash`.
- **Status lifecycle:** a new record starts as `PROCESSING`. `markReady` and `markProcessing` clear `failure_reason`; `markFailed` stores the reason, truncated to 1000 characters.
- **`chunks_purged_at`:** set by `ChunkCleanupJob` once it has removed a deleted or failed document's chunks from Elasticsearch, so the purge is not repeated. Null for every other document.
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
- **Chunk cleanup:** `ChunkCleanupJob` runs on a schedule as a safety net for chunk removal that was lost (the server stopped mid-ingestion, a queued delete was dropped on restart, or Elasticsearch was down at delete time). Each run marks documents that have been `processing` longer than `stuck-after` as `failed`, then purges the chunks of up to `batch-size` deleted or failed documents, oldest first, and records each purge in `chunks_purged_at`. It stops at the first Elasticsearch failure and retries on the next run. Settings live under `knowledgedrop.cleanup` in `application.yml`: `cron` (default every 10 minutes; `-` disables it, as the test profile does), `stuck-after` (default `PT2H`, which must be above the longest real ingestion), and `batch-size` (default 100).
- **Errors:** always `{"error": "Not Found", "reason": "..."}`.

## API Reference

All paths are under `/knowledgeDrop`. Document management endpoints are grouped under the `/knowledgeDrop/document` prefix (for example `POST /knowledgeDrop/document/create`). This reference includes intended behavior for unfinished features (`compare`, `eval`, and the `health` check); consult **First Iteration MVP** above for current availability.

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
data are retained. Subsequent requests using the deleted client’s token return HTTP 401.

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
| POST | `/knowledgeDrop/document/create` | Token, file (a multipart `file` part) | Uses the file's original filename as the document name and its content type (for example, `application/pdf` or `text/plain`) as the MIME type. If the client already has a non-deleted document with that name, soft-deletes it and creates the new document in the same transaction; once that commits, removes the old document's chunks and embeddings from Elasticsearch (via `IngestionService.deleteChunks`), so the old document no longer appears in search. Always creates a new document with a new document ID, saves the file to disk (overwriting any earlier file stored under the same client and name), records its SHA-1 hash and size, starts the background ingestion pipeline, and returns HTTP 202 with the new document ID and status `processing`. Returns HTTP 400 for a missing or blank filename or empty content, and HTTP 413 for a file larger than 10 GB. |
| GET | `/knowledgeDrop/document/read` | Token, `documentName` | Looks up the client's non-deleted document with that name. Returns the stored file itself as the raw response body (a Spring `ResponseEntity<InputStreamResource>`, streamed from storage), not a JSON object. The `Content-Type` header is the document's stored MIME type and `Content-Length` is its size in bytes. Before streaming, recomputes the stored file's SHA-1 and returns HTTP 500 if it does not match the hash recorded at upload. Returns HTTP 404 (JSON error body) if there is none (including if it was deleted), or HTTP 400 if `documentName` is missing or blank. Use `document/list` to get a document's ID, type, upload time, and status. |
| DELETE | `/knowledgeDrop/document/delete` | Token, `documentName` | Soft-deletes the client's non-deleted document with that name by setting `deleted_at` on its record, then asks `IngestionService.deleteChunks` to remove its Elasticsearch chunk entries and embeddings so it no longer appears in search. The stored file is kept, and the name can be reused by a later `create`. Returns HTTP 200 with a confirmation message, HTTP 404 if there is none, or HTTP 400 if `documentName` is missing or blank. |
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

### Search Evaluation and Summarization

| Method | Endpoint | Inputs | Behavior |
|---|---|---|---|
| POST | `/knowledgeDrop/compare` | Token, query text, optional `k` (default 5) | Runs the query through vector, keyword, and hybrid (RRF) search. Returns the top `k` chunks per mode with document ID, filename, page, snippet, and score, plus an overlap summary. |
| POST | `/knowledgeDrop/eval` | Token, labeled question set, optional `k` (default 5) | Runs each question through all three modes and computes recall@k and MRR per mode, with a per-question rank breakdown. Errors if labels reference documents the client does not own. |
| POST | `/knowledgeDrop/summarize` | Token, document ID, optional `length` (`short` or `detailed`) | Verifies ownership and that the document is `ready`. For long documents, summarizes groups of chunks first, then combines them into a final summary (map-reduce). Returns summary text, document ID, and number of chunks used. |

### Service Health

| Method | Endpoint | Behavior |
|---|---|---|
| GET | `/knowledgeDrop/health` | No token required. Intended: pings Elasticsearch and returns HTTP 200 if it is reachable, 503 if it is down, with the dependency status. Currently a stub that always reports Elasticsearch as up. |

## Example Client Programs

- **Insurance coverage lookup:** a program in a hospital's billing system that uploads plan documents and payer contracts with `create`, calls `ask` with coverage questions, and attaches the returned citations to the claim record. It uses `list` and `delete` to keep plan documents current.
- **Essay originality checker:** a program in a school's submission system that calls `similarity` on each submitted essay and flags the submission when the top score exceeds a threshold. It then calls `create` to add the accepted essay to the collection. It never calls `ask`.
- **Insurance analyst portal (built, in [`client/`](client/README.md)):** a React app for internal analysts and customer-service staff at a fictional insurer. It calls `ask`, `document/*` and `client/register` through a same-origin proxy. Its own data (accounts, question history, saved answers, document owners) lives in a separate `insurance_portal` schema in the same Postgres, served by PostgREST. It is isolated from the service and runs on its own port (`:3000`).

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
docker compose up -d     # PostgreSQL, Elasticsearch
./mvnw verify            # compile, test, JaCoCo report and minimum, Checkstyle, PMD (all enforced)
./mvnw spring-boot:run   # start on http://localhost:8080
docker compose down      # stop the datastores (add -v to wipe their data)
```

Defaults match `src/main/resources/application.yml`. Tests use in-memory H2 for the database (`application-test.yml`), but the Elasticsearch integration tests need Elasticsearch running, so run `docker compose up -d` before `./mvnw verify`.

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

Endpoint logic that is not built yet is marked with a `TODO:` comment that names the endpoint (for example `TODO: compare: ...`) and returns `501 Not Implemented` (except `health`, whose stub reports up). Every endpoint except `compare`, `eval`, and `health` is built. Find every open item with `grep -rn "TODO:" src/main`. Placeholder tests for each endpoint live, disabled, in `EndpointTodoTests`; move each into a real test class as you build the endpoint.

| Endpoint | Status | Implement in |
|---|---|---|
| `POST client/register` | **Built** | `ClientService.register` |
| `POST document/create` | **Built** (file storage, metadata, background ingestion; same-name replacement removes the old document's chunks after commit) | `DocumentService.create` |
| `GET document/read` | **Built** | `DocumentService.read` |
| `DELETE document/delete` | **Built** (soft-deletes the record and removes its chunks) | `DocumentService.delete` |
| `GET document/list` | **Built** | `DocumentService.list` |
| `DELETE client/delete` | **Built** (client and document record soft-deletion; stored files and index data retained) | `ClientService.delete` |
| `GET health` | To do (stub always reports up) | `HealthService.check` |
| Ingestion pipeline (extract, chunk, embed, index, status) and chunk deletion | **Built** | `IngestionService` |
| Scheduled chunk cleanup (stuck documents, leftover chunks) | **Built** | `ChunkCleanupJob` |
| `POST ask` | **Built** (hybrid retrieval, LLM answer with cited chunks; needs `ready` documents) | `AskService.ask`, `RetrievalService.hybrid` |
| `POST similarity` | **Built** (selectable retrieval mode, best chunk per ready document) | `AskService.similarity`, `RetrievalService.similarity` |
| `POST compare` | To do | `SearchService.compare` |
| `POST eval` | To do (`MetricsCalculator` is built) | `SearchService.eval` |
| `POST summarize` | **Built** (map-reduce over chunks; LLM calls run sequentially) | `SummarizationService.summarize` |
| Keyword index, vector store, and RRF | **Built**, used by `ask` and `similarity` | `ElasticsearchKeywordIndex`, `ElasticsearchVectorStore`, `RrfMerger`, `RetrievalService` |

### Code layout

```
src/main/java/dev/coms4156/knowledgedrop/
  api/          controllers (wiring, params, status codes) + api/dto request/response records
  service/      business logic (including IngestionService and ChunkCleanupJob); stubs carry the TODOs
  retrieval/    VectorStore, KeywordIndex, EmbeddingClient, LlmClient, RrfMerger, RetrievalService,
                MetricsCalculator
  model/        JPA entities (ClientRecord, DocumentRecord) and enums
  repository/   Spring Data JPA repositories (always scoped to the owning client)
  storage/      FileStorage (original uploads on disk)
  security/     AuthInterceptor (Bearer token -> client), TokenUtils (generate + SHA-256 hash)
  exception/    ApiException, ErrorResponse, GlobalExceptionHandler
  config/       WebConfig (auth on /knowledgeDrop/**), AsyncConfig, SchedulingConfig,
                KnowledgeDropProperties
```

Adding an endpoint: fill in the service method (the controller, DTOs, auth, and error handling are already wired). `ClientService.register` plus `ClientServiceTest` and `ApiAuthIntegrationTest` show the pattern.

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

Checkstyle, PMD, and JaCoCo are enforced: `./mvnw verify` (and CI) fails on any Checkstyle or PMD violation, or when line coverage falls below the minimum. The settings live in `pom.xml` `<properties>`:

```xml
<quality.failOnViolation>true</quality.failOnViolation>
<quality.checkstyle.severity>warning</quality.checkstyle.severity>
<jacoco.line.coverage.min>0.50</jacoco.line.coverage.min>
```

Coverage is a ratchet. The minimum starts at the current baseline and is raised as features and tests land, never lowered. The target is 85% or more by project completion. Each feature PR includes its own tests.

## Retrieval Metrics

`MetricsCalculator` (in `retrieval/`) scores a ranked result list against the documents labeled relevant for a question. It is a pure class with no Spring or datastore dependencies, and the `eval` endpoint will use it for every retrieval mode.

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
- **Compare must use the same empty-results contract when implemented.** No ready documents or
  no matches in any mode returns HTTP 200 with
  `{"vector":[],"keyword":[],"hybrid":[],"overlap":[]}`. When only some modes have matches,
  the other modes return empty arrays. Compare is currently a 501 stub; its implementation TODO
  and placeholder tests track this requirement. Invalid requests, authentication failures, and
  retrieval dependency failures remain errors rather than being converted into empty results.

## Design Assumptions

- Spring Boot 4.1 on Java 17; package `dev.coms4156.knowledgedrop`.
- Records (clients, documents) in PostgreSQL via JPA; `ddl-auto: update` for dev, so add Flyway (or similar) migrations before a real deployment. Original uploads go under `./data/files`.
- 501 stubs return the normal JSON error body so the API contract is testable before the logic.

## LLM client

`GeminiLlmClient` calls Gemini Flash (free tier) through the Gemini REST API. Put `LLM_API_KEY` and
`LLM_MODEL` in `.env`; the key is sent in a header and never logged. Without a key, LLM calls fail
with HTTP 503. Provider errors, timeouts and rate limits return HTTP 502 (one retry on 429 and 503).

The free tier may use prompts to improve Google products, so do not send sensitive documents
through `ask` or `summarize`.

Two tests call the real API and run only when the key is in your shell environment (a key that is only in `.env` does not enable them, so `./mvnw verify` stays offline):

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
