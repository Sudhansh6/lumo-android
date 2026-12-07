# OpenUI in Ask (R22) — 7 Dec

## Does it enable to-do lists and similar cards?

Partly. Ask can show a list, but you cannot tick items off, and the list is not saved.

- **Shows:** yes. On the phone, "make a packing checklist for my Grand Canyon trip" drew a titled card with an inset list
  (Water, Sun protection, Footwear, Layers, …), each with a detail line.
- **Ticks:** no. Lumo's library (`assets/genui/openui-host.js`) has Stack, Title, Text, Group of Rows, Field and Button.
  There is no check component. `show_ui`'s description already promises "a checklist", so the model draws plain rows.
- **Saves:** no. The library has no Mutation tools, by design (`SECURITY_AUDIT.md` › Generated interfaces). Card state
  (`$variables` with `@Set`/`@Reset`) lives only while the card is on screen.

lang-core 1.2.1 can do more than Lumo exposes: `@Each`, `@Filter`, `@Sort`, `@Count`, `@Sum`, `Query`, `Mutation` and
`@Run`. Lists, totals and filtered views need no new runtime, only library components.

## Hero use cases, best fit first

OpenUI suits Lumo where the person changes a value and the card updates on the phone without another model call.

1. **Live comparisons with editable inputs.** Flights (built: route and date Fields, and a `Query("flights")` that reruns
   locally), ride options, currency. Status: on 7 Dec the Google Flights read returned nothing for SFO → LAS on Dec 20,
   so Ask answered in text. Tracked as an open item.
2. **Checklists from your own data.** A packing list for a Focus trip, or a to-do list from a note. This needs a check
   component, and saving through a Lumo Action with Preview (see below).
3. **Pickers that hand back to Ask.** Choose a time, a person or a place; `@ToAssistant` fills Ask with the choice. The
   next step stays a preview, so nothing is sent, booked or paid from a card.
4. **Small calculators.** Split a bill or work out a tip: count Fields plus `@Sum`.
5. **Summaries with drill-in.** Today's schedule or search results as rows that open the source (`@OpenUrl` through
   `CardActions.open`).

Poor fits: anything that sends, books or pays (that stays a Lumo Action); long reading (prose is better); Home (Home has
its own renderer).

## Smallest path to real to-dos

1. Add `Check(label, done)` to the library: a reactive boolean, card-local, drawn as a tick row.
2. Give notes a checklist block (`- [ ]` / `- [x]` in `NoteBody`); notes have none today.
3. A "Save as note" Button runs the existing note-write preview, so the person approves before anything is stored.

Each step is a library or skill change, not a new engine. Step 1 alone makes ticking work for the life of the card.
