# Architecture

Developer notes for Demento, the shopping list app (code name and package: Einkaufsliste,
`de.jw.einkaufsliste`). The product plan (German) is in
`/mnt/project-files/plan/shopping-list-app-plan.md`.

## Builds

| Build | Path | Needs | Command |
|---|---|---|---|
| `core` | `core/` (own Gradle build, included via `includeBuild`) | JDK 17 or 21, Maven Central | `./gradlew -p core test` |
| `app` | `app/` | Android SDK 35 (`ANDROID_HOME` or `local.properties`) + Google Maven (`dl.google.com`) | `./gradlew :app:assembleDebug` |

The wrapper is Gradle 8.14, which does not run on JDK 25 (Gradle 9.1+ does).

CI (`.github/workflows/apk.yml`, GitHub Actions) runs the `core` tests and
`:app:assembleRelease` on every branch push and attaches `demento.apk` to the run as the
artifact `demento-apk`. Pushes to `main` (and to `einkaufsliste-app` until it is
merged) also replace the public release `apk`, so
`releases/latest/download/demento.apk` is always the newest build (the same file is also
published as `einkaufsliste.apk`, the app's first download link). A failed build
posts the Gradle errors as a separate check run named "Build-Fehler". `versionCode` is the
Actions run number (1 for local builds).

There is no release key yet: release builds are signed with the debug key of the machine
that builds them. On CI that key is new for every run, so an update may need an uninstall
(the user keeps the list with "Liste sichern").

`core` is pure Kotlin/JVM: everything that can be tested without a phone lives
there. `app` depends on it as `de.jw.einkaufsliste:core` (composite build).

## Stack

Kotlin 2.1, Jetpack Compose (BOM 2024.12.01, Material 3), Navigation Compose
(string routes), Room 2.6 (KSP), DataStore, WorkManager, CameraX + ML Kit barcode
(bundled model, offline), Play Services Location (fused location, geofencing),
OkHttp, kotlinx.serialization (JSON parsing in `core`). minSdk 29, target 35.

No DI framework: `AppContainer` holds everything; get it with
`context.appContainer`. Screens take the container as a parameter.

## Conventions

- All user-facing text is German and written inline in Kotlin (the app is German
  only; `strings.xml` holds just `app_name`).
- Code identifiers and comments are English.
- ViewModels: `viewModel { FooViewModel(container) }`; state via `StateFlow` and
  `collectAsStateWithLifecycle()`.
- Network calls go through `OkHttpClient.fetch()` (`data/net/Http.kt`), which sets
  the User-Agent OSM and Open Food Facts ask for.
- Number formatting that ends up in URLs or queries must use `Locale.ROOT`.

## Packages and ownership

| Package | Content |
|---|---|
| `core/.../core/model` | Domain data classes shared by everything |
| `core/.../core/catalog` | German default categories, shop-tag labels, `CategoryGuesser`; `Assortment`, `StoreCatalog`, `AssortmentGuesser` for matching |
| `core/.../core/match` | `ShopMatcher` |
| `core/.../core/notify` | Quiet hours and per-shop cooldown |
| `core/.../core/geofence` | Which shops get a geofence |
| `core/.../core/osm` | Overpass query/parser, `opening_hours` evaluation |
| `core/.../core/products` | Open*Facts URL, parser, category mapping, barcode check digits |
| `core/.../core/gemini` | Gemini request body, response parsing, German error messages; `GeminiModels`: model list parsing, filter and order for the model picker |
| `app/.../data` | Room, DataStore settings, API key store, HTTP helper, repositories, `MatchService`, `AssortmentService` |
| `app/.../ui` | Theme, navigation, notification channels, shared `CategoryPicker` |
| `app/.../feature/list` + `categories` | List screen with Unterlisten, add/edit, category editor |
| `app/.../feature/scan`, `photo`, `products`, `gemini`, `camera` | Barcode scanner, photo capture, lookups; `camera` holds camera permission handling, CameraX preview binding and the add-item bottom sheet |
| `app/.../feature/shops` | Overpass download + cache (`ShopRepository`), "In der Nähe" screen |
| `app/.../feature/background` | Location, WorkManager, foreground service, geofences, notifications, purchase learning |
| `app/.../feature/settings` | Settings screen, permissions flow, Samsung battery setup |

## App icon

The launcher icon (brain with a lightning bolt) is an adaptive icon made of vector
drawables. Its masters are the SVGs in `docs/icon/` (foreground, monochrome for themed
icons, the 24 dp notification icon; background colour in `background.txt`). After changing
one, regenerate the drawable, e.g.
`python3 docs/icon/svg2vd.py docs/icon/foreground.svg app/src/main/res/drawable/ic_launcher_foreground.xml 108`
(monochrome: `ic_launcher_monochrome.xml`, 108; notification: `ic_notification.xml`, 24) and
copy the background colour into `ic_launcher_background` in `res/values/colors.xml`.
The converter accepts only the SVG subset it documents and fails on anything else.

## Data model

See `app/.../data/db/Entities.kt`. Categories have a stable `slug` (defaults from
`CategoryCatalog`, `custom_<uuid>` for user ones) and comma-separated `osmTags`, which
version 1 matched shops by and which are now only kept for backups (as is the item's
`pinnedShopId`). Items reference a category (`SET NULL` on delete; the repository moves
items to "Sonstiges" first). Shops are cached OSM objects with id `node/123`.
`assortment_cache` (database version 2, `MIGRATION_1_2`) holds Gemini's answer per
normalized item name.

The default categories are inserted by `CategoryRepository.ensureSeeded()` (started in
`EinkaufApp.onCreate`, once per process behind a mutex). Every category read of the
repository (`observeAll`, `getAll`, `idForSlug`) waits for it, so on a fresh install no
screen, photo or barcode lookup sees an empty table and saves an item without Unterliste.
"Standard-Unterlisten wiederherstellen" (menu of the category editor,
`CategoryRepository.restoreMissingDefaults()`) brings back deleted defaults by slug, after
the existing ones; a hand-made category with the same name takes over the default slug
instead of getting a twin.

Backup ("Liste sichern" in the settings): JSON `{"format":"einkaufsliste","version":1,...}` with categories and items only (`core/.../core/backup`); import merges by slug and skips items already on the list.
This is the only backup: Android Auto Backup and device-to-device transfer are off
(`allowBackup="false"`, `res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`),
because the database holds the purchase history and the settings hold the location of the
last shop download.

## Navigation

String routes in `ui/navigation/AppNavHost.kt`. The settings take an optional section
(`settings?section={section}`); `Routes.settings(Routes.SECTION_GEMINI)` opens them at the
Gemini key (used by the photo screen). Settings and "In der Nähe" link to each other;
`openOrReturn` goes back to the other one when it is already on the back stack.

## Matching ("a shop nearby has the product")

Shops do not publish stock, and nobody assigns items to shops. Matching goes by
assortment ("Sortiment", `core/.../catalog/Assortment.kt`, a fixed list of product kinds
finer than the Unterlisten):

1. Each item gets its assortments from `AssortmentService.resolve`: Gemini's cached
   answer for the normalized name if there is one, else `AssortmentGuesser.guess` (German
   keyword tables, longest keyword wins, falling back to the item's Unterliste). In a name
   with "für"/"fürs", "zum", "zur" or "gegen" the part after it decides when it names pet,
   bicycle, car or household-cleaning products ("Shampoo für den Hund"), else the part
   before it ("Batterien für die Fernbedienung"). Gemini
   (`GeminiApi.buildAssortmentRequest`, only the name is sent) is asked once per name when
   the item is added or edited and, for items added offline, by a backup import or before
   a key was saved, at the end of each check (at most 5 per check, see below). Setting
   "Artikel mit Gemini einordnen", on by default, needs a key; while it is off, the cached
   answers are ignored and the keyword tables decide. Answers are re-asked after 180 days.
2. Each shop gets its assortments from `StoreCatalog.assortmentsOf`: about 100 German
   chains by `brand`, then `name` (whole words, restricted to fitting OSM tags so a bakery
   called Müller is not the drugstore), else the generic assortment of its OSM tag.
   Medicines only match `amenity=pharmacy`. `StoreCatalog.isBroad` marks the shops with a
   full range: full-range supermarkets (Rewe, Edeka, Tegut ...), hypermarkets (Kaufland,
   E center, Globus ...) and department stores, and among the other shops those tagged
   `shop=department_store`, `hypermarket`, `general` or `supermarket`. Discounters and
   variety stores (Action, TEDi ...) are not broad.
3. A shop in the search area (the pill along the way moved, see "Background check") matches
   an item when it sells one of the item's assortments.
   An item the app could not classify matches only broad shops (full-range supermarkets,
   hypermarkets, department stores). An item also matches every shop it was bought at
   before (purchase history, recorded when an item is ticked off within ~75 m of a shop).
4. Shops are ranked by number of matched items, learned matches and known chains weigh
   extra, then distance from where the user is now. Duplicate OSM objects for the same shop
   are merged. `MatchService.matchesIn` runs the matcher on `Dispatchers.Default` ("In der
   Nähe" calls it from the main thread, with up to 5 km of city shops).

The item dialog shows "Wird automatisch gesucht" with the assortments and example chains
(`StoreCatalog.exampleChains`), so the user sees where an item will be looked for.

## Background check

Settings: interval (1, 2, 5, 10, 15, 30, 60 min; default 15), radius (default
1 km), quiet hours, opening hours, per-shop cooldown. Every check matches all open items
against every cached shop in the search area again, so a new item is looked for at the next
check.

Search area: each check (except geofence checks) locates the user twice, 30 s apart, with
precise location (`LocationProvider.locateWithMovement`). The two fixes give a line and a
speed estimate (`Movement`); the area is every point within the radius of that line, two
circles joined along their edges, a "pill" (`SearchArea`, `GeoMath.distanceToSegmentMeters`).
A way no longer than the two fixes' accuracies added up is location noise: standing still,
speed 0, a circle around the newer fix (`Movement.isStill`). The area is also the circle
around the newer known position without precise location, when a fix fails, when a fix is
less accurate than 50 m or has no accuracy (`Movement.MAX_ACCURACY_METERS`; a coarse cached
first fix is first replaced by a newly computed GPS fix, and a first fix still too coarse
skips the second), when the fixes are more than 60 s apart (the phone slept during the
wait), or for a jump of the location (faster than about 300 km/h).
The foreground service holds a partial wake lock during each check, since a foreground
service does not keep the CPU awake; WorkManager jobs hold their own. Geofence checks use
the event's location as a circle, since their broadcast must finish within seconds; the
"In der Nähe" screen also searches a circle around the current position. Distances shown
and the ranking go by the current position (the pill's end). "Jetzt prüfen" reports the
speed estimate ("Keine messbare Bewegung" when standing still).

Version 1 stored every setting on each save, including its default radius of 500 m.
`SettingsUpgradeMigration` (a DataStore migration; each step runs once) turns a stored
500 m into 1 km and, for users who already had a Gemini key, turns "Artikel mit Gemini
einordnen" off (they were told only photos go to Gemini); marker `upgrade_v2_done`. Step 3
(marker `upgrade_v3_done`) replaces the old default model `gemini-2.5-flash` with the new
default: since September 2026 Google lets only keys that used the 2.5 models before call
them, while still listing them for every key.

Gemini model: one setting for photos and item names, default `GeminiApi.DEFAULT_MODEL`
(`gemini-3.8-flash`, Google's recommendation for new projects in October 2026). The picker
in the settings offers Google's model list for the stored key (`GeminiClient.listModels`,
filtered by `GeminiModels.isPickable` to models that answer `generateContent` with text),
or `GeminiModels.KNOWN` without a key or when the list cannot be loaded, plus a free-text
entry for unlisted names. "Prüfen" (run after every pick while a key is stored) classifies
a sample item with the real request (`GeminiApi.buildAssortmentRequest`), because reading
a model's details succeeds for models the key may not use, and some models reject JSON
answers (`GeminiApi.isUnsuitableModel`). Requests set a temperature only for Gemini 1.x and
2.x models (`GeminiModels.acceptsTemperature`); Google asks to keep the sampling defaults
from Gemini 3 on.

- Interval >= 15 min: WorkManager unique periodic work.
- Interval < 15 min: foreground service of type `location` with a permanent
  notification, driven by fused location updates at that interval; WorkManager
  15 min stays scheduled as a backup in case the service gets killed.
- In both modes: geofences (radius = setting) around the nearest matching shops
  (max 90), refreshed on each check, re-registered after boot.
- Each check: two locations 30 s apart -> refresh shop cache if needed (Overpass, download
  radius max(3 km, 4x radius) up to 10 km, must cover the circle around the pill, refresh
  after 7 days or when leaving the downloaded area) -> match in the pill -> filter closed
  shops / quiet hours / cooldown ->
  notify (max 3 shops per check) -> update geofences -> classify left-over items with
  Gemini. Gemini comes last so no request delays a notification; its answers count from
  the next check. Checks started by a geofence skip it (the broadcast must finish within
  seconds), and "Jetzt prüfen" starts it without waiting.
- The foreground service is started only when background location is granted
  or the app is in the foreground; otherwise only the 15-minute WorkManager
  backup runs (Android 14 refuses a location foreground service started from
  the background without "Immer zulassen"). Failures are caught.
- Geofences are re-registered only when the set of shops or the radius changed,
  or after 3 h, and checks started by a geofence do not re-register. Each
  registration fires ENTER for shops the user is already inside
  (`INITIAL_TRIGGER_ENTER`), so this prevents a loop.
- After boot or an app update, one check is enqueued with a 1-minute delay
  (geofences are lost on reboot).
- A purchase is recorded only with a location fix of 100 m accuracy or better.

## External services

| Service | Used for | Data sent |
|---|---|---|
| Overpass API (OpenStreetMap): `overpass-api.de`, fallback `overpass.private.coffee` | Shop locations | Approximate area (center rounded to 3 decimals, about 100 m, + radius) |
| Open Food Facts and sister DBs (Open Products/Beauty/Pet Food Facts) | Barcode -> product name | The barcode |
| Gemini API (user's own key) | Photo -> name + category | The photo and the names of all categories, including the user's own (`GeminiApi.prompt`) |
| Gemini API (user's own key, "Artikel mit Gemini einordnen"; on by default, off for users who had a key before the setting existed) | Item name -> assortments | The item name only, once per name (`GeminiApi.assortmentPrompt`) |
| ML Kit barcode scanning (bundled model) | Reading barcodes on the device | No images; per Google's ML Kit disclosure, usage and performance metrics (device model, app version, error codes) |

Attribution shown in the app: "Kartendaten © OpenStreetMap-Mitwirkende (ODbL)",
"Produktdaten: Open Food Facts und Schwesterprojekte (ODbL)". The README's table of data
leaving the phone must match this one.
