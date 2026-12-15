# Campus Food Court Explorer

A campus food ordering platform designed to simplify food discovery and ordering while providing dedicated management capabilities for students, vendors, and administrators.

The project is being developed as a **Java Spring Boot backend with a React and TypeScript frontend planned**, using PostgreSQL for persistent storage.

> **Project status:** In active development. The backend foundation, authentication, database design, vendor onboarding, and outlet management are implemented. Menu management is in progress. Ordering workflows, frontend integration, and deployment are planned milestones.

## Overview

Campus Food Court Explorer aims to provide a centralized platform where students can discover campus food outlets, explore menus, and place orders.

The platform is designed around three user roles:

- **Students:** Discover outlets, browse menus, manage carts, place orders, and track order history.
- **Vendors:** Apply to join the platform, manage their outlets, maintain menus, and process orders.
- **Administrators:** Review vendor applications, manage platform operations, and oversee outlet access.

The application follows a modular monolith architecture, keeping related business capabilities organized into independent feature modules within a single deployable backend.

## Technology Stack

### Backend

| Technology | Purpose |
|---|---|
| Java 21 | Programming language |
| Spring Boot 3.5.x | Backend framework |
| Spring Security | Authentication and authorization |
| Spring Data JPA | Database persistence |
| PostgreSQL | Relational database |
| Flyway | Database schema migrations |
| Maven | Build and dependency management |
| JJWT | JWT token handling |
| JUnit 5 | Automated testing |
| Mockito | Unit testing and mocking |

### Frontend — Planned

| Technology | Purpose |
|---|---|
| React | UI development |
| TypeScript | Type safety |
| Vite | Development and build tooling |
| React Router | Client-side routing |
| TanStack Query | Server-state management |
| React Hook Form + Zod | Form handling and validation |
| Tailwind CSS | Styling |
| Recharts | Data visualization |
| Vitest + React Testing Library | Frontend testing |

## Architecture

The backend uses a **modular monolith with package-by-feature organization**.

This approach keeps the application within one deployable service while separating business capabilities into focused modules.

Key architectural principles:

- Clear separation of business responsibilities.
- Feature-oriented package organization.
- Centralized authentication and authorization.
- Database schema versioning through Flyway.
- Transactional handling of critical operations.
- Server-side validation and ownership checks.
- Automated integration and concurrency testing.

## Implemented Backend Capabilities

### 1. Authentication and Security

- User registration and login.
- JWT-based authentication.
- Short-lived access tokens.
- Refresh-token rotation.
- Refresh-token reuse detection.
- Secure password hashing using BCrypt.
- Role-based authorization.
- Account status enforcement.
- Login, registration, and refresh rate limiting.
- Versioned authentication API endpoints.
- Legacy authentication endpoint compatibility during migration.

### 2. Database Foundation

- PostgreSQL relational database.
- Version-controlled Flyway migrations.
- User, outlet, dish, review, and refresh-token persistence models.
- Database constraints and entity-level validation.
- Optimistic locking support for concurrent updates.
- Embedded PostgreSQL for database integration tests.

### 3. Vendor Onboarding

- Vendor application submission.
- Proposed outlet details in applications.
- Administrative application review.
- Application approval and rejection.
- Rejection reasons.
- Application history.
- Outlet creation upon approval.
- Protection against unauthorized vendor operations.

### 4. Outlet Management

- Outlet information management.
- Operating hours configuration.
- Manual outlet closure and reopening.
- Public outlet discovery.
- Computed open/closed status.
- Vendor ownership enforcement.
- Public response restrictions to avoid exposing private account information.

### 5. Menu Management

- Outlet-specific menu categories with a display order.
- Dish creation, editing and soft deletion by the outlet's vendor.
- Prices in integer paise, up to Rs 10,000.
- Availability and stock managed independently.
- Public menu browsing and dish search with filters, stable sorting and pagination.
- Exact stock counts kept private; students see only whether a dish can be ordered.

See [docs/menu-management.md](docs/menu-management.md).

### 6. Administrative Audit

- Administrative audit-event persistence.
- Append-only audit records.
- Database-level protections against update, delete, and truncate operations.

## Security Design

Security is treated as a core architectural requirement.

The backend incorporates:

- Stateless Spring Security configuration.
- JWT validation and authorization.
- BCrypt password hashing.
- Refresh-token hashing and rotation.
- Refresh-token family tracking.
- Replay and reuse detection.
- Account-status checks.
- Role and resource-ownership enforcement.
- Rate limiting on authentication endpoints.
- Secure refresh-token cookie handling.
- Transactional administrative operations.

The application also uses optimistic locking and database constraints to help protect data integrity during concurrent operations.

## Project Roadmap

The project is being developed incrementally.

| Milestone | Scope | Status |
|---|---|---|
| M1 | Backend foundation and authentication | Completed |
| M2 | Database foundation and catalogue entities | Completed |
| M3 | Vendor onboarding, administration and outlet management | Completed |
| M4 | Menu and dish management | In progress |
| — | OpenAPI (springdoc) API documentation, a separate step after M4 | Planned |
| M5 | Cart and checkout | Planned |
| M6 | Order lifecycle, payments and tracking | Planned |
| M7 | Reviews, analytics and administrative operations | Planned |
| M8 | React frontend and API integration | Planned |
| M9 | Testing, deployment and production hardening | Planned |

## Getting Started

### Prerequisites

- Java Development Kit 21
- PostgreSQL
- Git
- Windows PowerShell or a compatible terminal

Maven is included through the Maven Wrapper.

### Clone the repository

```bash
git clone https://github.com/anjalii101/campus-food-court-explorer.git

cd campus-food-court-explorer
```

### Configure the database

Install and start PostgreSQL.

Configure the application's database connection and required security settings using the configuration properties expected by the backend.

Do not commit database passwords, JWT secrets, or other sensitive configuration values.

### Build the project

On Windows:

```powershell
.\mvnw.cmd clean package
```

### Run automated tests

```powershell
.\mvnw.cmd clean verify
```

The automated test suite uses embedded PostgreSQL for database integration tests.

### Run the backend

After configuring the required application settings:

```powershell
.\mvnw.cmd spring-boot:run
```

Database migrations are managed through Flyway.

## Testing Strategy

The backend uses automated testing at multiple levels:

- Unit tests for business logic.
- Repository and persistence integration tests.
- Database constraint validation.
- Authentication and authorization tests.
- Refresh-token rotation and reuse-detection tests.
- Vendor onboarding and administrative workflow tests.
- Concurrency and optimistic-locking tests.

The goal is to verify both functional correctness and data integrity.

## Engineering Goals

Beyond implementing application features, this project focuses on practical backend engineering:

- Designing secure REST APIs.
- Building maintainable modular applications.
- Managing relational database schemas.
- Handling concurrent requests.
- Implementing authentication and authorization correctly.
- Writing meaningful automated tests.
- Preparing applications for cloud deployment.

## Future Deployment

AWS deployment is planned for a later milestone.

The infrastructure options under consideration include:

- Amazon EC2 for backend hosting.
- Amazon RDS for PostgreSQL.
- Amazon S3 and CloudFront for frontend hosting.
- GitHub Actions for CI/CD.
- Amazon CloudWatch for monitoring.

No production infrastructure is currently claimed as deployed.

## Author

**Anjali Singh**

B.Tech — Computer Science and Engineering

GitHub: [@anjalii101](https://github.com/anjalii101)

---

*Campus Food Court Explorer is an actively developed engineering project. Features and implementation details will evolve as development progresses.*
