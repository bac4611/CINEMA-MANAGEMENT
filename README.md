# COSMOS Cinema — Cinema Management System

An application for cinema management and online ticket booking, built with
**Java 21, Spring Boot, Spring Security, Thymeleaf, and Microsoft SQL Server**.
It connects the customer booking flow with showtime scheduling, film and
concession management, and revenue reporting.

**Live demo:** [https://bacdz.shop](https://bacdz.shop/)

**Source code:** [bac4611/CINEMA-MANAGEMENT](https://github.com/bac4611/CINEMA-MANAGEMENT)

## Project overview for recruiters

Customers choose a film and showtime, place a time-limited seat hold, select
concession combos, pay by bank transfer, and receive tickets after the backend
confirms the transaction. Staff manage the film catalog and showtimes.
Administrators manage staff accounts and review business metrics.

The project addresses the following technical problems.

- Role-based access control with session-based web login and JWT-based API authentication.
- Server-managed hold expiration and seat contention across booking sessions.
- Separate records for payment requests and confirmed bookings, with duplicate webhook transaction checks.
- Detection of overlapping showtimes in the same auditorium, including screenings that cross midnight.
- Transactions, data locking, and inventory checks when finalizing bookings.
- Docker packaging and VPS deployment through GitHub Actions.

## Try the demo

| Page | Link |
| --- | --- |
| Home | [bacdz.shop/home](https://bacdz.shop/home) |
| Film catalog | [bacdz.shop/movies](https://bacdz.shop/movies) |
| Showtimes and booking | [bacdz.shop/booking](https://bacdz.shop/booking) |
| Ticket prices | [bacdz.shop/ticket-pricing](https://bacdz.shop/ticket-pricing) |
| Sign in | [bacdz.shop/account/login](https://bacdz.shop/account/login) |
| Register | [bacdz.shop/account/register](https://bacdz.shop/account/register) |

Browse the catalog, open a film's details, select a showtime, and explore the
seat map. Completing a booking requires an account. Access to the Staff and
Admin areas requires the appropriate role. Administrator accounts are private.

Google OAuth, email delivery, and automatic payment confirmation depend on the
server's integration settings. The available films, showtimes, and recommendations
depend on the demo database.

## Roles and permissions

| Role | Main capabilities |
| --- | --- |
| Visitor | Browse films, details, showtimes, and prices, use the recommendation tool, and register an account. |
| Customer — `KhachHang` | Sign in, manage a profile, book tickets, choose seats and combos, pay, view booking history, and review films. |
| Staff — `Staff` | Add, edit, and delete films subject to data constraints, schedule showtimes, inspect auditorium and seat status, and manage concession items, prices, and inventory. |
| Administrator — `Admin` | Review revenue and ticket metrics, manage staff accounts, update the administrator profile, and use Staff features. |

## Customer features

### 1. Discover films

- Browse films currently showing and coming soon.
- View posters, synopses, runtimes, age ratings, genres, languages, countries,
  cast members, and directors where data is available.
- Browse showtimes by date and film, then select a screening to start booking.
- View ticket prices and submit film reviews with an active customer account.

### 2. Accounts and authentication

- Register with an email address. The application validates input and checks whether the email is already in use.
- Verify an email address and request another verification email after a cooldown.
- Sign in with email and password. The application checks account status and email verification.
- Sign in with Google when OAuth is configured. The application checks that the
  Google email is verified, then links an existing account or creates a customer account.
- Request a password reset with an expiring token stored as a hash.
- Update a profile and view personal booking history.

Web authentication uses sessions and cookies. The API issues HS256-signed
Bearer JWTs with a default lifetime of 15 minutes and validates the signature,
expiration, issuer, audience, and role. Passwords are hashed with BCrypt.

### 3. Booking flow

```text
Choose a film or browse showtimes
        ↓
Select a showtime and screening format
        ↓
Select seats → place a hold on the server
        ↓
Select concessions or combos (optional)
        ↓
Review the order → create a payment request
        ↓
Pay by QR bank transfer → receive webhook confirmation
        ↓
Confirm the booking → issue tickets → show the payment success page
```

Booking rules

- The server sets a **10-minute hold**. The browser shows the remaining time
  from that deadline. Reloading the page does not extend the hold.
- A booking session allows up to **5 seats**. The map distinguishes standard,
  VIP, and couple seats.
- The server checks whether seats are sold or held by another session before accepting a selection.
- Concession holds are limited by available inventory, with a maximum of 10 units
  per combo type in a session.
- **Total payment = ticket total + concession total**, with no additional tax or convenience fee.
- The application reuses an active payment request to reduce duplicates.
- The server releases held resources when a session is canceled or expires.
- Before finalizing the booking, the backend rechecks the deadline, hold status,
  prices, sold seats, and concession inventory.
- The success page shows the booking reference, film, showtime, seats, ticket codes, and amount paid.

### 4. SePay payments

1. The backend creates a `PaymentIntent` with a `COSMOS…` reference, an amount, and an expiration time.
2. The payment page generates a QR code with the bank, account number, amount, and transfer reference.
3. SePay sends the transaction to `POST /webhooks/sepay`.
4. The backend processes the incoming transfer, finds the payment request, and checks the amount.
5. The backend checks the transaction ID to avoid processing the same transfer more than once.
6. For a valid payment, the backend creates the booking, tickets, and payment record
   and updates inventory in one transaction.
7. The payment page polls the status and displays the corresponding result.

The webhook supports the `Authorization: Apikey <key>` header. Configure the
webhook key and bank details separately on the VPS. Simulated payment completion
is available for development. Production payments use the webhook.

## Staff features

### Film catalog

- Add and edit film details, posters, trailers, genres, formats, and related information.
- Detect duplicate titles after normalizing whitespace and case.
- Check related records before deleting a film to preserve existing references.
- Restrict runtime changes for already scheduled films to preserve existing showtimes.

### Showtime scheduling

- Browse a timeline by date and auditorium, with a searchable, scrollable film list.
- Create, edit, and delete showtimes in the schedule, then save the changes to the server.
- Start a screening at any minute of the day. The end time is calculated from
  the film's runtime and may fall on the next day.
- Detect overlaps in the same auditorium, including screenings on adjacent dates.
- Check for sold tickets and booking or payment references before changing or deleting showtimes.
- Report the save result and how many showtimes were created, updated, or deleted.

### Auditoriums and concessions

- View auditoriums, seat maps, and seat types.
- View seat status by auditorium, date, and showtime.
- Add and edit combos, prices, and inventory quantities.
- Account for active customer holds when calculating available concession inventory.

## Administrator features

- Track total revenue, ticket sales, and confirmed bookings from payment records.
- Filter metrics by month and film and review revenue and ticket counts over time and by film.
- Calculate revenue from successful payments for confirmed bookings.
- Browse a paginated staff list and create or update staff accounts.
- Update the administrator profile and password after verifying the current password as required.

## Mood-based film recommendations

The **COSMOS AI SUPPORT** widget takes four inputs: mood, who is watching,
preferred pacing, and age. The predictor compares these inputs with sample data
in Java to select a genre. It then filters films in that genre and ranks them
using the selected criteria, film information, and showtime data. It returns up
to five recommendations.

The recommender uses sample data and scoring rules, with no LLM or ChatGPT API
integration. If the predicted genre has no films in the database, the widget
reports that there are no matches. It currently has no alternative-genre fallback,
so the `Movies`, `Genres`, and `MovieGenres` data should be consistent across environments.

## Technology and architecture

| Component | Technology or implementation |
| --- | --- |
| Backend | Java 21, Spring Boot 4.1.2, Spring MVC |
| Data | Spring Data JPA, Hibernate, Microsoft SQL Server |
| Authentication | Spring Security, BCrypt, JWT HS256, Google OAuth2/OIDC |
| Frontend | Thymeleaf, HTML, CSS, JavaScript, Bootstrap |
| Email | Spring Mail for email verification and password recovery |
| Payments | QR bank transfers and SePay webhooks |
| Build and testing | Maven Wrapper, JUnit, Mockito, MockMvc, and H2 for tests |
| Deployment | Docker, Docker Compose, Docker Hub, Ubuntu VPS, GitHub Actions |

The application follows a layered architecture: **Controller → Service →
Repository → SQL Server**. DTOs and view models carry input and output data.
Entities map persisted data. The frontend lives in a separate directory, and
Maven packages it into the same JAR so Spring Boot can render Thymeleaf templates
and serve static assets.

### Repository structure

```text
CINEMA-java/
├── .github/workflows/     # Build, test, Docker, and deployment
├── backend/
│   ├── src/main/java/     # Controller, Service, Repository, Entity, DTO, Config
│   ├── src/main/resources/ # Environment-specific configuration
│   └── src/test/          # Backend tests
├── frontend/
│   ├── templates/        # Thymeleaf pages grouped by feature
│   └── static/           # CSS, JavaScript, images, and libraries
├── database/             # SQL schema and supporting scripts
├── scripts/              # SSH deployment, health checks, rollback, and script validation
├── docs/                 # Technical documentation
├── Dockerfile
├── compose.prod.yml
├── DEPLOYMENT.md
├── .env.example
└── pom.xml               # Maven parent POM and backend module
```

### Main data groups

| Group | Representative tables |
| --- | --- |
| Users | `Users` |
| Films and content | `Movies`, `Genres`, `MovieGenres`, `Persons`, `MovieCasts`, `MovieDirectors`, `Reviews` |
| Cinemas and showtimes | `Rooms`, `Seats`, `Showtimes`, `SeatTypePricing` |
| Holds | `BookingHolds`, `BookingSeatHolds`, `BookingComboHolds` |
| Bookings and concessions | `Bookings`, `Tickets`, `Combos`, `BookingCombos` |
| Payments | `PaymentIntents`, `Payments`, `PaymentMethods` |

## Selected endpoints

| Method | Endpoint | Purpose |
| --- | --- | --- |
| GET | `/home`, `/movies`, `/movies/details?id=…` | Browse and discover films |
| POST | `/api/account/register` | Register an account |
| POST | `/api/account/login` | Sign in through the API and receive a JWT |
| GET | `/api/account/me` | Read account information using a valid Bearer token |
| POST | `/google-auth/login` | Start Google sign-in from the web |
| GET | `/login/oauth2/code/google` | Receive the OAuth callback from Google |
| GET | `/booking` | Browse showtimes and start a booking |
| POST | `/booking/hold-seat` | Select or deselect a seat within a hold session |
| POST | `/booking/update-combo-hold` | Change the held combo quantity |
| POST | `/booking/start-payment` | Create or retrieve an active payment request |
| GET | `/booking/payment-status` | Check payment status with an ownership check |
| POST | `/webhooks/sepay` | Receive bank transaction notifications |
| POST | `/api/chatbot/recommend` | Recommend films using four inputs |
| POST | `/staff/save-schedule` | Save showtimes with Staff or Admin access |
| GET | `/admin/analytics` | View business metrics with Admin access |

Spring Security provides CSRF protection for web POST requests. The JWT API
and the webhook use separate security filter chains. The Staff and Admin areas
enforce role-based access.

## Run locally

You need JDK 21, a SQL Server database named `MovieTicketDB` with a schema and
data compatible with the entities, and a configured SQL Server TCP port.
The Maven Wrapper is included in the repository.

On Windows, the default configuration connects to local SQL Server through
Windows Authentication. Maven downloads the corresponding authentication DLL
to `backend/target/native`.

Run from the repository root.

```powershell
.\mvnw.cmd -pl backend spring-boot:run
```

Open [http://localhost:8080/home](http://localhost:8080/home).
To issue JWTs through the API, set the `JWT_KEY` environment variable to a value
of at least 32 bytes. The default configuration expects an existing schema.
Review the SQL scripts in `database/` before setting up a new database.

The `dev` profile seeds test accounts and allows a special sign-in flow for
allowlisted accounts. **Use this profile only in development.** Google sign-in
requires the `google` profile and separate credentials.
See the [Google sign-in guide](docs/google-login.md).

### Monitoring

With the application running on port 8080, start Prometheus and Grafana in Docker:

```powershell
docker compose -f compose.dev.yml up -d --wait
$env:GRAFANA_ADMIN_PASSWORD = 'choose-a-local-password'
docker compose -f monitoring/compose.yml -f monitoring/compose.dev.yml up -d
```

Open [Grafana](http://localhost:3000) and sign in as `admin`. Metrics come from
`http://localhost:8081/actuator/prometheus`, which is not available on port 8080.
For the VPS, see [DEPLOYMENT.md](DEPLOYMENT.md).

## Testing and CI/CD

The test suite covers accounts, JWT and Google sign-in, controller authorization,
seat holds, payments, showtimes, administration, and film recommendations. Tests
use H2. Integration behavior should also be checked against SQL Server.

Run the test suite.

```powershell
.\mvnw.cmd -pl backend -am test
```

The `main` pipeline builds and tests the application, builds an image tagged
with the commit SHA, pushes it to Docker Hub, and deploys it to the VPS when
configured. Deployment verifies the SSH host key, retries the initial
connection, and transfers files over a shared connection. The script checks
application and database health and restores the previous release when available
if the new release fails its checks. Database schema changes are managed separately.

See [DEPLOYMENT.md](DEPLOYMENT.md) for VPS setup, secrets, environment variables, and rollback.

## Current scope and future work

- Align film and genre data across local and production environments, and add
  fallback recommendations when the predicted genre has no films.
- Optimize reporting and recommendation queries with pagination and database-side
  aggregation, track query counts, and measure latency with large datasets.
- Strengthen webhook handling by requiring the key in production, verifying the
  receiving account, and adding reconciliation for transfers received after expiration.
- Expand concurrency tests on SQL Server, run load tests, and improve observability.

The items above describe planned improvements. Manage integration settings and
secrets through the deployment environment. Keep `.env` values, JWT keys,
Google Client Secrets, and webhook keys out of this README.

## Related documentation

- [Project setup and run guide](docs/README.md)
- [Docker deployment to a VPS and rollback](DEPLOYMENT.md)
- [Google sign-in configuration](docs/google-login.md)
- [CI documentation](docs/CI.md)
- [Database SQL](database/database.sql)
