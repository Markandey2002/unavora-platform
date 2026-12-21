# CAROUSEL_BEHAVIOUR.md — property and project carousels (updated 2026-11-14: stepped slides)

One component, `apps/web/src/components/site/Carousel.tsx`, drives every horizontal card row on the public site.
No third-party carousel library is used.

## Where it slides automatically

| Section | Automatic slides | Content rule |
|---|---|---|
| Newly launched properties (home) | Yes | Approved, published projects only. With none, the "Discover upcoming opportunities" panel is shown instead (no carousel) |
| Featured properties (home) | Yes | Real published listings only; the section is hidden when there are none |
| Explore property styles (home) | Yes | Illustrative showcase cards, each labelled "Illustrative example" with the disclosure line |
| Project styles row (home, when no real projects) | Yes | Illustrative, labelled |
| Every other list (listing grid, related listings, insights) | No | Plain grids |

A row only moves when its cards do not all fit (`data-autoplay="static"` otherwise). For example, three launch
cards at 1280 px fit side by side and stay still.

## Motion

The owner's decision (2026-11-14): **one card per slide**, like a professional listing carousel. The earlier slow
continuous drift and its play/pause button were removed.

- **Slides:** every **4.5 s** the row slides exactly one card to the left, a smooth scroll of about half a second, and
  rests with a card aligned to the left edge (scroll snap stays on). The track's own scroll position moves, so native
  swipe, arrows, keyboard and mouse drag work on the same element.
- **Seamless loop:** a duplicate set of the cards follows the originals. After the slide from the last card lands on
  the first duplicate, the position jumps back by exactly one set width. The cards there are identical, so the jump
  is invisible, and the next slide continues from the first card.
- **Timing after interaction:** the 4.5 s timer restarts whenever sliding resumes, so a card always gets its full
  rest time.

## Pauses

| Trigger | Behaviour |
|---|---|
| Mouse over the row | Pauses; resumes on leave |
| Keyboard focus inside (track, card link, arrow, pause button) | Pauses until focus leaves the carousel |
| Touch, pen, mouse drag, horizontal wheel/trackpad, arrow or dot click | Pauses; resumes **4 s** after the last interaction |
| Less than 15 % of the row on screen (IntersectionObserver) | Stopped (no timer runs) |
| Browser tab hidden (`visibilitychange`) | Stopped |
| `prefers-reduced-motion: reduce` | Never slides automatically; arrow/dot jumps are instant |

There is no play/pause button (owner's choice). Accessibility note: WCAG 2.2.2 asks for a way to pause content that
moves automatically for more than 5 s. Here it pauses on hover, keyboard focus and touch and never moves with reduced
motion, but there is no dedicated control. If a formal WCAG audit is needed, a small pause control may have to return.

The timer runs only while every pause condition is clear.

## Layout per screen

Card widths use container-query units, so they follow the carousel's own width, not the window.

| Carousel width | Cards visible |
|---|---|
| < 36 rem (phones) | 1 card at 85 % + a peek of the next |
| 36–60 rem (tablets) | 2 |
| 60–88 rem (laptop, desktop) | 3 |
| ≥ 88 rem (1600 px and 1920 px screens, where the content width is 88/100 rem) | 4 |

- **Phones:** position dots (tap to jump, `aria-current`) plus the pause button; no arrows.
- **From 640 px:** previous/next arrows (44 × 44 px) and the pause button.
- **Scrollbar:** hidden. The track owns its overflow (`overscroll-behavior-x: contain`, `touch-action: pan-x pan-y`),
  so vertical page scrolling is unaffected and the page never scrolls sideways.

## Accessibility

- **Track:** `role="region"` with `aria-roledescription="carousel"` and the section title as its label. It is
  focusable, so the arrow keys scroll it.
- **Duplicate set:** `aria-hidden="true"` and `inert`. Screen readers do not announce it twice and it takes no
  keyboard focus.
- **Drag safety:** a mouse drag never opens the card underneath.

## Tests

Tests are in `e2e/responsive.spec.ts` and `e2e/launch-carousel.spec.ts`, and run on mobile (390 px) and desktop
(1280 px):

- **Slides:** sampled over 11 s, the row rests at least 3.5 s per card, then moves exactly one card width, with
  under 1.3 s of movement per slide (a slide, not a drift). There is no play/pause button, and the page has no
  sideways overflow.
- **Loop:** the duplicate set is hidden from screen readers and keyboards; from the last card, the next slide returns
  the row to the start.
- **Pausing:** hover pauses for longer than a slide interval and resumes.
- **Touch:** a touch pauses the row; it is still paused 1.5 s later and resumes within about 4 s.
- **Keyboard:** focus pauses the row and the arrow keys scroll it.
- **Reduced motion:** nothing moves for 5.5 s.
- **Manual controls:** arrows, keyboard and snap.
- **Large screens:** four card slots at 1920 px.
