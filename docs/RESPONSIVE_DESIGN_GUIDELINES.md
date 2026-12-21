# RESPONSIVE_DESIGN_GUIDELINES.md — how the public site adapts from 320 px to 1920 px (2026-11-14)

Scope: the public website (`apps/web/src/app/[lang]/(site)`, `components/site`). Staff/CRM screens are not covered and
are unaffected by the rules below.

## 1. Breakpoints and what changes

| Screen class | Width | Layout decisions |
|---|---:|---|
| Small phone | 320 | Single column; compact header (UA monogram + "UNAVORA ANANT / REAL ESTATE" lockup, menu button); hero CTAs stacked; finder opens as a bottom sheet |
| Phones | 360–452 | As above; hero CTAs side by side from 360 px; carousels show 1 card + peek with dots; sticky Call/Enquire bar on property pages; footer link groups collapse |
| Small tablet | 768 | Two-column card grids; carousel arrows (from 640 px); full logo (from 640 px); footer groups open |
| Tablet / compact laptop | 1024 | Three-column grids; property detail with the enquiry panel beside the content (sticky); bar removed |
| Desktop | 1280 | Full horizontal navigation with Properties/Projects/About dropdowns (from 1280 px — narrower widths keep the menu button so the header never overflows); finder as one horizontal row |
| Desktop | 1440 | Same layout, content 1280 px wide |
| Large desktop | 1600 | **Content width 1408 px (88 rem)**; four-column listing/project/insight grids; carousels four across |
| Full desktop | 1920 | **Content width 1600 px (100 rem)**; four columns; larger clamped headings; more hero breathing room |

Tailwind breakpoints used: `sm` 640, `md` 768, `lg` 1024, `xl` 1280, `2xl` 1536. Carousels use container queries
(36/60/88 rem of the carousel's own width).

## 2. Large screens: designed, not stretched

- **Content width.** Every public section uses `max-w-7xl`. On the public site the width behind it
  (`--container-7xl`) is redefined in `app/globals.css`:
  - 80 rem (1280 px) by default;
  - 88 rem (1408 px) from 1536 px;
  - 100 rem (1600 px) from 1800 px.

  Header, footer and every section grow together. Text columns keep their own limits (`max-w-2xl/3xl`, `68ch`), so
  lines stay readable.
- **Grids.** Open-ended card lists use `2xl:grid-cols-4`: properties, the listing skeleton, projects, insights and
  city pages. Page sizes (12, 24, 50) keep rows full. Fixed short lists keep their own columns: the home "Why" grid
  (6 items, 3 columns) and the founder focus areas (7 items; the last card stretches to close the row).
- **Typography.** Headings scale with `clamp()` from 1280 px and are capped for 1920 px:
  - section headings: `clamp(2.75rem, 0.9rem + 2.2vw, 3.5rem)`;
  - page heroes and the listing title: `clamp(3.75rem, 1.6rem + 2.7vw, 4.5rem)`;
  - home hero: `clamp(3.5rem, 1.2rem + 3vw, 4.75rem)`;
  - long titles (property, article): 3.5 rem from 1536 px.

  Body text does not scale; its line length is limited instead.
- **Hero.** Wider than tall on ultrawide screens, so the image focus moves up (`object-[70%_40%]` from 1536 px) to
  keep the building's upper floors in frame. Extra padding from 1536 px.

## 3. Mobile is its own layout

Phones are not a scaled-down desktop:
- **Header:** monogram + text lockup and a full-screen drawer, portalled so the header's blur cannot clip it.
- **Finder:** a bottom sheet, not five inputs in a row.
- **Hero:** shorter, so New launches starts in the first screen.
- **Carousels:** 1 card + a peek of the next, with dots.
- **Footer:** link groups as accordions with 44 px rows.
- **Forms:** 16 px inputs, so iOS does not zoom.
- **Sticky Call/Enquire bar:** property pages only. It hides over the enquiry form, over the footer, while a field
  has focus and while the keyboard is open, and it respects the safe area.

See MOBILE_UX_REVIEW.md.

## 4. Rules for new work

1. No page-level horizontal scroll at any width: `document.documentElement.scrollWidth <= window.innerWidth`. Wide
   content (tables, carousels) scrolls inside its own container with the scrollbar hidden or styled.
2. Use `max-w-7xl` + `px-4 sm:px-6 lg:px-8` for page sections, so they follow the large-screen widths automatically.
3. Card grids: `sm:grid-cols-2 lg:grid-cols-3 2xl:grid-cols-4` for open-ended lists.
4. Headings: `SectionHeading` / `PageHero` (already clamped). Do not hard-code `lg:text-6xl` on new headings.
5. Images: `SafeImage` (or `next/image` with a fixed box), meaningful alt, correct `sizes`, lazy below the fold.
6. Touch targets ≥ 44 px; inputs at 16 px or larger.
7. Test with `e2e/responsive.spec.ts`. Add a new public page to its `requiredPages` list.

## 5. Verification (2026-11-14)

Automated: `e2e/responsive.spec.ts`, desktop project.
- **Overflow:** 12 required pages × 12 widths (320 to 1920) plus 4 landscape sizes (844 × 390, 932 × 430,
  1024 × 768, 1366 × 768). `scrollWidth - innerWidth ≤ 0` on every one.
- **Measured content width:** 1280 px at 1280, 1408 px at 1600, 1600 px at 1920.
- **Grids and headings:** listing grid 3 columns at 1280 and 4 at 1600/1920; listing title larger at 1920 than at
  1280; home carousels sized four across at 1920.

Screenshots: `docs/ui-review/responsive/`. Full results: WEBSITE_UI_UX_REVIEW.md (update 2026-11-14).
