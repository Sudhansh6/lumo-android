# Skills

Everything flow-specific in Lumo is a skill: one folder, `skills/<id>/`. The Kotlin engine knows nothing about any
one site, app or flow; it reads these folders. Every file is optional, so a folder holds only the parts its flow
needs. Lumo can read and change these files from Ask without a rebuild; consequential changes still go through
Preview → Apply.

| File | What it is | Read by |
|---|---|---|
| `skill.json` | A Home rule: when it applies, what Home shows, which Focus it fills | `SkillEngine`, `UiConfigStore` |
| `read.json` | A read-only recipe: how to read one site's page into JSON | `RecipeWebClient` |
| `tool.json` | An Ask tool that runs this folder's `read.json` and shows a card | `SkillTools` |
| `site.json` | A web source's needs for the one generic web reader | `WebSites` |
| `ride.json` | A ride service Lumo compares and opens | `Rides` |
| `prompt.md` | Model instructions, loaded by path | `GeminiClient` |

Examples to copy: `whatsapp` (a messaging site), `uber` (a site plus a ride service), `flights` (a recipe tool with a
card), `flight` and `orders` (Home rules).

## skill.json

`id`, `label`, `match` (clauses are OR; the source, app, sender, title, text and facts inside one clause are AND; `not`
excludes, `within` limits age in seconds), `when` (a routine window, or thresholds on `ask` answers), `ask` (questions a
model answers about each item: `noul` likelihood, `choice` or `score`), `show` (Home section, `priority`, `max_age`
in seconds, `actions`), `group` (`item`, `sender` or `skill`), `into` (the Focus it fills), `until`, `run`, `enabled`,
`origin`. Actions name engine tools (`open`, `status`, `ride`, `ask`) and may use `{field}` placeholders from the item.

## read.json

`site`, `purpose` (this folder's tool id, or an engine purpose such as `ride.quotes`), `inputs`, `steps`
(`load` a site-relative URL with `{{input}}` placeholders, `wait` for a selector), `extract` (JavaScript run in the
sandboxed page; it returns one JSON object), `output`, `version`, `status`. The reader is read-only: no clicks that
submit, no typing into forms, no navigation off the site. An extract may add `gate` (which of its checks stopped it)
and `rows` (how many rows it saw), numbers only, for diagnostics. When a site changes, Lumo repairs the recipe at run
time (see `docs/RECIPE_RECOVERY.md`).

## tool.json

- `description`: what the tool does, shown to the model when it chooses a tool.
- `params`: name → type (`airport`, `date`, `place`, `person`, `app`, `count`, `time`). Values must resolve on the
  phone: an airport must be a known code (its `_city` and `_name` are added as recipe inputs), a date must be today
  or later.
- `distinct`: params that must differ.
- `read`: `label`, `schema` (what the recipe must return, told to the model that repairs it) and `output` version.
- `rows`: `key` (the output's list), `max`, and `fields` (field → pattern each kept row must match in full). Only
  output that echoes every requested param back may carry rows.
- `cacheMinutes`: how long a good result is reused. Empty results are never cached.
- `open`: `label` and `url` with `{param}` placeholders (URL-encoded), the honest handoff to the site.
- `found`, `empty`, `invalid`: the message for rows, for no rows, and for invalid values.
- `card`: OpenUI lines. The engine first sets `$<param> = "<value>"` for each param. `Query("<id>", …)` reruns this
  tool on the phone when the person edits a `Field`, never the model.

## site.json

Per-site needs for the one generic web connector; no per-site code or selectors. `host` (also matches subdomains),
`name`, `url`, `suggest` (offer in Settings → Sources), `userAgent` (`default` or `desktop`), `viewport` (CSS px for
the off-screen reader; always bounded by this phone's screen; long lists are read by scrolling), `renderVisible` (host
the reader in a 1×1 transparent untouchable overlay so the page keeps rendering; needs Display over other apps),
`signIn` (`password` or `qr`), `keepAliveSeconds` (stay open after the first read so new messages arrive),
`refreshMinutes`, `network` (`unmetered` or `any`), `openInLumo` (open results in Lumo's signed-in WebView),
`extract.mode` (`article` or `list`), `extract.listLabel` (ARIA label of the list to read, a hint), `extract.maxRows`,
`extract.follow` (open row links whose path contains this, same site only, and read their text) and
`extract.followMax`, `kind` (`pages`, `messages` or `quotes`: messages also feed the Inbox as people messages; quotes
are ride services read only on demand for one trip's fares, never on the periodic sync), `itemNoun`, `iconPackage`,
`signInHint`, `replaces` (a retired per-app connector whose data and session migrate here).

## ride.json and rides/rides.json

Ride services Lumo compares and opens. Lumo can edit these files. A link is a list of parts: a string part is kept only when every {placeholder} in it has a value; a list part keeps its first alternative that does. Placeholders: {pickup.lat} {pickup.lng} {drop.lat} {drop.lng} {name} (the place's words, URL-encoded). 'requires' drops the whole link without that point. 'book' opens the app at this trip (the user confirms there); 'quote' is the service's own page that shows fares in the user's signed-in session. 'products' maps a fare's product name to a comparable category. Fields: `id`, `name`, `package`, `web`, `countries` (empty means
everywhere), `book`, `quote`, `products`.

`rides/rides.json` lists the services' `order` (the first whose `book` link can carry a place's words is the default
"Book a ride") and `otherRideApps`, ride apps Lumo recognizes but can't link into.

## prompt.md

Plain instructions for the model, loaded by path: `interface/prompt.md` is added on interface-capable Ask turns,
after `assistant/rules.md`.

## Not here

Skills Lumo learns on the phone from repeated step sequences live in its Mind folder (`skills/<id>/SKILL.md`,
`MindSkills`). Home rules the person makes from Ask are saved in Lumo's config (`UiConfig.skills`) in the same
`skill.json` format.
