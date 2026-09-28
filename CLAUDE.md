# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

PayControl reimplements a Power Automate/Power App ("Solicitudes de anticipo") as a
standalone app: Spring Boot backend + React frontend. **SharePoint remains the source of
truth** — the original Power App approval flow still writes to the same SharePoint list.
Postgres is a full mirror for fast queries plus state SharePoint can't represent: locks,
justifications, appeals, audit log.

Comments, commit messages, docs, and most identifiers in this codebase are in **Spanish**.
Match that when editing existing code.

## Commands

### Backend (`backend/`, Java 21, Maven wrapper)

```bash
cd backend
./mvnw spring-boot:run          # requires env vars — see "Running locally" below
./mvnw test                     # run all tests
./mvnw test -Dtest=ClassName    # run a single test class
./mvnw compile                  # compile only
```

Tests live under `backend/src/test` (JUnit 5). `SituacionAnticipoVistaTest` applies every Flyway
migration to a throwaway Postgres 17 via Testcontainers, so `./mvnw test` needs Docker running.
Frontend tests use Vitest: `cd frontend && npm test`.

### Frontend (`frontend/`, Vite + React 19 + TypeScript)

```bash
cd frontend
npm run dev         # http://localhost:5173, proxies /api to the backend (no CORS in dev)
npm run build        # tsc --noEmit && vite build
npm run typecheck    # tsc --noEmit only
```

### Database

```bash
docker compose up -d db    # Postgres 17 on 127.0.0.1:5432 only
```

Flyway runs migrations automatically on backend startup (`backend/src/main/resources/db/migration`,
`Vn__*.sql`, sequential, never edit a merged one — add a new `Vn+1`).

### Running locally — env vars are mandatory

Spring Boot only reads env vars; **nothing in this repo auto-loads `.env` except Docker
Compose**. `scripts/backend.ps1` is a PowerShell helper that loads the root `.env` and
then calls `mvnw spring-boot:run` — it's Windows-only and there's no Linux/macOS
equivalent. On Linux/macOS, export the vars yourself (e.g. `set -a; source .env; set +a`)
before running `./mvnw spring-boot:run`, or the DB password falls back to a default,
Flyway fails with a misleading "password authentication failed", and Firebase starts in a
degraded mode that rejects all auth. Minimum required: `DB_PASSWORD`, `FIREBASE_PROJECT_ID`
(see `docs/firebase-setup.md`). To develop without Microsoft credentials, set
`MAIL_ENABLED=false INTEGRAL_ENABLED=false GEMINI_ENABLED=false TURNSTILE_ENABLED=false`.

### `tools/` — standalone Firebase admin scripts (not part of the app)

Node scripts using `firebase-admin` for local user/MFA administration, run directly with
`node tools/<script>.mjs` (see each file's header comment for usage). Separate
`package.json`/lockfile from both backend and frontend.

## Architecture

```
Browser (React)
   │  Authorization: Bearer <Firebase ID token>, X-Turnstile-Token
   ▼
Backend (Spring Boot)              ← the only thing that holds Microsoft credentials
   ├── verifies identity, access list, MFA
   ├── validates input against a whitelist
   ├── applies business rules
   ├── audits
   ▼
   ├──▶ Microsoft Graph      list items, cube Excel workbook, mail
   ├──▶ SharePoint REST      attachments, person resolution
   ├──▶ Gemini               invoice OCR/reading
   └──▶ PostgreSQL           mirror, catalogs, locks, audit
```

The frontend **never** sees a Microsoft URL, token, or list ID — everything Microsoft-
related is proxied and interpreted server-side. This is a deliberate response to a
security audit (`Informe de Evaluación de Seguridad del sitio web .pdf`); the README's
"Cómo se cubre el informe de seguridad" table maps each finding to the code that
addresses it. Keep that separation when adding features: don't let Microsoft
identifiers, tokens, or endpoints leak into anything sent to the client.

### Backend package layout (`backend/src/main/java/com/dpworld/paycontrol/`)

- `web/` — REST controllers + `dto/`. `GlobalExceptionHandler` turns
  `ReglaNegocioException` (business-rule violations) into client-facing error responses.
- `service/` — business logic. Notably `RendicionService` (advance-reconciliation state
  machine), `SincronizacionService`/`SincronizacionProgramada`/`ReconciliacionRunner`
  (SharePoint↔Postgres sync), `IdentidadService` (login-email ↔ SharePoint-claims-email
  aliasing), `AprobadorReglaService` (approver rules by area/amount tier),
  `CodigoAnticipoService` (advance code generation).
- `graph/` — all Microsoft Graph/SharePoint REST HTTP clients and token handling
  (`MicrosoftTokenProvider`, `RefreshTokenProvider`, `MsCredentialStore`,
  `ClientCredentialsProvider`). This package is the sole owner of Microsoft credentials
  and endpoints.
- `security/` — `AuthTokenFilter` (verifies Firebase/Entra ID token → access list (`acceso_autorizado`, not
  email domain: customs agencies use any provider; see `AccesoService`) → MFA →
  verified email, in that order), `RateLimitFilter`, `TurnstileVerifier`, `AuditService`.
  Filter order is deliberate: trace → rate-limit → authenticate (see `SecurityConfig`).
- `domain/` — JPA entities (Postgres mirror + PayControl-only state: `Bloqueo`,
  `Apelacion`, `Justificacion`, `AuditLog`, `MsCredential`).
- `repo/` — Spring Data repositories.
- `importer/` — one-time/cold-start CSV import (`ImportRunner`, triggered by
  `--paycontrol.import.enabled=true`), used only when there are no Microsoft credentials
  yet; Graph-based sync is the authoritative path once credentials exist.
- `config/` — `SecurityConfig` (filter chain, CORS, CSP headers — API is stateless,
  Bearer-token only, CSRF disabled deliberately), `PaycontrolProperties` (typed config,
  backs `paycontrol.*` in `application.yml`).

### Frontend layout (`frontend/src/`)

- `App.tsx` — routes purely by session state (no user → login; user but no 2FA enrolled →
  enrollment screen; user rejected by backend → error screen; otherwise → app). Order of
  these checks matters — see the comment in the file.
- `auth/` — Firebase login + TOTP second-factor enrollment (`SesionContexto` is the
  session provider/context).
- `api/cliente.ts` + `api/tipos.ts` — the single HTTP client and shared request/response
  types; all backend calls go through here.
- `paginas/` — top-level pages/routes; `componentes/` — shared UI pieces.

### Notable cross-cutting business rules (see README.md for full detail)

- **Advance codes**: `FFWW` concept → `FFWD-PC-<global 4-digit counter>`, serialized with
  a Postgres advisory lock (the original Power Automate flow could race and duplicate
  codes); other concepts → `<initials><SharePoint ID><MM-yy>`.
- **Rendición (settlement) lock**: an advance without an invoice, past grace period,
  without an accepted justification, and after the cutoff date (`FECHA_CORTE_RENDICION`)
  counts as pending; reaching the threshold blocks new requests. Debt attaches to *both*
  the person who filed it and the exec it was filed for (never just one — see README for
  why that matters given the historical data). `persona_alias` / `IdentidadService`
  reconcile login email vs. SharePoint claims email, since they usually differ and no
  direct string comparison works.
- **Person `LookupId` is site-scoped**, not person-scoped — the same person has different
  numeric IDs on the anticipos site vs. the cuentas site. `sp_user`'s primary key includes
  the site for exactly this reason; don't collapse it to just the email.
- **No dual-write**: SharePoint is written first (source of truth), Postgres mirror
  second; the reverse direction is covered by incremental sync, never by writing to
  SharePoint from a reconciliation pass.
