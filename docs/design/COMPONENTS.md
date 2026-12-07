# Lumo component catalogue

The one component library for generated interfaces: OpenUI cards in Ask, answers in Home's bar, and the cards Home's
skills show. The model and the skills compose these components; they never write HTML. Tokens, primitives (buttons,
fields, toggles) and motion live in `docs/DESIGN_TOKENS.md`; this page says what each component is and the states it
must draw. A new component is added here in the same change that adds it to the library and to Ask's prompt.

## Every component

- **States.** Each component draws all four, in its own shape, never as a spinner or a raw error:
  - *loading*: the `breathe` shimmer on the component's placeholder shape (rows keep their height);
  - *empty*: one `subhead` `label2` line saying what isn't there ("No [Test] flights that day");
  - *error*: one human sentence in `label2` and a plain "Try again"; no codes, model names or exception text;
  - *stale*: the values stay visible, the source line reads "Updated 3 h ago" in `amber`, and a plain "Refresh"
    appears. A stale value never drives an action (a Watch never fires on it).
- **Editable value.** A value the user may change (an airport, date, amount, currency, count) is a tinted chip:
  `tintFill` fill, `tint` `headline` text, a chevron or type glyph, at least a 44 dp target. Tapping opens its editor in
  place, under its line (motion `reveal`); choosing a value closes it and reruns what depends on it. Plain text is
  never editable, and a chip is never a dead string.
- **Source and as-of.** Any live fact (price, fare, rate, stock, time-sensitive status) comes from a Tool result and
  carries one `caption` `label3` line under the component: "Source · as of 09:10". Without a Tool result the
  component shows its *empty* state with the one next step; it never shows a guessed value (SPEC HOME-13).
- **One AI dot** per card, on its first title; one primary button per card, the first; text in sentence case.
- Checked at 320, 360 and 412 dp and at 1.3× font: no overlap, clipping or mid-word wrap; long text ellipsizes.

## Library

| Component | Arguments | Notes |
|---|---|---|
| Stack | children | The card's column; `small` gaps. |
| Title | parts (text and Fields) | One `headline` line that may hold editable values: "Flights SFO to JFK". |
| Text | text | `subhead` `label2`; a summary line, never a copy of the rows. |
| Group | rows | Inset group (`group` fill, radius 12 dp), hairline separators inset to the text. |
| Row | title, subtitle, trailing value | `body` title, `footnote` subtitle, `headline` trailing value (the number to read). |
| Field | type, value, options | Editable value. Types: airport, date, time, person, place, count, choice. |
| Button | label, action | First is primary (`tint` fill), later ones secondary. Actions: open a URL, ask Lumo, set a value. |

Planned for the bar (SPEC SRCH-13), added with their first shipped flow:

| Component | Arguments | Notes |
|---|---|---|
| PriceList | items (name, price, currency, source, as-of) | Rows with the price in the local and home currency; each row's "Buy" opens the retailer page. |
| Converter | amount, from, to, rate (source, as-of) | Two editable amounts that convert both ways; the currencies are Fields. |
| Watch | item, threshold | An editable threshold and "Watch price"; Preview → Apply creates a price-watch skill. |

Consequential steps (send, pay, book, create a skill) are never a component action: they are Tools behind Preview and
Apply.

## Glance header (Home)

The status row, then the date over the time (Fraunces `largeTitle`) with the Controls and Notifications buttons
beside it (`docs/DESIGN.md`). Target: one glance line under the time with the next event ("[Test] Standup · in 25 min")
and at most one contextual chip (an entity that matters now, such as today's flight at DOH). The line is `subhead`
`label2`, one line; the event ellipsizes, the chip doesn't. Nothing else joins the header. Inspired by the clock
widget idea in Kvaesitso (GPL-3.0): the idea only, no code, text, icons or assets (`docs/RULES.md`).
