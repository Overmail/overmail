# AGENTS.md

Kotlin/JVM mail server with a SvelteKit web app and a Compose Multiplatform app.
Gradle multi-project: `server`, `common`, `app:shared`, `app:android`; the web app is bun/vite
in `web/` and outside Gradle. Exposed 1.4 DAO on JDBC/Postgres; every query runs in
a suspending transaction on `Dispatchers.IO`.

## Layout

```
server/src/main/kotlin/es/jvbabi/overmail/server/
  AppModule.kt         Application.overmail(): DI graph, routing, jobs
  Main.kt              starts the server, nothing else
  database/            connection and config; query { } is the only way in
  database/models/     one file per table: the UuidTable object and its UuidEntity
  http/                Ktor engine, config and routes
  http/api/            what every route needs: the current user, url resources, errors
  data/search/         the mail search, see [Search](#search)
  jobs/                background work
  jobs/importer/       the IMAP import, see [Importer](#importer)
  telemetry/           the OpenTelemetry setup and the span helper, see [Telemetry](#telemetry)

common/                Kotlin Multiplatform code both the server and the app use (smart dates)

app/
  shared/              Compose Multiplatform: everything the app is, Android + iOS
  android/             the Android application: MainApplication, MainActivity, manifest, icons
  ios/                 the Xcode project; it builds the ComposeApp framework from :app:shared
  html-renderer/       the Rust crate that renders html mails with Blitz, see [App](#app)
```

## App

`app:shared` holds the app itself and is the only place features are written; the two platform
modules are entry points and nothing else.

- **DI is Koin**, started from the platform entry point (`MainApplication` on Android,
  `MainViewController` on iOS) so it can pass in what only that platform knows. `di/koin.kt`
  declares everything shared; `platformModule()` is for dependencies whose interface *and*
  implementation are platform-specific.
- **Navigation is Navigation3**: the back stack is a `SnapshotStateList<Screen>` in `App.kt`,
  pushing navigates and popping goes back. `Screen` is a serializable sealed class. A mail's
  page is an overlay (`ui/transition/MailScene.kt`): the screen below stays composed, and the page
  runs its own transition and predictive back instead of the NavDisplay's.
- **Platform glue** is `expect`/`actual` on top-level functions in `App.kt` (`openUrl`,
  `shareUrl`, `getClipboardText`, `dynamicTheme`) rather than an interface per platform.
- **Build-time values come from BuildKonfig** (`app/shared/build.gradle.kts`): `SERVER_URL`,
  the werkbank token and `CURRENT_VERSION`. The version is defined once in the root build script
  and shared with `versionCode`/`versionName` in `:app:android`.
- **Local storage is Room** (`data/database/OvermailDatabase.kt`), built from `di/koin.kt` with a
  per-platform `getDatabaseBuilder()`. Schemas are exported to `app/shared/schemas/`; commit them
  and bump the version with a migration on every schema change. Settings go through
  `KeyValueRepository` rather than a table of their own.
- **Requests to the server go through `safeRequest { }`** (`data/network/`), which turns every
  failure into a `NetworkException` with a `NetworkErrorKind`. A status only counts as the
  server's answer when the response carries `X-Backend-Family: Overmail` -- the server sets it on
  everything it writes (`http/api/BackendHeaders.kt`), a proxy or werkbank's login page does not,
  so a 404 from them is a wrong homeserver rather than a missing resource. Both clients get
  retries and request logging from `installClientDefaults()`.
- **A session the server refuses signs the account out** (`onSessionRefused`, installed on the
  app's client in `di/koin.kt`): a 401 of the server's own deletes the account with that token, its
  cache goes with it, and `App.kt` shows the onboarding once none is left.
- **The search of the list is the server's** (`page/home/components/search/`, `SearchRepository`, see
  [Search](#search)): while there is one, its results take the place of the list, best match first.
  The rows are drawn from the answer alone; the mails behind them are loaded for what changes.
  Only when the server does not answer are the mails on the device searched, with `TextSearch`, and
  the results say so.
- **The in-app updater is Android-only** (`androidMain`, wired in `platformModule()`): it compares
  `CURRENT_VERSION` against the latest GitHub release, shows the release changelogs and
  downloads/installs the matching per-ABI APK. It relies on the release tags and asset names
  `deploy.yaml` produces, so keep the two in step.
- `local.properties` holds everything machine-specific: `sdk.dir`, `werkbank.access_token`,
  `app.server_url` and the `signing.default.*` keystore entries. Gitignored, never commit it.
  For the updater: `app.check_for_updates.enable_in_debug=true` checks for updates in a debug
  build, `app.dev.fake-update=true` swaps GitHub and the installer for fakes.
  `app.dev.log_http_requests=false` silences the request log, which is on by default.
- **Push is Firebase Cloud Messaging and Android-only** (`androidMain`, `data/push/`). The
  google-services plugin in `:app:android` needs `app/android/google-services.json`, which is
  gitignored and must list both application ids (`es.jvbabi.overmail` and `.debug`); without it the
  app does not build. CI restores it from the `GOOGLE_SERVICES_FILE` secret (base64).
  A push carries a `type` and ids, never content (`domain/model/PushMessage.kt`, the mirror of the
  server's `jobs/push/PushMessage.kt`); `PushNotifier` fetches what a notification shows.
- **What the app is asked to do from outside is an `AppIntent`** (`domain/intent/`): a tapped
  notification today. It travels as a uri under the app's scheme, the platform entry point hands
  that to `AppIntents`, and `App.kt` acts on it once the ui is there. A new one is a subclass, its
  path, and a branch in `App.kt` -- no platform code.
- **Html mails are rendered by [Blitz](https://github.com/DioxusLabs/blitz)**, not a web view:
  `app/html-renderer` lays a mail out once and rasterises it in tiles on the CPU, offline but for
  `data:` urls (how the server ships embedded images). Android reaches it through JNI
  (`src/jni.rs`), iOS through a C ABI and a cinterop (`src/ffi.rs`, `include/`), and
  `ui/components/blitz/BlitzMailView.kt` draws the tiles as Compose images -- so a mail moves,
  fades and blurs with its card, which a web view does not. A card and its page share one layout
  (the window width in dp; `Mail::open` zooms out what does not fit) and each rasterises at its
  own pixel width, so nothing reflows on the way between them. What it renders is kept on disk across starts
  (`BlitzDiskCache.kt`), keyed by a hash of every input; a mail found there is drawn without being
  laid out. **Bump `BLITZ_CACHE_GENERATION` whenever the rendering changes** -- the crate or its
  `FIXES` -- or the app keeps showing the old renders. `cargo run --release --example render -- mail.html`
  in the crate renders a mail to a png on the desktop.
  The Gradle build compiles it, so building the app needs rustup with the targets
  `aarch64-linux-android x86_64-linux-android` (plus `cargo install cargo-ndk` and an NDK in the
  SDK) for Android, and `aarch64-apple-ios aarch64-apple-ios-sim` for iOS. anyrender does not
  build for 32-bit targets, so the APKs are 64-bit only.
- **A screen iOS draws natively is SwiftUI on top of the shared view model.** `NativeViews`
  (`iosMain`) is implemented in Swift (`app/ios/iosApp/NativeViews.swift`) and handed to
  `MainViewController`; the Kotlin side presents the `UIViewController` it returns. Swift cannot
  collect a `StateFlow`, so a small watcher class calls back with every state
  (`ShareStateWatcher`). Texts of those screens are in `app/ios/iosApp/Localizable.xcstrings`.
  The share sheet (`page/email/share/`) is the first: a Compose bottom sheet on Android, SwiftUI
  on iOS.
- **iOS has a debug and a release app**, like Android: `Debug` is `es.jvbabi.overmail.debug`,
  "Overmail:Dev" with the green icon, `Release` is `es.jvbabi.overmail`. What differs lives in
  `app/ios/Configuration/{Debug,Release}.xcconfig`; the shared schemes "Overmail Dev" and
  "Overmail" run one each. A release uploads the app to TestFlight and carries an ad hoc IPA, both from one archive
  built by `app/ios/fastlane/` (`bundle exec fastlane ios release_ipa`). The ad hoc IPA installs on
  the phones registered with the Apple team; its profile is renewed on every build, so a phone
  Xcode has run the app on is in the next release. The TestFlight upload needs the app record in
  App Store Connect, which the api key cannot create.
  It signs with the secrets `IOS_DISTRIBUTION_CERTIFICATE` (base64 `.p12`),
  `IOS_DISTRIBUTION_CERTIFICATE_PASSWORD` and an App Store Connect api key
  (`APP_STORE_CONNECT_API_KEY_ID`, `APP_STORE_CONNECT_API_ISSUER_ID`, `APP_STORE_CONNECT_API_KEY`
  as base64 `.p8`).
- The Android module pins a JDK 21 toolchain: AGP's JDK image transform cannot be built by a
  jlink newer than the compile SDK, and `:server` needs JDK 26.

## Workflow

Every change starts as an issue and lands as a pull request against `main`. The issue number is
what ties the two together, and it is not cosmetic: `check_changelog.main.kts`,
`generate_changelog.main.kts` and `sync-labels.yaml` all read it back out of the pull request.

1. **The issue carries a type** -- Feature, Bug or Task. The type decides the shape of the
   changelog entry and the section it is rendered under, so an issue without one is a warning on
   every pull request that closes it.
2. **Branch off `main`**, named `<type>/<issue number>-<kebab-case title>`:
   `feat/5-add-download-raw-email-button`. The type is the same vocabulary the commits use.
3. **Commits are `<type>(<component>/<topic> #<issue>): <short description>`**, e.g.
   `feat(api+web/mail #5): implement email download functionality`. `<component>` is `api`, `web`,
   `app` or `shared`, and `api+web` when one commit spans both. Work that belongs to no issue
   leaves the reference out: `feat(web/button): add cursor pointer to button base styles`.
4. **Add the changelog entry** for the issue, see [Changelog](#changelog).
5. **Open the pull request against `main` and link the issue** with `Closes #<issue>` in the
   description. The closing keywords are what the tooling reads first, from GitHub's link and from
   the description itself; the branch name is only its fallback, for pull requests nobody linked.

### Labels

`project:*` says which parts of the system a change touches. It steers two things: what a merge to
`main` builds (see below) and what the changelog lists. Put it on the issue or on the pull request
-- [sync-labels.yaml](.github/workflows/sync-labels.yaml) copies it to the other side either way.

| Label            | Means                                                            |
|------------------|------------------------------------------------------------------|
| `project:app`    | the Compose app; the only label a changelog entry is rendered for |
| `project:server` | the Ktor server                                                   |
| `project:webapp` | the SvelteKit web app                                             |
| `project:other`  | ships nothing -- documentation, CI, tooling                       |

Exactly one thing must not happen: merging without any of them. An unlabelled merge cannot be told
apart from a forgotten label, so it falls back to building everything. `project:other` is how a
change says it deliberately delivers nothing.

### Stacked pull requests

Work that splits into reviewable steps can go up as a stack (`gh stack`), each pull request based
on the branch of the one below:

- **One concern per layer**, each on its own branch named after its issue: `feat/12-auth`,
  `feat/12-api`. A stack may span several issues.
- **Every layer names its issues** with `Closes #<issue>` in its description, even when the layer
  below closes the same one. GitHub does not link the keywords of a pull request that targets
  another branch, so the tooling reads them from the description.
- **Every layer carries the labels** for what it touches.
- **A Feature's changelog entry** lives in the topmost layer that closes the issue, or below it;
  only the topmost one fails without it.
- **Merge with `gh stack merge`.** The stack lands in one push and is built and released as one.

## Release pipeline

A merge to `main` runs [deploy.yaml](.github/workflows/deploy.yaml), which builds only what the
`project:*` labels of every pull request merged since the last successful deploy say they touch
(a stack lands as several at once). Deploys run one at a time:

| Label                               | Effect on a merge to `main`                  |
|-------------------------------------|----------------------------------------------|
| `project:app`                       | builds the APKs and the IPA, uploads to TestFlight, publishes a GitHub release |
| `project:server` / `project:webapp` | builds and pushes `ghcr.io/overmail/overmail:latest` |
| `project:other`                     | builds nothing                                 |
| none                                | builds everything, with a notice               |

Which side carries the label does not matter, see [Labels](#labels).

The image runs all three processes behind one port — the Ktor jar, the SvelteKit server and a
Caddy with the same `/api*` split as locally, see `deploy/production/`. It reads `/data/config.json`,
which is why `OVERMAIL_STORAGE_DIRECTORY` exists (`config/StorageDirectory.kt`).

### Changelog

**Only issues labelled `project:app` need one** — a release ships the app, and the app is what
reads the changelog. Both scripts below apply that gate, so a `project:server` change writes no
entry and is not asked for one.

An app issue gets `docs/changelog/issues/<issue ID>/changelog.<type>.json` — copy the matching file
from `docs/changelog/issues/_template/`. `<type>` is the GitHub issue type: `feature` (needs `title`
and `description`), `bug` or `task` (`description` only, no `title`). Texts are English at the
top level, German under `localized.de`. A Feature must have an entry; for a Bug or a Task it is
optional.

`.github/check_changelog.main.kts` checks this on every pull request;
`.github/generate_changelog.main.kts` renders the release body from the entries of every issue
closed by the pull requests merged since the last release, plus those named in direct pushes.

## Scaffold

This project is based on [Scaffold](https://github.com/Julius-Babies/Scaffold);
[.scaffold/README.md](.scaffold/README.md) names the version and lists every
deviation from it. Files derived from Scaffold: `.github/`.

When changing one of these files:

1. **Check whether the change belongs in Scaffold.** If it would help every
   project based on Scaffold (a fix, a better check, a new convention), tell the
   user and propose making it in Scaffold instead. Only make it here if the user
   agrees or it is genuinely specific to this project.
2. **Document it.** Every difference from the Scaffold version goes into the
   deviations table of `.scaffold/README.md`, with its reason, in the same change.
   Mark it as an upstream candidate if it should move to Scaffold later.
3. **Never change the Scaffold version by hand.** Upgrading follows the procedure
   in Scaffold's AGENTS.md.

## Configuration

Everything runtime-specific comes from `data/config.json`, parsed once into `ApplicationConfig`
and handed out through DI. The file holds credentials and is gitignored — never commit it, never
put a credential in a Kotlin default. A missing or malformed file throws with the absolute path
instead of falling back, so nobody ends up on the wrong database.

The path is relative to the working directory, which is why `runServer` sets
`workingDir = rootProject.projectDir`. Add new sections as their own `@Serializable` type
(`DatabaseConfig`, `EmailConfig`) and a field on `ApplicationConfig`.

## Application wiring

The Ktor `Application` is the composition root. Everything is registered in a Koin module
(`koin-ktor`) in `AppModule.kt`, nothing is configured through an `application.conf`:

```kotlin
internal fun overmailModule(application: CoroutineScope) = module {
    single<OAuthTokens> { OAuthTokens(get<OvermailDatabase>(), get<OAuthProviders>()) }
}
```

- The container is small on purpose: config, the database, `JwtService`, the importer and its
  parts. Everything else is built where it is used.
- Every definition is a `single`, built on first use. The database is the exception
  (`createdAtStart`): it creates the schema, and a server that cannot reach it does not come up.
- The `Application` doubles as the coroutine scope for the importers, so stopping the server
  tears them down.
- Routes get their dependencies from the same container (`call.dependency<T>()`, or
  `application.get<T>()` / `by inject()` from `org.koin.ktor.ext`); do not connect to the database
  inside a route.
- `OAuthOnboardings` is declared after the fact (`getKoin().declare(…)` in
  `installOAuthOnboardings()`), because it wraps the authentikt instance that install creates.
- A test that mounts a route on its own `testApplication` installs Koin with a module of just
  what that route asks for. `AppModuleTest` is what checks the real module still builds.

## Reverse proxy

`deploy/Caddyfile` fronts both halves of the app: `/api*` goes to Ktor, everything else to
SvelteKit in `web/`. Werkbank runs it as a container dependency and points its single `http`
target at it, so the split is identical locally and in a deployed image — werkbank's own traefik
never sees the individual services.

The prefix is **not** stripped, so every Ktor route lives under `route("/api")`. A route added
outside that block is unreachable through the proxy.

Caddy is a werkbank container, so its upstreams are `host.docker.internal`, not `localhost`.

## HTTP and OpenAPI

The spec is assembled from the live routing tree by the Ktor OpenAPI compiler plugin
(`ktor { openApi { } }` in `server/build.gradle.kts`) — there is no checked-in openapi file.
Swagger UI sits at `/api/swagger`, the generated spec at `/api/swagger/documentation.json`.

Code inference is switched off, so **the spec is exactly what the KDoc says**: a route without one
shows up with its path and nothing else, and `OpenApiSpecTest` fails on it. The KDoc goes directly
above the handler call (`get {`, `post {`, …), not above the `Route.` function — that one stays
the note for whoever reads the code:

```kotlin
authenticate {
    /**
     * Change a share link.
     *
     * Description: The whole share is sent. The link itself stays the same.
     *
     * Tag: Shares
     *
     * Body: [UpdateShareRequest] The share
     *
     * Responses:
     *   - 200 [SharePayload] The changed share
     *   - 400 [es.jvbabi.overmail.server.http.api.ApiErrorBody] A `valid_until` in the past
     */
    put { … }
}
```

- The prose before the first `Key:` line is the summary: one sentence, imperative.
- `Description:` is a single line; the plugin drops continuation lines. A second `:` before the
  first backtick turns the line into an unknown key, so write `Idempotent, a mail…` rather than
  `Idempotent: a mail…`.
- `Tag:` is one word — the plugin cuts it at the first space — and one of the tags declared with
  a description in `swaggerUI { }` in `Routes.kt`.
- `[Type]` resolves against the package of the file; anything from another package is written
  fully qualified, `ApiErrorBody` included. A primitive is `[String]`, `[Int]`, `[Boolean]`, a
  uuid `[kotlin.uuid.Uuid]`. A response that is not json names its content type:
  `- 200 message/rfc822 The source`.
- No `/*` anywhere in a KDoc (`image/*`): Kotlin nests block comments.
- A comment above a `route(…)` applies to everything below it. `Routes.kt` uses that for what a
  subtree shares — `Path:` parameters and the 401/403/404 of a resource — and keeps prose out of
  those comments, because prose becomes the summary of every route below. Where one handler serves
  several routes (`/read` and `/unread`), each route names itself with a one-line KDoc there and
  the handler's KDoc starts at `Description:`.
- A field a type does not explain — a timestamp's unit, a nullable's meaning, the values of a
  string — gets `@JsonSchema.Description` on the `@Serializable` class; KDoc on a field does not
  reach the spec.

## Authentication

Sign-in is authentikt (`auth/InstallAuthentikt.kt`): identify by username or email, then a code
to the mailbox. It ends in a JWT in the `overmail_session` cookie, issued and verified by
`JwtService` with a secret generated into `data/jwt-secret.key`.

Everything after sign-in goes through the Ktor auth provider in `auth/SessionAuthentication.kt`,
installed unnamed in `AppModule`. Every route function wraps its handlers in `authenticate { }`
itself; a handler then asks the call who is there:

```kotlin
fun Route.setEmailRead() {
    authenticate {
        post { val user = call.requireAuthenticatedUser() }
    }
}
```

- The token is read from the session cookie or an `Authorization: Bearer` header, verified, and
  the user loaded — no route unpacks a cookie or touches `JwtService` itself.
- `requireAuthenticatedUser()` either answers or ends the request with 401, so no handler carries
  a null case. Ask as often as you like: the user is resolved once per request and kept on
  `call.attributes` (`auth/CurrentUser.kt`), the provider's principal included.
- It also resolves the token on its own, so it still works in a route mounted outside
  `authenticate { }` — which is what makes the 401 above reachable at all.
- It is a DAO entity from a transaction that is already over: `username`, `email` and `id` are
  readable, everything else needs `query { }` — see [DAO entities](#dao-entities).
- 401 and no `WWW-Authenticate`: the frontend redirects to /auth on that status, and a browser
  credential prompt would be wrong here. 403 means something else — see below.

## The api layer

`http/api/` holds what every route needs, so a handler is its query and its answer and nothing
else. Reach for these before writing the check by hand:

- **`requireAuthenticatedUser()` / `requireAuthenticatedUserId()`** — who is calling, or 401.
- **`require<Resource>FromUrl()`** — the resource a path parameter points at, or 404. A malformed
  id, an unknown one and a deleted one are the same miss.
- **`requireOwned<Resource>FromUrl()`** — that one, and 403 when it belongs to somebody else.
  Existence and owner come out of one query, and both are cached on the call, so a handler that
  asks twice pays once. `requireOwnedEmailIdFromUrl()` is the columns-only variant for writes that
  touch one flag — the entity reads `Emails.rawContent` with it.
- **`queryParameter` / `intQueryParameter` / `instantQueryParameter` / `uuidQueryParameter`** —
  `?name=value`, or 400 naming the parameter.
- **`database()` / `dependency<T>()`** — out of the Koin container, per call.

Errors all leave as the same json, `ApiErrorBody`:

```json
{"error": {"status": 403, "code": "forbidden", "message": "...", "details": {"resource": "email"}}}
```

`ApiException` (thrown through `notFound()`, `forbidden()`, `invalidRequest()`, `conflict()`,
`unauthenticated()`) is turned into that by `installApiErrorHandling()`, which also covers
unmatched routes, unreadable bodies and anything that escapes a handler. A test that mounts a
route on its own `testApplication` installs it too, or an `ApiException` shows up as a bare 500.

Two things the OpenAPI compiler plugin forces on this package, both of them build failures rather
than warnings when ignored: nothing a route handler reaches may be **generic**, and a helper it
reaches must not be called several times from the same handler. That is why the resolvers are
written out per resource instead of sharing one lookup.

## Database access

Classic Exposed: **the query sits where it is needed.** There is no repository layer and no
interface between a route, a job and the tables -- a handler opens a transaction and writes its
own query.

```kotlin
val mails = call.database().query { Email.find { Emails.imapAccount eq accountId }.toList() }
```

- `OvermailDatabase.query { }` is the only entry point. It runs `suspendTransaction` on
  `Dispatchers.IO`, because the JDBC driver blocks the thread it is called on and that thread
  must not be a Netty event loop.
- Reads are plain blocking calls inside that block: `Query` is an `Iterable`, so `map`,
  `firstOrNull` and `toList` are the normal collection functions, not flow operators.
- Nothing observes the database. A read returns the state at that moment; there is no
  subscription and no reload, so anything that has to stay current polls (see `ImporterManager`).

## DAO entities

`database/models/` holds one file per table with the `UuidTable` object **and** its
`UuidEntity`, e.g. `Users` and `User`. The entity is the model -- there is no separate domain
class and no mapper.

```kotlin
class Email(id: EntityID<Uuid>) : UuidEntity(id) {
    companion object : UuidEntityClass<Email>(Emails)

    var subject by Emails.subject
    var sender by EmailUser referencedOn Emails.sender
    val recipients by EmailRecipient referrersOn EmailRecipients.email
}
```

Two things to keep in mind, both of them the price of the DAO:

- **An entity is bound to its transaction.** Its own columns were read with the row and stay
  readable afterwards -- that is what lets the session principal be a `User` (see
  `auth/SessionAuthentication.kt`). A reference, a `referrersOn` collection, a write or
  `refresh()` goes back to the database and throws outside `query { }`. Anything that outlives a
  transaction takes a snapshot instead, like `ImapConnection` in the importer.
- **Loading an entity reads every column**, `Emails.rawContent` included, which is the whole mail
  source. A listing that does not need it selects its columns through the DSL, see
  `http/stack/stackSocket.kt`.

Mixing the DSL into DAO code is fine and sometimes the point: the importer uses
`insertIgnoreAndGetId` for the address it may be inserting concurrently with another account's
importer, because `EmailUser.new` would throw on the unique index instead.

## Importer

`jobs/importer/` brings mail from IMAP into the database. Five parts, each with one job and each
tested on its own:

| Part | Job | Knows nothing about |
|---|---|---|
| `ImporterManager` | one importer per account that can have one; `reboot`/`stop` for the routes | IMAP, mails |
| `MailboxImporter` | *when* a folder is read: the poll timer and, with push, `IDLE` | the database |
| `FolderSynchronizer` | *which* mails of a folder are new, by UID | what happens to a mail |
| `EmailImportPipeline` | what happens to one mail: `EmailInserter`, then every `ImportStep` | IMAP |
| `EmailInserter`, `ImportStep`s | one thing each: store, preview, index, classify, download images, notify | each other |

- **A pass reads only what is new.** `ImapFolderCursors` holds the last UID dealt with per account
  and folder; a pass fetches `UID n+1:*`. No cursor, or a changed `UIDVALIDITY`, reads the folder
  from its start, which is safe to repeat: `EmailInserter` recognises a stored mail (account, send
  second, subject) before it downloads the body.
- **The cursor never passes a mail that failed.** A failure stops the pass and the next one starts
  at that mail; after three passes on the same mail it is left behind, so one mail cannot hold up
  its folder for good. A mail that can never be stored (no `From`, no `Date`) is `Rejected` and
  skipped at once.
- **A mail is imported whole or not at all.** The pipeline runs under `NonCancellable`; stopping an
  importer takes hold between two mails. A step failing after the insert is logged and costs the
  other steps nothing -- the mail would never come through again.
- **One writer per account.** The folders of an account take turns on one collector, and the
  manager awaits the old importer before it starts a new one. The dedup key has no unique index,
  so this is what keeps a mail from being stored twice.
- **A new follow-up is a new `ImportStep`** in the list in `AppModule.kt`; the order there is the
  order they run in. It is a span and a duration under its class name without doing anything
  for it, see [Telemetry](#telemetry).
- **Tests fake the mailbox, not the database.** `MailClient`/`MailFolder` are kamel's interfaces
  and `ImporterFixtures.kt` has in-memory ones; mails are built with `KamelEmail.parse(raw, uid,
  flags)`. Timing is tested on virtual time (`runTest`), everything that stores on H2.

## Search

`GET /api/emails/search` finds mails by words that may be spread over subject, sender, recipients,
attachment names, text and the month a mail was sent in. `data/search/` holds it:

| Part | Job |
|---|---|
| `SearchText.kt` | how text is folded into words; the index and a query go through the same functions |
| `EmailSearchIndexer` | writes `EmailSearchEntries` and `EmailSearchWords`: an `ImportStep`, the re-import, and a backfill at startup |
| `searchEmails` | which mails, in which order |
| `SearchQuery` | the words and their `von:`/`an:`/`tag:` prefixes, what is marked in a result, and the excerpt |
| `searchSuggestions` | the people and labels what is typed may mean: `GET /api/emails/search/suggestions` |

- **The index stores words with one space around each**, so `LIKE '% word %'`, `'% word%'` and
  `'%word%'` ask for a whole word, a beginning and a part. On Postgres a `pg_trgm` index answers
  that; without the extension (and on H2) the same query reads every mail.
- **Raise `EmailSearchIndexer.VERSION` whenever a mail is read differently** -- the folding, the
  fields, `readableBody` -- or older mails keep what they were indexed with.
- **A word is only corrected when hardly any mail has it**, and only to words in the user's own
  mails (`EmailSearchWords`). Numbers are never corrected.
- **A person or label is a filter by id** (`from`, `to`, `with`, `labels` on the search), a prefix
  is one by text: `von:anna` narrows the search while it is typed, before anybody was picked.
- **Labels are not in the index**, they change without the mail: `tag:` is resolved into label ids
  with every search.
- **In the web app the search is `lib/app/search/EmailSearchViewModel`**: it decides what every key
  does, the focus stays in the input throughout, and `HeaderSearch` only hands the keys over.
- **The assistant searches with it too**: `SearchEmailsTool`'s `text` is this search. What the search
  bar hands over is a chat message with the purpose `search`; the instructions that go with it are
  `ChatAgent.SEARCH_INSTRUCTIONS`, which neither the chat nor its name shows.
- **Not the listing's `query`**: that one filters with `TextSearch`, which the app mirrors word for
  word to filter its cache.

## Push

`jobs/push/` sends pushes to the app. Three parts:

| Part | Job | Knows nothing about |
|---|---|---|
| `PushNotifications` | one function per occasion (`newEmail`, `ping`): which message, to whom | Firebase, tokens |
| `PushQueue` | resolves a `PushTarget` into devices, sends, retries, forgets dead tokens | what a message means |
| `PushSender` | hands one push to Firebase (`FcmPushSender`, the HTTP v1 api) | sessions, the database |

- **A push never carries content**, only a `type` and ids: it travels through Google. A new kind
  is a subclass of `PushMessage`, a function in `PushNotifications`, and the same subclass in the
  app.
- **A device is an Android session with a `firebaseInstallationId`** (`Session.Client.Android`), the
  Firebase Installation ID the app registered with (registration tokens are deprecated), set by the
  app through `PUT /api/users/me/sessions/current/firebase-installation-id`.
- **Push is optional.** The service account is `data/firebase-service.json`, next to the config
  file; without it `PushSender.Disabled` stands in and nothing is queued.
- **The queue is in memory.** A push lost in a restart costs a notification, not a mail.

## Telemetry

The server exports traces, metrics and logs over OTLP (http/protobuf) with the OpenTelemetry Java
SDK. `telemetry/Telemetry.kt` builds it from the `telemetry` section of the config:

```json
"telemetry": {
  "endpoint": "http://localhost:4318",
  "headers": {"Authorization": "Basic ..."},
  "service_name": "overmail",
  "resource": {"deployment.environment.name": "production"}
}
```

Only `endpoint` is required, without the path of a signal. **Without the section the no-op
instance stands in**, so nothing that records has a case for telemetry being off, and a test gets
it for free.

- **`OpenTelemetry` comes out of the container** like everything else; nothing uses
  `GlobalOpenTelemetry`. A part that records a lot gets a class of its own that owns the
  instruments and the names (`ImporterTelemetry`), so the code it sits in says what happened and
  not how it is kept.
- **A span in a coroutine is `tracer.span("name") { }`** (`telemetry/Spans.kt`). OpenTelemetry
  keeps the current span per thread and a coroutine does not stay on one; the helper carries it
  across suspension points and into `query { }`. A span started and made current by hand is lost
  at the first suspension.
- **What ends is a span, what is held open is a number.** A span is exported when it ends, so a
  connection, an `IDLE` or a running importer is an up-down counter, not a span.
- **Most passes leave no trace.** A pass that finds nothing new is counted and nothing else; a
  pass that reads a folder from its start is one span without children. Only a pass in between is
  a trace with a span per mail, its insert and every `ImportStep`. A pass after an `IDLE` event
  fetches without asking `STATUS` first, so one that finds nothing is a span without children,
  still counted as unchanged.
- **Attributes carry ids, never content**: no subject, no address. The same rule as for a push.
- **Logs need nothing**: everything that goes through slf4j is exported, with the trace it was
  written in. The appender is attached in code, not in `logback.xml`.
- **HTTP and the JVM are instrumented by libraries** (`KtorServerTelemetry`, `RuntimeTelemetry`).
  Their release and the SDK's move together, see the note in `libs.versions.toml`: a newer SDK
  under an older instrumentation fails at runtime, not at compile time.
- **Tests assert on what was recorded** with `InMemorySpanExporter` and `InMemoryMetricReader`
  from `opentelemetry-sdk-testing`, see `ImporterTelemetryTest`.

## Conventions
### General
- Comments and identifiers in English, KDoc only where the *why* is non-obvious.

### Backend
- Table names are plural snake_case (`imap_accounts`, `email_recipients`).
- Register new tables in `OvermailDatabase.init()`, parents before children, and put the entity
  in the same file as the table.

### Frontend
- Always use Bun instead of npm, yarn etc.
- Use svelte-i18n for all user-facing text in the ui. Use the correct plurals. Add english (fallback) and german. Nest objects by route, e.g. `auth.signin.title`, `auth.signin.button`.
- Catalogs are `web/src/lib/i18n/locales/{en,de}.json`; the locale is decided in `+layout.server.ts`
  (cookie, else `Accept-Language`) and applied in `+layout.ts` before anything renders, so ssr and
  hydration agree. Plurals are ICU: `{count, plural, one {# mail} other {# mails}}`.

## Verify

```
./gradlew :server:compileKotlin
./gradlew :server:test          # session auth against an in-memory H2, no Postgres needed
./gradlew :server:runServer     # creates the schema, talks to the shared dev DB
./gradlew :server:runServer --args="--fake-ai"   # the assistant replays the newest recorded answer
                                                # to every question; --fake-ai=<chat id> picks one
curl localhost:8080/api/health
curl localhost:8080/api/swagger/documentation.json
```

For the app:

```
./gradlew :app:android:assembleDebug              # Android
./gradlew :app:shared:compileKotlinIosSimulatorArm64   # iOS, without Xcode
./gradlew :server:buildFatJar                     # what the Docker image runs
```

To exercise only the HTTP layer, run a throwaway main that starts `embeddedServer(Netty, ...) {
configureRouting() }` via `-PmainClass=...`; that keeps the shared database and the IMAP
importers out of the loop.
