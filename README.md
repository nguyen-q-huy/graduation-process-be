# Graduation Process — Backend

Spring Boot REST API for managing the graduation/thesis process (proposal submission, faculty/advisor review and approval, defense scheduling, notifications, RBAC, etc.), backed by the [Flowable](https://flowable.com/) BPMN workflow engine and PostgreSQL.

## Tech stack

- Java 21, Spring Boot 4.1.1 (Web, Data JPA, Security, Mail, Validation)
- Flowable (embedded BPMN process engine)
- PostgreSQL
- JWT-based authentication
- Maven (via the included `mvnw` wrapper)
- JUnit 5 + Mockito for tests, JaCoCo for coverage

## Prerequisites

- JDK 21
- PostgreSQL 16 (or run it via the included `docker-compose.yml`)
- (Optional) A Gmail account + App Password if you want outgoing email notifications

## Getting started

### 1. Start PostgreSQL

```bash
docker compose up -d
```

This starts PostgreSQL 16 on `localhost:5433` with database `graduation_process` / user `postgres` / password `postgres` (see `docker-compose.yml`). If you already have PostgreSQL running elsewhere, update the connection settings instead (see below).

### 2. Configure local secrets (optional)

Application defaults live in `src/main/resources/application.properties`. Anything you want to override locally (DB credentials, JWT secret, mail credentials, demo-data seeding, etc.) goes in a git-ignored `.local.properties` file at the project root — it is auto-loaded via `spring.config.import=optional:file:.local.properties`.

Key settings you may want to override:

| Property | Purpose | Default |
|---|---|---|
| `DATABASE_URL` / `spring.datasource.url` | JDBC URL | `jdbc:postgresql://localhost:5433/graduation_process` |
| `DATABASE_USERNAME` / `DATABASE_PASSWORD` | DB credentials | `postgres` / `postgres` |
| `JWT_SECRET` | JWT signing secret | a built-in dev default — **override in production** |
| `APP_BOOTSTRAP_PASSWORD` | Password used to bootstrap the initial admin account | empty |
| `APP_SEED_DEMO` (`app.seed-demo`) | Seed demo accounts/data on startup (see `AUTH_DEMO.md`) | `false` |
| `APP_FRONTEND_URL` | Frontend origin used in links sent by email | `http://localhost:5173` |
| `app.mail.*` / `spring.mail.*` | Outgoing email (Gmail SMTP) | disabled unless `app.mail.from` / `spring.mail.password` are set |

See `AUTH_DEMO.md` for details on the seeded demo accounts (used by the frontend's own test accounts too) when `app.seed-demo=true`.

### 3. Run the application

```bash
./mvnw spring-boot:run
```

The API starts on `http://localhost:8080` (see `spring.application.name=graduation-process-be`, `server.port=8080`). The frontend (see [`../graduation-process-fe`](../graduation-process-fe)) expects the API at `http://localhost:8080/api` by default.

### 4. Run tests

```bash
./mvnw test
```

Runs the JUnit 5 test suite (controller, service and security layers) and generates a JaCoCo coverage report at `target/site/jacoco/index.html` (HTML) as part of the `test` phase.

### 5. Build a jar

```bash
./mvnw clean package
```

## Project layout

```
src/main/java/com/example/graduationprocessbe/
  controller/   REST controllers
  service/      Business logic (workflow orchestration lives here, on top of Flowable)
  entity/       JPA entities
  dto/          Request/response payloads
  security/     JWT auth, permission guards
  config/       Spring configuration
src/main/resources/
  application.properties   Default configuration
  *.sql                    Schema/seed SQL (RBAC, menus, demo data)
src/test/java/...          Unit, service and controller tests
```

## Notes

- Workflow steps (who approves what, in what order, with what review mode) are configurable per thesis round rather than hard-coded — see `workflow_templates` / `workflow_steps` and `ThesisProcessServiceImpl`.
- Never commit real secrets. `.local.properties`, `.env*` (except `.env.example`) and `*.log` are git-ignored; use them for anything sensitive.
