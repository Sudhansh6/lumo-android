# AI-native Home (chat H)

## What Muse's four tabs are solving
| Muse tab | The real problem | Lumo's answer (one Home, no tabs) |
|---|---|---|
| Goals | "I'm pursuing several things at once, and I lose track of where each stands." | **Tracked threads**: Lumo infers them from notes, mail, calendar and notifications. Each is one row with one live status line. |
| Spaces | "Everything about one pursuit is scattered across apps." | Tapping a thread opens **its page**: every related note, email, link and ticket, one tap away. A space is just a thread's page; it isn't a separate concept. |
| Ideas | "I don't know what the assistant could do for me right now." | **Offers**: at most 2 "I can …" rows, each grounded in one specific fact. Start turns an offer into a thread; Dismiss removes it for good. |
| Feed | "I want a skimmable digest of my interests, without clickbait." | **Reading**: up to 3 links that are already in context and match remembered interests. It comes last and is optional. |

Muse makes the user visit four places. Lumo folds them into one page ordered by time pressure: **Now → threads → offers → reading**. There are no tab bars and no "Goals/Ideas/Spaces" labels. The sections are separated by spacing and type, not by headings that explain the system.

## Page anatomy (v2 tokens)
- **Now** (≤3 items): the first is the hero, in Fraunces largeTitle. It has a status line in callout `label2`, a live countdown (`amber` only when under 60 min) and one primary action (the tint pill). For a real booking it becomes the one `pass` (route line, big times). Items 2–3 are rows in one inset group.
- **Threads** (≤6): one inset group. Each row has a glyph, a headline title, a one-line `subhead` status and a trailing countdown or chevron. Tapping opens the thread page: title1 title, status, then a "Related" group of rows (glyph by kind). System Back returns to Home.
- **Offers** (≤2): one group of rows with the lilac AI dot. Each row has the "I can …" text, a one-line detail and two quiet actions (Start, Not now).
- **Reading** (≤3): a group with the sectionHeader "Reading"; each row shows the title and the source.
- **Empty**: the clock (largeTitle, tabular), the date (subhead `label2`) and one `label3` line. Nothing else.

## Live status without tokens (the Flighty lesson)
The model writes status text with **absolute** times and an optional `at` instant. The phone renders the relative part ("in 3 h 10 min", "now", "2 h ago") and ticks it every minute in the WebView, so the line stays true between compositions without spending tokens.

## Seamless generated surfaces (the Brain.ai lesson)
The model never writes HTML. It emits a typed spec (`decodeHomeSpec`). Code enforces the limits and safety rules: allowed URI schemes, https-only reading links, a glyph whitelist and grounded offers. A deterministic renderer then produces v2 markup, so every composition looks like system UI rather than a generated web page, and the output stays small.

## Composition budget
The Home is composed nightly (03:00) and on significant events: a booking, trip or order email or notification, a calendar change within 14 days, or an offer being started. It is never composed per unlock. Starting or dismissing an offer updates the page locally at once; one background composition then fills in the new thread's status.
