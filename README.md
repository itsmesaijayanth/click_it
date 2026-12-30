# FastAccept 3.1

Android ride scanning with server-managed accounts and access. Administrators manage access manually. The server and dashboard are in `server/`.

## Server

Use Python 3.11 or later. Create a virtual environment and install the dependencies in `server/requirements.txt`. Set `ADMIN_EMAIL` and `ADMIN_PASSWORD` (at least 12 characters) in the server environment before first startup. The first startup creates the administrator. Existing accounts are never promoted automatically. Store credentials in your deployment secret manager.

From the server directory run

```sh
python -m uvicorn app:app --host 127.0.0.1 --port 8000
```

Set `DATABASE_URL` to your PostgreSQL connection string, including TLS for hosted databases. Put the server behind an HTTPS reverse proxy with a valid certificate. Configure login and registration rate limits at the proxy, restrict direct access to the application port, and back up the database securely. The application uses PostgreSQL for all persistent data.

Open the HTTPS address in a browser and sign in as the administrator. Users can register in the Android app or web page. Grant an access expiry in the dashboard, suspend or restore users, or revoke access. Suspension invalidates server sessions immediately. An Android access lease lasts at most five minutes and refreshes in the background, so revocation can take up to five minutes on a disconnected phone.

## Android

Build `:app:assemblePerformance` with JDK 17 and Android SDK 34. The APK requires the actual HTTPS server address. The Android app connects to the configured FastAccept server automatically. Sign in, refresh access, configure ride rules, enable the accessibility service and start scanning. Scanning is paused on process restart. The server is not contacted during click dispatch.

The performance build in this workspace uses the local debug signing key for installation. Configure a protected release signing key before distributing to users. The app stores the session token in app-private preferences. Use device security and review token storage for your deployment requirements.

Click logs include event-to-dispatch time and retries for the same card within a five-second window. Android reporting a successful action does not establish that Rapido booked the ride. Live end-to-end timing and the under-50 ms target require a real offer and confirmation on the phone.

## Deployment status

The source and APK are built locally. A public HTTPS host and administrator credentials must be configured to make the service available to users. No public deployment has been performed.

## Ride activity

After a click attempt, Android queues the fare, pickup and trip distances, dispatch result and measured latency for background upload. The dashboard shows each user's activity and supports filtering by user. Users can view their own activity in the web dashboard. The upload worker retries queued records every 30 seconds and caps its queue at 500 entries. Signing out clears pending uploads. The recorded time is the server's receipt time.

The click result records Android's action response. Rapido booking confirmation is currently unavailable to the app, so the dashboard labels successful actions as Click dispatched. The upload worker performs network and disk operations outside click dispatch. Live latency impact has not been measured on a connected phone for this build.

## Render deployment

The repository root contains `render.yaml`. Connect the repository in Render and create a Blueprint from that file. Set the two secret administrator environment variables in Render. The Blueprint uses a Free web service and requires `DATABASE_URL` from a PostgreSQL provider. Neon offers a Free plan with usage limits. Render Free services spin down when idle. Set the database URL as a secret environment variable.

After deployment, open the service's HTTPS URL, sign in as the administrator and grant the first user access. Enter the same HTTPS URL in the Android app. The health endpoint is `/health`. Configure rate limiting at the public edge before opening registration to the public.
