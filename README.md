# TeamJoy - Backend Service

[![Spring Boot 4.1.0](https://img.shields.io/badge/Spring%20Boot-4.1.0-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Java 17](https://img.shields.io/badge/Java-17-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15%2B-336791?style=for-the-badge&logo=postgresql&logoColor=white)](https://www.postgresql.org)
[![HikariCP](https://img.shields.io/badge/Pool-HikariCP-00599C?style=for-the-badge)](https://github.com/brettwooldridge/HikariCP)

> **TeamJoy Backend** is the core server providing RESTful APIs, transactional business operations, biometric data ingestion, and WebSocket communication for the TeamJoy ecosystem.

---

## 🏛 Layered Architecture

The backend adheres strictly to a unidirectional **Controller ➔ Service ➔ Repository** design pattern with complete separation of concerns and immutable constructor injection:

```mermaid
graph TD
    Client[HTTP Client / WebSocket] --> Filter[JwtAuthenticationFilter / SecurityFilterChain]
    Filter --> Controller[Controller Layer: @RestController]
    Controller --> DTOValidation[DTO Validation: jakarta.validation @Valid]
    DTOValidation --> Service[Service Layer: Domain & @Transactional Logic]
    Service --> EventPublisher[ApplicationEventPublisher: Async Events]
    Service --> Cache[Caffeine In-Memory Cache]
    Service --> Repo[Repository Layer: Spring Data JPA]
    Repo --> DB[(PostgreSQL Database via HikariCP)]
    EventPublisher --> Listener[Async Event Listeners / Workers]
```

---

## 📂 Domain Modules

The codebase under `src/main/java/com/example/hr_management_backend/features/` is modularized by business domain:

| Domain | Key Components & Responsibilities |
|---|---|
| **`auth`** | Token validation, onboarding verification, CSPRNG temporary password hashing, role checks. |
| **`attendance`** | Biometric Excel parsing & streaming via Apache POI (`WorkbookFactory` / `SXSSFWorkbook`), manual punches, shift calculation, deduplication. |
| **`employees`** | Directory records, org hierarchy, department assignments, lifecycle states. |
| **`leaves`** | Multi-tier approvals, policy validation, quota deduction, event sync with attendance. |
| **`payroll`** | Salary structures, payslip generation, tax regime strategies (Old vs. New), arrears. |
| **`banners`** | Broadcast announcements, optimistic locking via `@Version`, microsecond active filtering. |
| **`scribbil` & `tambola`** | Multi-player interactive session managers with STOMP broadcasting and score counters. |
| **`performance` & `recruitment`** | Minimal backend CRUD stubs (planned UI; no Flutter screens yet). |

---

## ⚡ Performance & Production Guidelines

1. **Transaction Integrity**: All mutating database methods use `@Transactional` to guarantee atomic rollbacks.
2. **N+1 Prevention**: Critical endpoints utilize `JOIN FETCH` queries to eliminate unnecessary roundtrips.
3. **Optimistic Locking**: Multi-user updates on entities like `Banner` prevent dirty writes.
4. **Fast-Path Authentication**: Authenticated claims are resolved directly in memory, saving up to 3 roundtrips per request.

---

## 🚀 Running the Backend

### Prerequisites
- Java 17+ (JDK)
- PostgreSQL 15+ running locally or in Docker
- Maven (or use the bundled `./mvnw`)

### Setup Steps
1. Verify database configuration in `.env` or `application.properties`:
   ```properties
   spring.datasource.url=jdbc:postgresql://localhost:5432/hr_management_db
   spring.datasource.username=postgres
   spring.datasource.password=your_password
   ```
2. Build and run:
   ```bash
   ./mvnw clean spring-boot:run
   ```
3. Run automated JUnit test suite:
   ```bash
   ./mvnw test
   ```

---

## 🔗 Architecture References
- [Backend PROJECT_GRAPH.md (232 Architectural Nodes)](file:///d:/Projects/hr_management/PROJECT_GRAPH.md)
- [Backend Development Guidelines](file:///d:/Projects/hr_management/BACKEND_GUIDELINES.md)
- [Root Architecture README](file:///d:/Projects/README.md)
