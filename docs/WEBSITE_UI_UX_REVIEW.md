# WEBSITE_UI_UX_REVIEW.md — premium website experience (2026-11-09)

Status: **implemented locally, not committed** (awaiting owner approval). Built in four phases from the owner brief
"Premium Website Experience Redesign": A design system, header, hero and homepage; B discovery; C about, partner,
owner, Insights, media and contact; D CMS/CRM, SEO, accessibility, performance and QA. Everything below was executed
against the local production build (`next build` + `next start`) with the local API, PostgreSQL and Keycloak.
Test evidence: TEST_RESULTS §14. Competitor study: COMPETITOR_UI_UX_ANALYSIS.md.

Screenshots: `docs/ui-review/premium/` (this release). The previous release (`7f8f9e2`) is in `docs/ui-review/after/`
and serves as "before" here. All listings in screenshots are `[SAMPLE]` synthetic data.

## 1. Before → after

| Area | Before (`7f8f9e2`) | Now |
|---|---|---|
| Hero | navy panel, inline search | full-bleed licensed photo (labelled "Representative image"), new headline, two clear actions; phone: one-tap property finder sheet instead of a long form |
| Header | all links from 1024 px (overflowed at 1024) | desktop nav from 1280 px, drawer below; active page marked; "List your property" under Properties; Insights only when content exists |
| Categories | text tiles | four photographic tiles (labelled representative photos) |
| Listings | newest only | sort by newest, price low→high, high→low, featured; director chooses featured homepage listings |
| Property detail | single illustration | photo gallery and floor plans when media exist (illustration otherwise), save to favourites, city-page and map links |
| Projects | list | status filter (planned / under construction / ready to move / completed), developer name |
| Locations | home cards only | city pages `/locations/{city}` with CRM-managed introduction and the city's listings (only for cities with public listings) |
| Owners | none | "List your property" with up to 5 private photos → CRM review → director decision; never auto-published |
| Customer account | profile + WhatsApp | plus saved properties, my enquiries (customer-facing status), my site visits |
| Content | none | Insights (articles + videos, categories, search, sharing, JSON-LD), consented testimonials, all managed in the CRM |

## 2. Screenshots

**Homepage, desktop (1440 px)** and **mobile (390 px)**

![Home desktop](ui-review/premium/home-1440.jpg)
![Home mobile](ui-review/premium/home-390.jpg)

**Property search**: ![Search desktop](ui-review/premium/search-1440.jpg) ![Search mobile](ui-review/premium/search-390.jpg)

**Property detail**: ![Detail desktop](ui-review/premium/detail-1440.jpg) ![Detail mobile](ui-review/premium/detail-390.jpg)

**New launches (projects)**: ![Projects desktop](ui-review/premium/new-launches-1440.jpg) ![Projects mobile](ui-review/premium/new-launches-390.jpg)

**About**: ![About desktop](ui-review/premium/about-1440.jpg) ![About mobile](ui-review/premium/about-390.jpg)

**Contact**: ![Contact desktop](ui-review/premium/contact-1440.jpg) ![Contact mobile](ui-review/premium/contact-390.jpg)

**Customer account** (mock Google sign-in, one saved property): ![Account desktop](ui-review/premium/account-1440.jpg) ![Account mobile](ui-review/premium/account-390.jpg)

Also: [Insights](ui-review/premium/insights-1440.jpg), [City page, Lucknow](ui-review/premium/location-lucknow-1440.jpg),
[List your property, mobile](ui-review/premium/list-your-property-390.jpg).

## 3. Pages completed

Public: home, all properties, residential, commercial, plots, property detail, projects (list + detail), city pages,
about, channel partner, list your property, Insights (list + article/video), contact, customer account, privacy,
terms, 404/error/loading. English and Hindi throughout.

CRM (staff): Owner submissions (list, detail with private photos, review, director decision) and Website content
(Insights editor, testimonials, featured listings, city introductions, company facts and offices). Menu items appear
only for staff with the matching permission; employees are refused on content screens (tested).

## 4. Functional checks (all automated, all passing)

| Journey | How verified |
|---|---|
| Owner submits property with photo → lead + submission, no listing | Playwright + `PublicSiteContentIT` |
| Employee/director review → director approve; photo private (`no-store`) | Playwright (desktop) + IT |
| Director publishes Insight in CRM → visible on site with share links + JSON-LD | Playwright |
| Customer signs in (mock Google), saves a property, sees it in the account with enquiries | Playwright + IT |
| Price sort order; city page 200; unknown city 404 | Playwright + IT |
| Testimonial cannot be published without consent | IT (DB constraint → 409) |
| Earlier flows (search, enquiry, lead workflow, staff sign-in, customer sign-up) | full Playwright suite 59/59, flow scripts 19/19 + 25/25, `mvn verify` 94/94 |

## 5. Accessibility

Structural script (one h1, heading order, landmarks, skip link, labels, alt text, unique ids, 24 px targets) passes
on 12 pages at 320 px and 1440 px after fixing one small tap target. Contrast tokens from the previous release are
kept (AA). Videos do not autoplay (click to load). Keyboard use of the gallery and finder sheet was not separately
tested beyond the structural checks.
**Not run:** axe-core, screen-reader pass, Lighthouse.

## 6. Performance (lab measurements, `apps/web/scripts/perf-check.mjs`)

Mobile = 390 px, 4× CPU slowdown, ~9 Mbps / 150 ms latency, cold cache. Desktop = 1440 px, no throttling.

| Page | Mobile LCP | Mobile CLS | Mobile INP~ | Desktop LCP | Desktop CLS |
|---|---|---|---|---|---|
| Home | 1652 ms | 0.000 | 64 ms | 444 ms | 0.000 |
| Properties | 1300 ms | 0.000 | 24 ms | 368 ms | 0.000 |
| Property detail | 1076 ms | 0.000 | 16 ms | 384 ms | 0.000 |
| Projects | 792 ms | 0.000 | 0 ms | 204 ms | 0.000 |
| City (Lucknow) | 948 ms | 0.000 | 16 ms | 244 ms | 0.000 |
| Insights | 676 ms | 0.000 | 40 ms | 168 ms | 0.000 |
| List your property | 936 ms | 0.000 | 32 ms | 264 ms | 0.000 |
| About | 748 ms | 0.000 | 0 ms | 208 ms | 0.000 |
| Contact | 1012 ms | 0.000 | 40 ms | 144 ms | 0.000 |

All within Google's "good" thresholds (LCP ≤ 2.5 s, CLS ≤ 0.1, INP ≤ 200 ms). These are **lab** numbers on a local
server; field data needs real users after launch. INP is approximated from one click and one key press per page.
Home transfers ~0.66 MB on mobile (mostly the hero photo, served as responsive WebP by `next/image`).

## 7. Missing business assets (needed before launch)

- Real photographs of listings and projects (and the public media store to upload them).
- ~~Verified phone and email~~ **verified** (phone +91 91941 19150 since 2026-11-14, previously +91 83183 77108; info@anantinfrarealty.com; CONTENT_READINESS_CHECKLIST). Still pending: WhatsApp number, office addresses, legal details (RERA/CIN); the site shows none of these until marked verified in CRM → Company facts.
- Approved company copy (About, vision/mission) and real Insights articles.
- Testimonials with written display consent.
- Partner/developer logos with permission; social media URLs.

## 8. Not implemented (by design or pending decisions)

- ~~CMS for homepage banners/hero text, category tiles, SEO overrides, partner logos, careers page~~ done in round 2 (Director CMS).
- ~~Listing photo upload~~ done in round 2 (local disk adapters); S3/CDN public media storage still needs infrastructure approval.
- Malware scanning: pipeline and `clamd` adapter done in round 2; a real ClamAV / S3 scanning service is still required before staging.
- Turning an approved owner submission into a listing (manual CRM step by decision).
- Real Google sign-in and real WhatsApp: still mock only (not enabled without approval).
- Map embed: an OpenStreetMap link to the area is shown; no embedded map or exact address (privacy).

## 9. Known limitations

- Homepage Insights/featured sections refresh within 60 s (ISR), not instantly after a CRM change.
- Local test runs leave `E2E guide …` articles in the local database (CI uses a fresh database); archive them locally if they appear.
- `next start` warns about `output: standalone`; production will run the standalone server.
- Owner photos are stored on the API host's disk locally; staging needs a private S3 bucket.

---

# Round 2 — final website completion (2026-11-10, uncommitted)

Brief: "UNAVORA final website completion — video audit + UI/UX + authenticity + full functionality".
Audit: FINAL_VIDEO_AUDIT.md. Plan: WEBSITE_COMPLETION_PLAN.md. Journeys: WEBSITE_FUNCTIONALITY_MATRIX.md.
Business inputs: CONTENT_READINESS_CHECKLIST.md. Screenshots: `docs/ui-review/final/` (account screenshots from
round 1 in `docs/ui-review/premium/` remain valid; the account page only gained the new footer).

**The site is NOT production-ready**: malware scanning service, real media storage (S3/CDN), approved business
content (photos, contacts, projects, social accounts) and the final privacy notice are still missing.

## What changed (video findings → fixes)

| Video finding | Fix |
|---|---|
| [SAMPLE] listings/projects look like real records; counts of samples shown as "live figures" | `is_sample` on all public content; hidden from every public API unless the deployment is local/test; startup guard; red "Sample data" badge locally; figures strip removed |
| "E2E guide" articles public | tests archive their content; `infra/local/cleanup-test-data.sql` (+ read-only report) |
| New launches buried below categories | New Launches directly under the hero search (swipe carousel on phones), dedicated page with search, filters, pagination, empty state |
| Same illustration repeated on unrelated listings | honest "Photographs awaiting approval" placeholder; real photos only after scan + approval |
| Footer without social links/contacts | redesigned footer with official social icons, verified contacts, offices, hours, directions; collapses on phones |
| No way to put real content in | CRM listings/projects workflow, photo pipeline, Director CMS, Create Draft Listing |

## Screenshots

![Home desktop](ui-review/final/home-1440.jpg)
![Home mobile](ui-review/final/home-390.jpg)

[Property search](ui-review/final/search-1440.jpg) · [search mobile](ui-review/final/search-390.jpg) ·
[property detail](ui-review/final/detail-1440.jpg) · [detail mobile](ui-review/final/detail-390.jpg) ·
[New launches](ui-review/final/new-launches-1440.jpg) · [project detail](ui-review/final/project-detail-1440.jpg) ·
[About](ui-review/final/about-1440.jpg) · [Contact](ui-review/final/contact-1440.jpg) ·
[Insights](ui-review/final/insights-1440.jpg) · [City page](ui-review/final/location-lucknow-1440.jpg) ·
[Customer account](ui-review/final/account-1440.jpg) · [account mobile](ui-review/final/account-390.jpg) · [New launches mobile](ui-review/final/new-launches-390.jpg)

## Quality results (standalone server `node .next/standalone/server.js`)

| Check | Result |
|---|---|
| axe-core (WCAG 2.0/2.1/2.2 A+AA), 12 pages × 390/1440 | **24/24 pass** (after fixing ARIA on Insights filters and a keyboard-inaccessible scroll table) |
| Structural a11y script, 12 pages × 320/1440 | 24/24 pass |
| Keyboard (scripted): skip link, finder sheet, menu drawer, gallery viewer, footer accordion | pass (keyboard.spec.ts, journey B) |
| Screen reader | **not run** (no screen reader available to the agent) — owner/manual task with NVDA or TalkBack |
| Lighthouse mobile (8 pages) | Performance 86–96, Accessibility 100, Best practices 100, SEO 69* |
| Lighthouse desktop (8 pages) | Performance 99–100, Accessibility 100, Best practices 96 → fixed (logo rendition), SEO 69* |
| Lab Web Vitals (perf-check, 4× CPU, ~9 Mbps mobile) | mobile LCP 0.75–2.6 s, CLS 0.000, INP~ 24–168 ms (one 480 ms outlier not repeatable: 48/40 ms on reruns); desktop LCP 0.18–0.6 s |
| Overflow, 14 pages × 320/360/375/390/430/768/1280/1440/1920 | 0 real overflow (1280 px header overflow found and fixed); carousel flags are intentional swipe strips |
| Broken links/images crawl | 28 pages, 0 broken (language-switch 404s on detail pages found and fixed) |
| SEO script | pass (canonical, hreflang with real per-language slugs, OG, JSON-LD, sitemap 40 URLs, robots, 404) |

*SEO 69 only because the local build sends `Disallow: /` (non-production). Field (real-user) Core Web Vitals can only
be measured after launch.

## Known limitations

- Local photo scanning uses a **mock** scanner (EICAR test string only); `clamd` adapter exists and is unit-tested
  against a fake daemon, never against a real ClamAV.
- Approved media is served by the API from local disk (`/api/v1/public/media`), not S3/CDN.
- Google and WhatsApp remain mock (CONTENT_READINESS_CHECKLIST §4).
- Hindi wording is a draft; many records have English only (the language switch falls back to English).
- Docker Desktop on this PC stopped twice under load during testing; results above were re-measured after restart.

---

# Round 3 — illustrative showcase and CMS replacement (2026-11-12, uncommitted)

Source of truth for business facts: CONTENT_READINESS_CHECKLIST.md. Gap report and stage results: SHOWCASE_GAP_REPORT.md.
Status by category: LAUNCH_READINESS_REPORT.md.

| Area | Now |
|---|---|
| Content types | A real inventory (unchanged workflow) · B illustrative showcase (`showcase_items`, V18) · C local synthetic data (`is_sample`, now also on showcase items, V19) |
| Homepage order | hero + finder → New launches → Featured properties (real listings only; hidden when none) → Explore property styles (illustrative) → categories → locations → … |
| No real launch | "Discover upcoming opportunities": representative image + Register your interest (general project lead, no project id) |
| Showcase cards | "Illustrative example" label (navy/gold), disclosure above the cards, category chips; no price/size/date/RERA/availability; never in property search or structured data |
| CMS | CRM → Website content → Showcase: English/Hindi text, category, position, button, image from the approved library (replace any time), optional link to a published real property/project, desktop + phone preview, submit / publish / unpublish / archive, audit history |
| CRM | showcase and register-interest enquiries: source "Website - showcase / register interest", campaign, preferred location, no property id; the lead page shows source, campaign and location |
| Contact display | phone shown as "+91 91941 19150" (since 2026-11-14), links `tel:+919194119150`; mobile footer accordions stack tightly |

Known limitation (observed 2026-11-12): after a CMS change, a public page pre-rendered at build time may keep its
previous version until its 60-second refresh (seen on `/hi`; `/en` updated at once). The browser test allows that window.

---

# Round 4 — homepage first screen and New launches carousel (2026-11-13, uncommitted)

Brief: "Homepage above-the-fold and New Launch carousel correction" (reference: Team Aman Chawla first screen; structure
only, nothing copied). Measured with Playwright on the local standalone build (`fold.mjs`: element positions from the top
of the page, Chromium, device scale 1). Brand colours, logo, search API, CRM flow and showcase CMS unchanged.

## Measurements (desktop 1024–1920 px identical; px from the top of the page)

| Element | Before | After | Target |
|---|---|---|---|
| Header height | 81 (≥1280 px), 73 below | **73** (72 + 1 px border) at all widths | 68–76 |
| Hero height | 630 | **400** | 380–430 |
| Property finder height | 179 | **131** (title and sale note on one line, one row of fields + Search) | 130–155 |
| Finder top / overlap of hero | 583 / 128 | 409 / 64 | overlaps the lower edge |
| Section gap finder → New launches | 64–96 (section `py-16/24`) | 48 (`pt-12`) | 40–55 |
| "Newly Launched Properties" heading top @1920×1200 | 892 | **614** | ~570–650 |
| First card photo top @1920×1200 | 1022 | **683** (photos visible in the first screen) | visible |
| First card photo top @1440×900 | 1022 (below the fold) | **683** (in the fold) | visible |

Phones (finder is the existing bottom-sheet button inside the hero): heading top 512 @390×844 (was 556), first card 571
(was 697); 555 / 614 @360×780; 650 / 709 @320×700 (heading in the first screen, card just below). Tablet 768×1024:
hero 444, finder 212 (three columns), heading 723, card 784.

## Carousel (`components/site/Carousel.tsx`)

| Width | Cards fully visible | Arrows | Page overflow-x |
|---|---|---|---|
| 320–430 | 1 + peek of the next | hidden (native swipe, scroll snap) | 0 |
| 768 | 2 | shown when there is more | 0 |
| 1024–1920 | 3 | shown when there is more | 0 |

No autoplay. Arrow buttons are labelled ("Previous projects" / "Next projects"), keyboard-operable, disabled at the
ends, with a gold focus ring; the track is focusable (Left/Right keys scroll natively); mouse drag on desktop scrolls one
card without triggering the card link (verified: drag 413 px, URL unchanged); touch swipe verified with CDP touch events.
Smooth scrolling is turned off for `prefers-reduced-motion`.

## Content modes (no new content entity; existing projects and showcase items)

1. **Real approved projects** → "Newly Launched Properties", project cards with only approved facts (developer when
   verified, status, approved price), View all projects; fewer than three → a "More launches are on the way" card.
2. **No real launch, published illustrative "project style" showcase items** → "Explore Project Styles", every card
   labelled "Illustrative example", no status/possession/RERA/developer/price, Register interest (general CRM lead), a
   closing "Discover upcoming opportunities" card and the line "Representative images of project styles only, not
   specific launches". These items then leave the lower "Explore property styles" section (no duplicates).
3. **Neither** → the "Discover upcoming opportunities" panel with the inline Register-your-interest form (unchanged).

Production today is mode 3: the local demo showcase items are sample data (`is_sample`) and hidden. Mode 2 was reviewed by
temporarily un-flagging the four local project-style demo items; the flag was restored and verified afterwards (9 sample
items, public showcase API empty in production visibility).

## Screenshots (`docs/ui-review/fold/`)

| | Before | After |
|---|---|---|
| 1920×1200 first screen | [before](ui-review/fold/before-1920-first-screen.jpg) | [mode 2 carousel](ui-review/fold/final-styles-1920-first-screen.jpg) |
| 1440×900 first screen | [before](ui-review/fold/before-1440-first-screen.jpg) | [mode 2](ui-review/fold/final-styles-1440-first-screen.jpg) · [mode 3 Discover](ui-review/fold/final-discover-1440-first-screen.jpg) |
| 390×844 first screen | [before](ui-review/fold/before-390-first-screen.jpg) | [mode 2](ui-review/fold/final-styles-390-first-screen.jpg) · [after a swipe](ui-review/fold/final-styles-390-after-swipe.jpg) · [mode 3](ui-review/fold/final-discover-390-first-screen.jpg) |

At 1440×900 and 1920×1200 the New launches carousel now occupies the lower part of the first screen, as in the reference
site's first-screen hierarchy; previously it started below the fold at every desktop size except 1920×1200.

## Not changed

Other homepage sections, the mobile hero (only 12 px less top padding), the finder fields and their API, CRM enquiry
flow, showcase CMS, authentication. The Claude-in-Chrome extension is not connected in this session; the local result
is shown in the desktop app's browser pane and these Playwright captures of the same local site.

---

# Round 5 — brand replacement: UNAVORA ANANT REAL ESTATE (2026-11-13, uncommitted)

Owner brief "Replace old UNAVORA logo and brand name everywhere". Brand rules: BRAND_GUIDELINES.md. Decision D-044.

| Area | Change |
|---|---|
| Logo | New horizontal UA logo from `assets/brand/source/unavora-anant-real-estate-primary.png` (unaltered); exports by `assets/brand/make_brand_assets.py`; header 48–56 px (full logo from 640 px; monogram + text lockup on phones), footer/staff header on a light plate, About |
| Browser / sharing | `favicon.ico` (16/32/48, monogram), `icon.png` 512, `apple-icon.png` 180, `manifest.webmanifest` (192/512 icons), `opengraph-image.png` + `twitter-image.png` 1200×630; every public page now carries `og:image` and a large Twitter card (previously the page metadata dropped the default image) |
| Text | Site title "UNAVORA ANANT REAL ESTATE — INVEST IN A BETTER LIVING" (home, no duplicated brand), `| UNAVORA ANANT REAL ESTATE` elsewhere; hero eyebrow = brand, headline = tagline; About, footer, associations, structured data (`Organization`, article publisher), staff header and footer, Hindi transliteration |
| Data | V20: seeded `company.display_name` and `company.tagline` updated (only if unchanged), `company.website` recorded unverified; `company.legal_name` untouched |
| Not present (nothing to change) | e-mail templates, WhatsApp templates (mock OTP only), PDF templates — designed in COMMUNICATION_SYSTEM_DESIGN.md with the new sender name |
| Archive | Old UAI logo sheet, exports, icons and generator in `assets/brand/archive/uai-2026-11-08/` (generator disabled) |

Verification (local standalone build, Playwright Chromium): 10 routes (home en/hi, listing, detail, New launches, project,
About, Contact, account sign-in, staff login) plus signed-in customer account and director CMS, at 320/390/430/768/1440/1920
px — 0 pages with old brand text, old metadata or old logo files; 0 old-logo requests; 0 distorted or broken logos; 0 page
overflow. `brand.test.ts` fails the unit tests if old names, taglines or logo filenames return to the website source.
Screenshots: `docs/ui-review/brand/`.

## Update 2026-11-14 — large screens, responsive tests, image fallback (uncommitted)

| Area | Change |
|---|---|
| Large screens | Public content width 1280 px → **1408 px from 1536 px, 1600 px from 1800 px** (`--container-7xl` redefined inside `.site` only; staff screens unchanged); open-ended card grids 4 columns from 1536 px; headings scale with `clamp()` (capped); hero gets more room and an ultrawide crop. See RESPONSIVE_DESIGN_GUIDELINES.md |
| Carousel | New `data-autoplay="static"` state when every card fits (nothing to move). Behaviour documented in CAROUSEL_BEHAVIOUR.md |
| Images | `SafeImage` now detects a photo that loaded or failed **before hydration** (previously such a failure stayed an invisible, empty box). See IMAGE_LOADING_AUDIT.md |
| Founder page | `/about/founder` with the owner's photograph (D-048) |

Measured (Playwright, local production build): no page-level horizontal scroll on 12 pages × 12 widths (320–1920) +
4 landscape sizes; content width 1280 / 1408 / 1600 px at 1280 / 1600 / 1920; listing grid 3 → 4 columns; carousels four
across at 1920; carousels (stepped slides since D-049) move one card every 4.5 s, pause on hover/focus/touch, resume ~4 s after touch, loop
back to the first card, stay still with reduced motion; sticky bar hides over the form, a focused field and the footer.

Tests: tsc clean; Vitest 21/21; `next build` OK; new `responsive.spec.ts` all pass (mobile + desktop). Full Playwright
suite: 95 passed / 16 skipped / 3 failed — all three were test assumptions broken by carousels that now loop on
desktop (duplicate region name, case-sensitive label, duplicate cards) and were fixed in the tests; re-runs pass except
`completion-journeys` "director …", which fails intermittently on the footer Instagram link appearing/disappearing
after a CMS save (public cache timing; code unchanged since c37c825; it passed in the full run). Because it stops that
serial file, the "A. new launch" fix there is not yet re-verified, and the file's own clean-up step did not run, so
more "E2E …" test records are published locally.

Screenshots: `docs/ui-review/responsive/` (desktop 1280/1440/1920 home, New launches carousel 1920, featured 1440,
listing 1920, founder 1600; mobile 320/390/452 home, carousel, property detail, contact form, footer).

