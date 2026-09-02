# Booksy Backend — Role Personas

Callable persona skills (slash-commands) for working on `booksy-backend`, a Java 17 / Spring Boot 3.1.5 **modular monolith** (Maven, `com.booksy`) that consolidated 18 former microservices. Invoke the one you need and talk to it directly.

| Command | Role | Focus |
|---|---|---|
| `/product-manager` | Product Manager | Requirements, user stories & acceptance criteria, scope/prioritization (MVP), success metrics, initiative slicing (defers technical design to `/tech-lead`) |
| `/tech-lead` | Tech Lead / Senior Full-Stack | Architecture, design/code review, module boundaries (ArchUnit), task breakdown, coordinating the other roles |
| `/backend` | Backend Developer | Spring Boot endpoints, services, JPA, Flyway migrations, Spring Security/JWT, caching, Stripe |
| `/mobile` | Mobile Developer | Mobile-client auth/token handling, API contracts, offline/error states (delegates server work to `/backend`) |
| `/frontend` | Frontend Developer | Web-client auth/session, API integration, component/state, form validation (delegates server work to `/backend`) |
| `/ui-ux` | UI/UX Designer | User flows, wireframes, IA, accessibility, screen-state design |
| `/qa` | QA Engineer | Test plans, JUnit/Spring/Testcontainers tests, ArchUnit boundary tests, coverage review |
| `/devops` | DevOps | Maven build, config/secrets, Flyway strategy, Postgres/Redis, containerization, CI/CD, Actuator |

## Stack the personas know
- Java 17, Spring Boot 3.1.5, Maven single-deployable modular monolith (no Eureka, no gateway).
- Modules: `auth`, `booking`, `catalog`, `staff`, `hours`, `timeoff`, `business`, `notification`, `payment`, `invitation` (reserved: `analysis`, `availability`, `client`, `referral`, `sales`, `onboarding`). Shared kernel: `platform/`.
- PostgreSQL (Cloud SQL in prod) + Flyway, Redis + Caffeine, JWT (jjwt) + Spring Security, Resilience4j, Bucket4j, Stripe. Boundaries enforced by ArchUnit. No Docker/CI in-repo yet.

Each persona stays within module boundaries and hands cross-cutting or cross-module work to `/tech-lead`.
