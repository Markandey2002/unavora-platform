# IMAGE_LOADING_AUDIT.md — why photographs looked missing, and what changed (2026-11-13 → 2026-11-14)

## 1. Root causes found

Each item below was checked against the local stack: API media URLs, `next.config` `remotePatterns`, network
responses and image decoding. Every real photograph loads and decodes. The blank areas had these causes:

| # | Cause | Evidence | Fix |
|---|---|---|---|
| 1 | **Local test fixtures.** Records titled "E2E Launch/Listing …", published by earlier end-to-end runs, carry 69-byte placeholder uploads that the browser cannot decode | `/api/v1/public/media/<id>.png` returns 200 `image/png` with 69 bytes; `naturalWidth = 0` | Local only, never in production. The records are kept (deleting them needs approval) and now show the labelled fallback (fix 3) |
| 2 | **No failure state.** A photo that failed to load left a blank or broken-icon area | Browser review | `SafeImage` (fix 3) |
| 3 | **Missed failure before hydration (found 2026-11-14).** A server-rendered `<img>` that fails before React attaches its handlers never fires `onError` again. The photo stayed invisible (opacity 0) with no fallback | responsive.spec image test: two `<img>` with `complete && naturalWidth === 0` still on the page | `SafeImage` now reads the element's real state when it mounts (`img.complete` + `naturalWidth`), so a photo that loaded or failed early becomes "loaded" or "failed" |
| 4 | **Representative photos.** Licensed stock is captioned "Representative image" and never used for a listing or project | `lib/assets.ts` (`kind: "licensed-stock"`) | Unchanged; verified |

Checked and **not** a cause:
- media host and `remotePatterns` (the API media origin is allowed);
- local IPs (`dangerouslyAllowLocalIP` only when the media origin itself is local);
- HTTP/HTTPS mixing, signed URL expiry (public media URLs are not signed), CORS, file-name case, extensions;
- primary-image ordering;
- zero-height containers (every card image sits in a fixed aspect-ratio box).

## 2. How images load now

- **`SafeImage`** (`components/site/SafeImage.tsx`) wraps `next/image`:
  - fixed box (width/height or `fill` inside an aspect-ratio container), so nothing shifts while loading;
  - soft pulsing background while loading;
  - fade-in when decoded;
  - a "Photo unavailable" panel with the image's alt text when it genuinely fails.
  It never substitutes another photograph. Used in the gallery, property cards, project cards and showcase cards.
- **Responsive delivery:** the Next image optimiser serves AVIF/WebP at the requested width.
  - Card `sizes`: `(min-width:1536px) 25vw`, … down to `85vw` on phones.
  - Hero: `preload` + `fetchPriority="high"`.
  - Everything below the fold is lazy, including off-screen carousel cards.
- **Alt text:** listing/project photos use the record's caption or title. Representative images carry their own
  English/Hindi alt. Decorative marks use `alt=""` inside `aria-hidden` wrappers.
- **Founder portrait** (2026-11-14): the owner's photograph, metadata removed, served from `public/images/people/`.
  It is framed at its own proportions (nothing cropped).
- **Private media:** owner uploads and originals stay private. Only director-approved, scanned files are copied to the
  public media store under a new key.

## 3. Checks

| Check | Where | Result (2026-11-14) |
|---|---|---|
| Broken-image checker: 14 pages × 2 widths; HTTP status, decode, natural and rendered size, alt, failed requests; scrolls every carousel so lazy images load | `node scripts/check-images.mjs` | Every real image decodes; only the E2E 1 × 1 fixtures are reported (separately) |
| Home + listing: every `<img>` in `main` decodes, after scrolling the whole page | `e2e/responsive.spec.ts` | Pass (mobile + desktop); E2E fixtures noted, not counted |
| Simulated storage/CDN failure (all optimised image requests aborted): cards keep their size and show the labelled fallback | same | Pass (fallback > 100 px tall, label "Photo unavailable") |

## 4. Remaining

- **Local leftovers:** the E2E records stay published locally until you approve
  `infra/local/cleanup-test-data.sql` (it archives them; nothing is deleted). They do not exist in production.
- **Production media:** real CDN/S3 delivery and cache headers are untested here (no staging infrastructure). The
  public media URL is configurable (`MEDIA_PUBLIC_URL`).
