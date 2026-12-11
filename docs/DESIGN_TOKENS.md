# Lumo design language v2 (supervisor-owned; implement exactly)

Use the [visual system standard](design/LUMO_VISUAL_SYSTEM.md) for semantic roles, hierarchy, group/divider ownership, accessible contrast, and motion. This file defines the token values. Where an older screen example conflicts with the visual system, use the newer standard for changes.

> **Binding:** before any UI work, read `docs/research/PATTERNS.md` §12 (pattern language P1–P18 + cross-cutting don'ts) and the source sections for your surface. Pattern names are the shared vocabulary; ready notes list the patterns applied, and review checks them.

This is THE design language: principles, tokens, components, motion, copy and the review checklist. Every chat that touches UI reads it (skill `lumo-design`). Visual references: docs/research/PATTERNS.md.

Lumo should feel like iOS-grade system software: quiet, precise, content-first. No marketing copy, no card soup, no ornaments. If a screen looks like a Material demo, it's wrong. Reference points: iOS Notification Center, Control Center, Notes, Settings (inset grouped lists), and Spotlight.

## Principles
1. **Content is the interface.** Text and data sit directly on the canvas. Use a container only when it groups related rows (an inset group) or represents a real object (a ticket, a notification, a control tile).
2. **One voice.** Labels say what things are: "Notifications", "Controls", "Activity". Never use slogans ("A little less noise", "What's cooking", "Your controls… a quieter layer…").
3. **Hierarchy through type and spacing, not boxes.** No borders on containers. No shadows. Use hairline separators inside groups only.
4. **Accent is for interaction.** Sage marks interactive or active state only (toggles on, links, the primary button, the cursor). Don't use it for decoration or headings.
5. **AI is a mark, not a surface.** `aiLemon` is the single lemon-yellow token for a soft radial orb beside AI-generated or AI-acting content; never use it for text, buttons, or large fills.
6. **Nothing native unless the user really tries.** Lumo draws its own status row, Notification Center and Control Center.

## Color (dark only)
| Token | Value | Use |
|---|---|---|
| `canvas` | `#0B0E0D` | App background (also the system wallpaper; see Lock → Home) |
| `group` | `#151A18` | Inset groups, notification cards, tiles |
| `groupPressed` | `#1C2320` | Pressed rows/tiles |
| `elevated` | `#1B2120` | Sheets (Notification/Control Center scrim content), keyboard |
| `separator` | `#FFFFFF` at 8% | Hairlines inside groups (0.5–1 px) |
| `label` | `#F2F1EC` | Primary text |
| `label2` | `#F2F1EC` at 62% | Secondary text |
| `label3` | `#F2F1EC` at 38% | Tertiary text, placeholders, timestamps |
| `tint` | `#9FD4AE` | Interactive tint, toggles on, cursor |
| `tintFill` | `#9FD4AE` at 18% | Selected/active backgrounds |
| `lilac` | `#C4B9E8` | P10 model-inference mark; distinct from the explicit AI-authorship orb |
| `aiLemon` | `#F7E282` | The Lumo logo's orb (white core → pale yellow → soft edge); 12 dp inline, 16 dp card, 28 dp presence/Live/header; never text, buttons, or large fills |
| `amber` | `#E8C089` | Time-critical highlight (e.g. "Boards in 40 min"), sparingly |
| `danger` | `#EE8B80` | Destructive actions |
| `scrim` | `#000000` at 55% | Behind Notification/Control Center |

Canvas glow: one soft radial gradient at the top center (`#1B2A23` → `canvas`, radius ≈ 80% of the width). Use it on Home and the lock wallpaper only, never on every screen.

### Text color rules (no black text, ever)
- Every Text sets a token color: `label`, `label2`, `label3`, `tint` or `danger`. No pure `#000`/`#FFF`, and no `Color.Black`/`Color.White`.
- LumoTheme maps the WHOLE Material3 darkColorScheme (primary, onPrimary, surface*, onSurface*, background, outline, error, inverse*…) to these tokens, so any component that falls back to defaults still renders in Lumo colors. Never use the light scheme, and never rely on `LocalContentColor` defaults.
- Text on a `tint` fill uses `canvas` (dark), never black. The WebView/GenUI CSS sets `color: var(--label)` on `html`.
- Disabled = the same token at 38%; never grey-on-grey below 4.5:1 for body text.

## Typography
Families: **Manrope** for all UI. **Fraunces** only for large titles and the notes date headings, always weight 400–500, never bold or black.

| Role | sp / line height | Weight | Family | Tracking |
|---|---:|---|---|---|
| `largeTitle` | 34 / 41 | 400 | Fraunces | -0.4 |
| `title1` | 26 / 32 | 500 | Fraunces | -0.2 |
| `title2` | 20 / 25 | 600 | Manrope | -0.2 |
| `headline` | 17 / 22 | 600 | Manrope | -0.2 |
| `body` | 17 / 24 | 400 | Manrope | -0.2 |
| `callout` | 16 / 21 | 400 | Manrope | -0.1 |
| `subhead` | 15 / 20 | 400 | Manrope | -0.1 |
| `footnote` | 13 / 18 | 400 | Manrope | 0 |
| `caption` | 12 / 16 | 500 | Manrope | 0 |
| `sectionHeader` | 13 / 18 | 500 | Manrope, `label3`, sentence case (no ALL CAPS) | 0 |
| `statusRow` | 15 / 20 | 600 | Manrope, tabular numbers | 0 |

No ALL-CAPS labels anywhere. Use tabular numbers for times and percentages.

## Geometry
- Side inset 16 dp for lists and groups; 20 dp for reading text (Notes, generated hero text).
- Inset group: radius 12 dp; row min height 48 dp; row padding 16 dp horizontal × 12 dp vertical; separators inset to the text start.
- Notification card radius 18 dp; Control Center tile radius 20 dp; sheet top radius 28 dp; pills fully rounded.
- Section spacing 28 dp; header-to-group 8 dp.
- Touch targets ≥ 44 dp.
- Icons: **Material Symbols Rounded only** (Compose `Icons.Rounded.*`), 22 dp in rows and 24 dp in tiles, `label` or `label2` color. No emoji as icons, and no mixed icon sets.

## Motion
- Sheets and shades follow the finger (interactive drag) and settle with a spring: dampingRatio 0.86, stiffness 380. A fling velocity over 1200 dp/s completes the gesture.
- Content transitions: 220 ms fade + 8 dp translate, FastOutSlowIn. List insertions use `animateItemPlacement`.
- Press state: scale 0.97 + `groupPressed`, 90 ms.
- No bouncing logos. Shimmer is only for pending AI work (1.2 s, low contrast); status orbs use the named `breathe` motion below.

### Motion catalogue (named; use these, don't invent new ones)
| Name | Use | Spec |
|---|---|---|
| `page` | Search ← Home → Ask pager | Finger-following; settle spring 0.86/380; the neighbouring page parallaxes 30%; no fade |
| `sheet` | Notes, Voice capture, any bottom sheet | Rises with the finger from the pill/edge; 28 dp top radius; a 36×5 dp grabber in `label3`; the scrim fades 0→55% with progress; dismiss by fling down |
| `shade` | Notification/Control Center | Pulls down with the finger from the status row; content scales 0.96→1 and fades in with progress; dismiss by swiping up |
| `expand` | Notification stack, list row → detail | Shared-bounds spring (0.9/500); siblings move with `animateItemPlacement` |
| `banner` | Lumo banners | Drops from the top with a spring 0.8/420; auto-hides after 4 s; swipe up dismisses, swipe down expands into NC |
| `reveal` | Generated content appearing | 220 ms fade + 8 dp rise, staggered 30 ms per item (max 6 items); never re-run on resume |
| `unlock` | Lock surface → Home | 180 ms crossfade; Home scales 0.98→1; same canvas underneath, so no flash |
| `press` | Every tappable thing | Scale 0.97 + `groupPressed`, 90 ms in / 160 ms out |
| `breathe` | Live orb, shared AI status orb | Live logo: 1.2 s low-contrast breath. AI markers: 2.4 s ease-in-out cycle, scale 1→1.06 at rest and 1→1.14 while active; static when system animator scale is 0; transform/opacity only. |
- Haptics: `CLOCK_TICK` when a pager/sheet snaps, `CONFIRM` when a capture is saved, `REJECT` on error. Nothing else vibrates.
- Respect the system animator scale (0 → instant, no springs).
- 60 fps on the S9: animate only transform/alpha; never layout-thrash during a drag.

### Components
- **Buttons** (all fully rounded pills, ≥44 dp tall, `headline` text):
  - primary: `tint` fill + `canvas` text, one per screen at most;
  - secondary: `tintFill` + `tint` text;
  - plain: `tint` text only;
  - destructive: `danger` text (fill only in confirmation sheets).
  No outlined Material buttons, no ALL-CAPS, no shadows.
- **Fields**: `group` fill, radius 12 (search) or a full pill (Write pill), `body` text, `label3` placeholder, `tint` cursor; no underline or outline.
- **Toggles**: iOS-style 51×31 track; on = `tint`, off = `label` at 16%; the thumb is `label`.
- **Sliders**: tall CC sliders per Control Center; inline sliders have a 4 dp track (`label` at 16%) and a `label` fill.
- **Segmented control**: a `group` track with a `groupPressed` pill selection, `subhead` text.
- **Empty states**: one `title2` line + one `subhead` `label2` line, centered at 40% height; never explain the system ("Lumo is listening…", "Gathering context…").
- **Loading**: `breathe` shimmer on the placeholder shape; never a spinner on Home.
- **Errors**: one human sentence in `label2` + a plain "Try again"; never raw exceptions, HTTP codes or model names outside Developer.
- **Generated components** (OpenUI cards, bar answers): `docs/design/COMPONENTS.md` lists each one with its states (loading, empty, error, stale), the editable-value chip and the source/as-of line.

### Copy
Sentence case, plain verbs, no exclamation marks, no slogans. Times are absolute plus relative ("10:40 · in 25 min"). Never show the words agent, Copilot, skill, orchestrator, LLM, prompt or token outside Developer.

## System surfaces
### Status row (replaces the native status bar)
- 32 dp tall, transparent, `statusRow` type: time on the left ("9:41", 24 h if the system is set that way); signal, Wi-Fi and battery glyphs on the right, with a battery % next to the glyph. Nothing else: no logo, no buttons, no sentences.
- Pull down from the left 60% → Notification Center. Pull down from the right 40% → Control Center. Both follow the finger.
### Notification Center
- A full-height sheet over `scrim`, content on `canvas` at 96%.
- Top: date in `title2` + time in `largeTitle`. Then sections "Today" and "Earlier".
- App groups are stacks: the top card is full, and up to 2 ghost layers peek 6 dp below, scaled 0.96/0.92 at 60%/30% opacity.
- Card: app icon 20 dp + app name (`footnote`, `label2`) + relative time (`footnote`, `label3`) on one row; title `headline`; body `subhead` `label2`, max 2 lines collapsed.
- Tap a stack → expands with a spring; the group header shows "Show less" and "×" (clear group). Swipe a card left → a "Clear" action is revealed, and a full swipe clears it. "Clear all" sits in the header. Clearing cancels the real system notification.
- Ongoing notifications (media, foreground services) show as one compact row per app.
### Control Center
- A grid of 4 columns, 72 dp units, 12 dp gaps, on `scrim` + `elevated`.
- Connectivity module 2×2: Airplane, Wi-Fi, Bluetooth and Mobile data as 52 dp circles; on = `tint` fill with a `canvas` glyph.
- Brightness and volume are tall vertical sliders, 1×2 each, radius 20; the fill is `label` at 90% and the icon sits at the bottom.
- Then 1×1 tiles: Flashlight, Silent, Do not disturb, Rotation (if available), Battery (shows %). Each tile is a glyph only, with a small caption under the grid in `caption` when it's toggled.
- No text buttons ("Change", "Done"). Dismiss by swiping up or tapping the scrim.
### Home
- Status row, then generated content, then the Write pill. No header bar, no brand mark (the logo is the app icon and the Live orb only).
- Generated content follows the GenUI rules below.
- Home's bar ("Search or ask"; code name Write pill) sits at the bottom, 20 dp from the bottom edge: 52 dp tall, full width minus 32 dp, `group` fill, `label3` placeholder "Search or ask", and a mic glyph on the right. Tap → Search with its field focused (keyboard up); press and hold → Live; swipe up from it → the Notes sheet.
### Lock → Home continuity
- Set Lumo's own wallpaper (home and lock) to `canvas` with the same top glow, rendered at device resolution.
- Lumo's window background = the same bitmap/colors, so unlocking reveals an identical canvas. Content fades in over 180 ms.
- Never recreate the WebView or recompose the whole tree on resume, and never toggle system-bar visibility on resume (set immersive once, in the theme/onCreate).

## Lists and screens
- **Settings, Activity (Agents), Connectors, Apps:** iOS inset grouped lists. Large title at top-left (`largeTitle`), collapsing to a 17 sp centered title on scroll if cheap; otherwise a static large title.
- **Search (Spotlight):** a field at the top (radius 12, `group`, a magnifier glyph, `body`), with the keyboard up immediately. Results are grouped by source with a `sectionHeader` ("Apps", "Notes", "Messages", "Calendar", "Files", "Settings"). Apps show as a row of 4 icons; everything else uses 56 dp rows with a 28 dp leading icon, a title and a subtitle.
- **Activity (Agents):**
  - a status line under the large title (`subhead`, `label2`), e.g. "Planning your Goa trip";
  - a "Needs you" group, only if it isn't empty;
  - a "Recently" group of ≤5 rows (glyph, sentence, relative time);
  - a collapsed "Developer log" row last.
  Never show skill class names, "PENDING", "synthetic", or debounce wording.
- **Notes:** canvas background, reading inset 20 dp, `body` 17/26.
  - Date headings: `title1` Fraunces in `label2`, with the "@" in `label3`, 28 dp above and 8 dp below.
  - Bullets • ◦ ▪ in `label2`, indented 22 dp per level.
  - Rules are 1 px `separator`, with 16 dp vertical margin.
  - Voice pill: 36 dp tall, `group` fill, play glyph + waveform/duration in `footnote`. The transcript follows as normal body text.
  - The only chrome is a keyboard accessory bar (indent, outdent, checklist, mic, hide keyboard).
- **Live:**
  - `canvas`, with a central orb (logo glow, 120 dp) that breathes with the input/output level;
  - the user's words in `title2` `label2`, and the model's words in `title1` Fraunces `label`, with the last 2 turns visible;
  - generated cards (tickets, calendar days) slide up from the bottom, stacked like notifications.

## Review checklist (run before every `ready` that touches UI; the supervisor rejects failures)
1. No black or default-colored text anywhere (screenshot check; grep for `Color.Black`, `Color.White`, `lightColorScheme`).
2. Only v2 type roles and tokens; no raw sp/hex in screens.
3. No card soup: containers only for groups and real objects; no borders or shadows.
4. Every transition is a named motion from the catalogue and follows the finger where the spec says so.
5. Copy follows the Copy rules; no placeholder or demo text ships.
6. Icons are Rounded only; touch targets ≥44 dp.
7. Screenshot at 1080×2220 in docs/shots/<chat>-<surface>.png.

## GenUI (assets/genui) must mirror this file
- CSS variables, including `--ai-lemon` and the orb size/motion tokens, are generated from `LumoTheme` in `lumo-tokens.css`. `.ai-dot` is the HTML counterpart to `LumoComponents.AiDot`; `components.css` owns its single radial animation and honors `prefers-reduced-motion`. @font-face for the bundled Manrope and Fraunces.
- Components: `hero` (largeTitle + subhead; no box), `group` (inset group with rows), `row` (glyph/title/subtitle/trailing), `pass` (a ticket/booking card: the only boxed hero object, with a route line and big times), `day` (calendar day strip), `todo` (checkbox rows inside a group), `chips` (quick actions as pills, `tintFill`).
- Max one `pass` above the fold. No nested boxes. No ALL-CAPS kicker labels ("LUMO · NOW" → remove).

## Inputs dock at the bottom (binding, 19 Nov)
Every primary text input sits at the BOTTOM, in thumb reach: Search, Ask, the Home Write pill, and any GenUI form's main field. With the keyboard down it rests above the navigation inset; with the keyboard up it rides flush on the keyboard. There's never a top search bar or a floating mid-screen field. Results and threads fill upward from the input (newest/best nearest the thumb).
One component: `DockedInput` (pill, r24, Surface2, 52 dp, leading icon optional, trailing mic/send). Its insets: `WindowInsets.ime.union(WindowInsets.navigationBars)` on the input only. Tapping outside it or scrolling content clears focus and hides the IME. Screens don't re-implement input chrome or IME padding. `LumoTextFields` supplies the shared sage BasicTextField cursor; `LumoTheme` supplies sage selection handles and highlight.

## One UI principles adopted (19 Nov; source: One UI Design Guidelines + developer.samsung.com/one-ui)
- **Viewing area vs Interaction area**: content and titles that need no touch go in the top part; everything frequently touched (inputs, actions, tabs, confirmations) goes in the bottom, finger-reachable part. Large titles may use the expanded-app-bar height (~40 % of the screen) when a page is short.
- **Bars above the keyboard only for keyboard-relevant controls** (the search/ask field, Send/Done, the Notes formatting toolbar). Nothing else rides the keyboard.
- **Search shows suggestions before typing** (recent terms, frequent items) and autocompletes while typing.
- **Couple results to the bar**: One UI 7 moved app search to the bottom but left results at the top, and was criticized for the split flow. Lumo's results grow upward from the docked bar; the best result sits right above it.

## Light and dark

One token set, two schemes (`LumoPalette.DarkScheme`, `LightScheme`). Use the roles, never literals; every role has both values. Settings › Display & search › Appearance picks Follow phone, Light or Dark. HTML reads the same values from the generated `lumo-tokens.css` (`:root[data-theme=light]`). Photo and video backdrops stay black in both.
