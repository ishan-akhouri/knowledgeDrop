# Harborline Health · Analyst Knowledge Portal

A sample **client application** for the knowledgeDrop service. It plays the part of an internal portal at a
fictional health insurer, _Harborline Health_. Analysts and customer-service staff use it to ask questions
about internal documentation, such as "Can you tell me about 340B claims?", and to manage the shared
document library.

> Harborline Health is fictional. The documents in `sample-docs/` are made-up demo content.

This folder is self-contained. It does **not** change the Java service and uses only its existing
endpoints. There is no custom middleware:

```
browser ──► nginx (:3000) ──┬─► /knowledgeDrop/*  knowledgeDrop service (:8080)   [existing REST API]
                            └─► /db/*            PostgREST ──► Postgres schema insurance_portal
                                                              (same Postgres instance as the service)
```

- **knowledgeDrop** stores and searches the documents. The portal registers one knowledgeDrop _client_
  for the whole company, and every analyst uses that client's token.
- **The `insurance_portal` schema** stores the portal's own data: analyst accounts, question history,
  saved answers, who uploaded each document, and the knowledgeDrop token. It sits in the same database as
  the service but in its own schema. Hibernate only manages `public`, so the two never collide.
- **PostgREST** turns that schema into a REST API. Authorization is enforced _in the database_ with roles,
  column grants and row-level security, keyed off a JWT that the `login` function signs.

## Roles

|                                                              | Admin      | Analyst (user) |
| ------------------------------------------------------------ | ---------- | -------------- |
| Ask questions                                                | ✓          | ✓              |
| Question history and saved answers                           | everyone's | **own only**   |
| Browse and download every document                           | ✓          | ✓              |
| Upload and delete documents                                  | ✓          | ✓              |
| See who uploaded each document                               | ✓          | ✓              |
| Register the knowledgeDrop client, view or replace its token | ✓          | –              |
| Create, disable and reset analyst accounts                   | ✓          | –              |

The first admin is created from `PORTAL_ADMIN_USER` and `PORTAL_ADMIN_PASSWORD` in `.env`. That admin then
creates everyone else on the **Analyst accounts** page.

## Known limitations

- **Ask and summaries are implemented.** Uploads must finish ingestion and reach `ready`; the service needs a working `LLM_API_KEY`. Ask returns 409 when there are no ready documents, 503 without an LLM key, and can return 502 for provider failures.
- **Document deletion and replacement are implemented.** Deletion returns 200 and queues index cleanup; same-name uploads return 202 with a new document ID. The portal still has compatibility messages for old servers returning 501; those are not expected successful outcomes against the current service.
- **The health indicator is not a dependency probe.** The service currently reports `up` without checking Elasticsearch. Verify uploads/retrieval separately.
- **The knowledgeDrop token is hidden in the UI, but it is not a secret from analysts.** The browser needs
  it to call the service, so any signed-in analyst could find it in devtools. Only admins can read the
  `settings` table or see the token in the UI. Keeping it fully server-side would need a proxy that injects
  the header. That is out of scope for this demo.
- **Summaries are cached** by document ID and length in `insurance_portal.document_summaries`. Opening a cached summary does not exercise the service; use **Regenerate** to force a new request. Long summaries may hit nginx's 300-second response timeout.
- **Server-mode uploads are limited to 512 MB by nginx**, below the service's 10 GB limit.
- Owner tracking covers uploads made **through the portal**. Documents added another way show "Unknown".

## Demo documents

- `sample-docs/*.md`: five short Markdown policies (340B claims, prior-auth appeals, COB, escalation SOP,
  denial codes).
- `sample-docs/library/`: 20 longer documents in mixed formats (5 PDF, 5 Word, 3 PowerPoint, 3 Excel,
  2 Markdown, 2 text). They include a provider manual chapter, the UM program description, a credentialing
  SOP, a fee schedule, a denial-reason crosswalk, a network adequacy report, and training and QBR decks.
  All of them are fictional.
- To regenerate them, run `python generate.py` in `sample-docs/generate/` after
  `pip install -r requirements.txt`. The content lives in `content.py`.

## Running it locally

Prerequisites: Docker, Node 20+, and the knowledgeDrop service running (see the root README).

1. Start the shared infrastructure and the service from the repo root:

   ```powershell
   docker compose up -d
   ```

   ```powershell
   ./mvnw spring-boot:run
   ```

2. Configure the portal (from `client/`):

   ```bash
   cp .env.example .env
   ```

   In PowerShell, use `Copy-Item .env.example .env`.

   Edit `.env` and change the passwords and `PORTAL_JWT_SECRET`, which must be at least 32 characters.

### Option A: server mode (same host, different ports)

```powershell
docker compose up -d --build
```

Open <http://localhost:3000>. nginx serves the built app and proxies both backends. PostgREST is not
published to the host.

### Option B: dev mode (hot reload)

```powershell
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d db-init postgrest
```

```powershell
npm install
```

```powershell
npm run dev
```

Open <http://localhost:5173>. Vite proxies `/knowledgeDrop` to `:8080` and `/db` to PostgREST on `:3001`.

### First run

1. Sign in with the admin account from `.env`.
2. **knowledgeDrop setup** → _Register client_, named "Harborline Health" by default. The token is saved
   to the portal.
3. **Analyst accounts** → create a few analysts.
4. **Upload** → add the files in `sample-docs/` and wait for each one to reach _ready_.
5. **Ask** → for example "What are the submission requirements for 340B claims?"

Re-running `docker compose up` re-applies `db/init.sql`. The script is idempotent, keeps all data, and
never resets an existing admin's password.

## Connecting to a remote service

Set `KD_API_URL` in `client/.env` to the service origin, **without** `/knowledgeDrop`, for example `http://130.211.46.32:80`. Recreate the web container with `docker compose up -d --build web`. For Vite development, set `KD_API_URL_DEV` to that origin and restart `npm run dev`. Requests still use `/knowledgeDrop/...` through the portal proxy.

The portal also needs its own PostgREST/schema setup. `PG_HOST`, `PG_PORT`, `PG_DB`, and the database credentials configure that connection independently of the service API URL. The supplied Compose setup shares the local PostgreSQL instance with the service. From a second machine, open `http://<portal-host>:3000` with network access to the portal; do not use that machine's `localhost`.

## Multiple sessions and repeatable E2E testing

One configured service client ID/token represents the company and scopes its shared documents. Analysts are distinguished by their portal analyst IDs and JWTs, which scope history and saved answers. Two browser sessions share the company library; they are not separate service tenants. Separate company tenants require separately registered service clients and separately configured portal instances.

Follow the root README's [client/service E2E checklist](../README.md#clientservice-end-to-end-checklist) for exact fixtures, inputs, expected outcomes, two-session checks, persistence, error paths and cleanup. The checklist is a procedure, not a claim that the tests have been run. `npm test` runs mocked unit/component tests and does not replace it.

## Scripts

| Command                           | What it does                    |
| --------------------------------- | ------------------------------- |
| `npm run dev`                     | Vite dev server                 |
| `npm run build`                   | Type-check and build to `dist/` |
| `npm test`                        | Vitest unit and component tests |
| `npm run lint`                    | ESLint                          |
| `npm run format` / `format:check` | Prettier                        |

## Layout

```
db/init.sql            schema, roles, RLS policies, login/JWT and admin RPCs
docker-compose*.yml    db-init (applies init.sql), postgrest, web (nginx)
nginx/                 nginx config template (SPA + proxies)
sample-docs/           fictional insurance documents for the demo
src/api/               knowledgeDrop and PostgREST wrappers + types
src/auth/              session (JWT), context, route guards
src/pages/             Ask, History, Saved, Library, Upload, Account, admin/*
```
