# Lumo visual pattern library

Owner: chat R. Images live in `img/<product>/`. Each folder has a `SOURCES.md` that maps every file to its source URL. Muse images are the on-device captures in `img/muse/`. Status: **pass 2, complete.** §1–4 (pass 1): Brain, Flighty, Muse, iOS Lock/NC/CC. §5–11 (pass 2): Instinct, Nothing, Rabbit OS3, Pixel + Samsung Now Brief, Arc Search, OpenAI dots, New Computer Dot. §12 is the Lumo pattern language, the part to build from. Checked 19 Nov 2026.

Lumo surface names used below: **Lock**, **Home**, **NC** (Notification Center), **CC** (Control Center), **Notes**, **Search**, **Ask/Live**, **Banner**.

---

## 1. Brain.ai: Natural AI Phone / Natural OS

**Problem it solves.** The user states an intent, or presses one button over whatever is on screen. The OS assembles the answer and the next action, so the user doesn't hop between apps. SoftBank sells it in Japan (launched 24 Apr 2026). Natural AI can operate Gmail, Google Maps, Google Calendar, YouTube, LINE, Tabelog, Amazon, Rakuten and Yahoo! Shopping. [cite: SoftBank Natural AI Phone | Natural AIが操作可能なアプリはGmail、Googleマップ、Googleカレンダー、YouTube、LINE、食べログ、Amazon、楽天、Yahoo!ショッピングです](https://www.softbank.jp/mobile/products/smartphone/natural-ai-phone/)

**Reality check.** CNET Japan's review found "a not-small gap" between the launch vision and the device's behavior. In that test, searches produced results but did not complete the booking. [cite: CNET Japan | 発表会のビジョンと実機の挙動には小さくない落差があった](https://japan.cnet.com/article/35247206/) Copy the interface, not the claims.

### 1a. Home = FocusSpace (a goal board, not an app grid)

| Marketing render (dark) | Shipping UI (light, official) | On device (Impress Watch) |
|---|---|---|
| ![](img/brain/focusspace_dark.jpg) | ![](img/brain/focusspace_light.jpg) | ![](img/brain/yt_focusspace_device.jpg) |

![](img/brain/guide_focusspace.jpg)

The SoftBank user guide annotates each part. FocusSpace holds up to 6 cards ("focuses"). Each card gathers a routine, scheduled events, and medium- or long-term goals. [cite: Natural AI Phone User Guide | FocusSpace consists of up to 6 displayed cards, each called a "focus".](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf)

- **Layout.** A greeting set in a large light-weight face ("Hey Ichiro / Here's what to focus on today"). The second line is at about 50% opacity. The top ~40% of the screen is empty, with one soft glowing orb behind the text. Below it sits a 2×N grid of frosted square cards: a title of ≤2 lines, a small glyph or 3D emoji top-right, and a one-line "next step" pill at the bottom. At the bottom is one input bar ("Tap to type") with `+` on the left and a mic on the right. Status bar only; no dock.
- **Hierarchy.** Greeting > cards > input. Cards carry no numbers, badges or timestamps. The only "live" signal is an "In progress…" pill on a card (dark render).
- **Interactions** (from the guide):
  - tap a card → focus detail;
  - long-press a card → edit or delete in place;
  - swipe up anywhere → Natural AI;
  - `+` → "Add a new FocusSpace" sheet with one text field over the keyboard.
- **Visual.** Both light and dark versions use one blurred radial "orb" as the only ornament (the same idea as Lumo's canvas glow). The cards are glass (translucent white at roughly 30–50%) with no borders. The dark render adds a blue rim light at the bottom edge.

| Focus detail | Add focus | Focus → sub-focus (SoftBank News) |
|---|---|---|
| ![](img/brain/guide_focus_detail.jpg) | ![](img/brain/guide_add_focus.jpg) | ![](img/brain/sbn_focus_to_detail.jpg) |

Focus detail has the following parts:

- an `×` (close) top-left and "Add files" top-right;
- a large title, then a 3-line grey context paragraph ("An explanation of the focus details appears as context… Tap to edit");
- a horizontal row of context chips;
- a "Next steps" pair of sub-focus cards;
- at the bottom, a chip row of related keywords. [cite: Natural AI Phone User Guide | Select task to do from shown sub-focuses (cards).](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf)

### 1b. The AI button → ActionSpace (context capture over any app)

| Hardware key | Over Gmail | Suggestions sheet | ActionSpace anatomy |
|---|---|---|---|
| ![](img/brain/sbn_ai_button_hardware.jpg) | ![](img/brain/guide_ai_button_on_gmail.jpg) | ![](img/brain/guide_ai_button_suggestions.jpg) | ![](img/brain/guide_ai_button_actionspace.jpg) |

![](img/brain/sbn_ai_button_line_flow.jpg)
![](img/brain/yt_keynote_ai_button_next_actions.jpg)

- **Flow.** Press the right-side key in any app. The current screen shrinks into a thumbnail pinned at the top, with an "↩ return" control on the left and the source app's icon on the right. A white sheet rises over it. The sheet has:
  - a chip row of intents (e.g. "Search Research · Watch & Learn · Local Dining");
  - a sun glyph + "How can I help you this afternoon?";
  - **3 suggested actions** as rows: an emoji icon, a bold title, and a one-line grey description;
  - the "Ask Natural" bar.
  [cite: Natural AI Phone User Guide | Return to screen shown when AI Button pressed. Icon appears for app shown when AI Button pressed.](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf)
- **Double-press = "remember this"** (Understanding System). No sheet appears; the screen content is learned for later suggestions. [cite: Natural AI Phone User Guide | When content you want Natural AI to learn is shown, Press AI Button twice](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf)
- **Proactive content** appears only after the user asks, never unprompted. It is dismissed by returning to the source (the ↩ thumbnail) or by swiping the sheet down.
- **Example (keynote and SoftBank News).** In a LINE chat about plans, the user presses the button and gets "check calendar + reply". The answer card shows the free slot, and a reply is drafted into the LINE composer. The red outlines in the SoftBank photo trace that 3-step path.

### 1c. Generative UI: typed layouts per intent

| Flight card (official) | Trip + flights (official) | Shopping | Video | Restaurants |
|---|---|---|---|---|
| ![](img/brain/genui_flight_card.jpg) | ![](img/brain/genui_pair.jpg) | ![](img/brain/guide_genui_shopping.jpg) | ![](img/brain/guide_genui_video.jpg) | ![](img/brain/guide_genui_restaurant.jpg) |

| Hands-on: shopping grid | Product sheet | Done state |
|---|---|---|
| ![](img/brain/yt_genui_shopping_grid.jpg) | ![](img/brain/yt_genui_product_detail.jpg) | ![](img/brain/yt_genui_order_done.jpg) |

- These are **not free-form pages**. The guide names a fixed set of interfaces: chat, online shopping, video and restaurant. [cite: Natural AI Phone User Guide | An interface, such as chat, online shopping, video search, or restaurant search, is created according to information you entered.](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf) Each is a fixed template filled with data: a 2-column product grid, a vertical video list, a photo-led restaurant list, and a flight "pass".
- **Flight card anatomy** (`genui_flight_card`):
  - a small header ("Crisis Management ··");
  - a light card with a plane glyph, the route in 2 lines ("San Francisco / to New York") and a QR at the top-right;
  - a 3-column row: `9:25 PM SFO · 4:30 AM JFK · Terminal A Gate A15`;
  - an attached strip with a mini-map, a dark "Book a ride" pill and a "+ 25 min" chip.
  This is a ticket and its next action in a single object.
- **Trip view** (`genui_pair`, left):
  - a hero photo, then "June 15 · Day 1 of 3 · Arrival Day";
  - a grey line of agent reasoning: "Analyzing 247 flight options across 12 airlines…";
  - flight rows with the airline mark, big departure and arrival times, and price plus stops on the right.
- **Anything to Anything.** Long-press any generated item, and a "Listening" toast appears to take a voice follow-up (slide down for the keyboard). The answer re-renders in place. [cite: Natural AI Phone User Guide | Touch & Hold an item created by Generative AI to enter an additional request by keyboard or voice](https://faq.api.softbank.jp/olm_images/sb/610/PDF/natural-ai-phone_en_userguide.pdf)
- **Done state.** A centered confirmation ("注文を承りました", i.e. order received) with one full-width dark pill, "ホームに戻る" (back to home). One action.

| Anything to Anything | Answer detail | Suggestions → answer | Memory recall |
|---|---|---|---|
| ![](img/brain/guide_anything_to_anything.jpg) | ![](img/brain/guide_generated_answer.jpg) | ![](img/brain/sbn_suggestions_to_answer.jpg) | ![](img/brain/sbn_memory_answer.jpg) |

### 1d. Design system (observed)

- **Type.** Grotesk sans throughout, with no serif. Greeting at about 28–32 pt, light/regular, two-tone (100% / 50%). Card titles 15–17 semibold; descriptions 12–13 grey, truncated with "…" at one line.
- **Color.**
  - The light theme is warm grey-white (`#EEEDEA`-ish) with glass cards. The dark theme is navy-black with one blue glow.
  - The only saturated color comes from emoji and 3D icons and from photos.
  - Primary buttons are near-black pills, with a single blue for "Buy now".
- **Shape.** Cards about 20–24 radius; pills fully round. The input bar is a 52–56 pt pill. No borders and no dividers. Separation comes from glass fill alone.
- **Icons.** Colorful emoji and 3D objects for intents (☀️, 🍣, 🛡️). Line icons appear only for system chrome (`+`, mic, `×`).
- **Motion** (from the official videos and the guide):
  - the screen shrinks to a thumbnail plus a sheet;
  - the orb breathes and rim light pulses for "AI working";
  - cards are static.
  The official site's videos are hardware renders only, so in-app transition timing is **not verified**. The hands-on frames show no visible loading skeletons.
- Feature map (official): ![](img/brain/feature_tiles.jpg)

### Lumo adopts
- **Home:**
  - a greeting in `largeTitle` Fraunces, with the second line in `label2`;
  - ≤6 goal cards in a 2-column grid, each with a one-line next step;
  - the top glow as the only ornament (it already matches our canvas glow);
  - long-press a card to edit it; one Write pill at the bottom.
- **Ask/Live (side key):**
  - shrink the current app into a top thumbnail with return (↩), and raise an `elevated` sheet;
  - in the sheet: an intent chip row, then **3 suggested-action rows**, then the input pill;
  - double-press = "save to Notes with context" (it maps to `NoteStore`).
- **GenUI:**
  - typed templates only (`pass`, `group`, `row`, `day`, a product/media grid);
  - the flight-card pattern of "object + attached next-action strip" (`pass` + `chips`);
  - one grey line that says what the agent did ("Checked 12 airlines"), in `footnote` `label3`.
- **Long-press on any generated item → voice follow-up**, re-rendered in place (Anything to Anything).
- **Done states:** one sentence + one pill back to Home.

### Avoid
- Emoji and 3D icons as UI icons: our rules require Material Symbols Rounded only. Use a single `lilac` dot for "AI made this" instead.
- Light glass cards stacked on glass; that is card-in-card on our dark canvas.
- A greeting that names the user every time ("Hey Thomas"). Use a date or a useful status line.
- Promising cross-app completion that we can't deliver. CNET hit dead ends at booking, so show "Open in app" as the escape hatch.

---

## 2. Flighty

**Problem it solves.** It replaces airline apps and departure boards, and pushes the one changing number (time, gate, delay) to wherever the user is looking. Ryan Jones, Flighty's founder: "We want Flighty to work so well that it feels almost boringly obvious." [cite: Behind the Design: Flighty | We want Flighty to work so well that it feels almost boringly obvious.](https://developer.apple.com/news?id=970ncww4) Flighty won the 2023 Apple Design Award for Interaction. [cite: Flighty: Data Visualization Done Right | Winner of Apple Design Award 2023 for Interaction](https://blakecrosley.com/guides/design/flighty)

### 2a. Lock Screen, Live Activity, Dynamic Island

| Lock: notifications + Live Activity | App Store: Live Activities / Island | Pilot-grade alerts |
|---|---|---|
| ![](img/flighty/lock_screen_hand.jpg) | ![](img/flighty/appstore_live_activities_island.jpg) | ![](img/flighty/appstore_pilot_alerts.jpg) |

- **One line per flight; the airport board is the model.** "Those airport boards have one line per flight, and that's a good guiding light — they've had 50 years of figuring out what's important." [cite: Behind the Design: Flighty | Those airport boards have one line per flight, and thats a good guiding light](https://developer.apple.com/news?id=970ncww4)
- **Live Activity anatomy** (lock):
  - a header row: flight number on the left, a small-caps "FLIGHTY" mark on the right;
  - the main row `SFO 09:10 ✈ ······ 17:12 JFK`: codes in white, times in status color, with a dotted progress line between them and a plane glyph that moves along it;
  - a sub-row: "T1 · On Time" on the left, "45m early" on the right;
  - a tinted strip at the bottom: "Gate Departure in 43m / Inbound aircraft has arrived", with a **yellow gate chip (`🚶 C8`)**.
- **Notifications are sentences with numbers.** For example "AUS ✈ JFK • Delayed 45m / New Departure: 11:20 (45 late)". The route is the title prefix, so a stack of them reads like a board.
- **State changes over time, not over taps.** Before departure the island acts like a departure sign; once the plane takes off, it switches to a progress ring and counters, because the user may be offline until landing. [cite: Behind the Design: Flighty | At a certain point before a flight takes off, the Dynamic Island switches over to flight progress bars and counters](https://developer.apple.com/news?id=970ncww4) A third-party write-up counts 15 such context states. That figure is not verified against a Flighty source. [cite: Flighty: Data Visualization Done Right | 15 context-aware states that show exactly what you need, exactly when you need it.](https://blakecrosley.com/guides/design/flighty)

### 2b. In-app: map + sheet, delay prediction, timeline

| Flight sheet: delay predicted | Dark detail: forecast | Running-late timeline | Where's my plane |
|---|---|---|---|
| ![](img/flighty/flight_sheet_delay_predicted.jpg) | ![](img/flighty/flight_detail_dark.jpg) | ![](img/flighty/running_late_timeline.jpg) | ![](img/flighty/appstore_wheres_my_plane.jpg) |

| My Flights (map + list) | Airport: major issues | ATC notices | Friends |
|---|---|---|---|
| ![](img/flighty/my_flights_map_list.jpg) | ![](img/flighty/airport_major_issues.jpg) | ![](img/flighty/appstore_atc_notices.jpg) | ![](img/flighty/appstore_friends.jpg) |

- **Flight sheet** (`flight_sheet_delay_predicted`):
  - Header: airline mark, then "B6 416 · WED, 10 AUG" (caps, grey, small), then the route in a 22 pt semibold title, with `×` on the right.
  - **Banner row: "✦ 30m Delay Predicted / Due to late aircraft, which is in-air from New York ›"** on a dark-red tint. It sits above the data and states its reason.
  - Per airport: code • name; then a **huge time (≈40 pt, green)** with the scheduled time struck through in grey; then "✦ Predicting 12:10AM · Departs in 1h 15m" in pink-violet; then a yellow gate chip on the right with the terminal below it.
  - A hairline row between the airports: "🕐 5h 50m · 2,586 mi".
- **Predictions are marked with a sparkle (✦) and their own color (pink-violet gradient)**, separate from facts (green, yellow, red). This is how Flighty labels AI or inference output without a disclaimer.
- **Timeline** (`running_late_timeline`): a vertical rail of events; a red "RUNNING LATE" pill; the predicted delay in orange; cumulative "52m Late / 10m Late" labels right-aligned.
- **Map + sheet.** The map is the background, with a draggable list sheet ("My Flights") on top. Each row shows a countdown ("5h", "3h") in a large left column, then the route, then times. The search field is inside the sheet.

### 2c. Passport and stats (the reward loop)

| Passport | Most flown | Stats (light) |
|---|---|---|
| ![](img/flighty/passport_map.jpg) | ![](img/flighty/passport_most_flown.jpg) | ![](img/flighty/stats_light.jpg) |

### 2d. Design system (observed)
- **Type.** SF Pro. Times are set very large and act as the hero (the "airport board" digits), with tabular figures. Labels are small caps or caps in grey ("B6 416 · WED, 10 AUG"). Route titles are semibold.
- **Color = status only:**
  - green = on time;
  - yellow = gate/terminal chips (borrowed from airport wayfinding signs);
  - orange/red = late or problem;
  - pink-violet gradient + ✦ = prediction.
  Everything else is white on near-black, or black on white. Marketing uses purple, but the UI does not.
- **Components:**
  - big-time rows;
  - yellow wayfinding chips (`↗F4`, `🧳 2`);
  - tinted reason banners;
  - progress line with a plane;
  - vertical timeline;
  - map + sheet.
- **Density.** High, but in rows. Each row answers one question (when, where, how late) and has a single hero number.

### Lumo adopts
- **Lock + Banner + NC:**
  - for time-critical items, a **Live row**: title prefix = the object ("Goa trip · Flight 6E 123"), a hero number in `title1` tabular, and a reason line;
  - one `amber` chip for the place to be (Gate C8, Platform 4); `amber` is exactly the token's intended use;
  - the content changes with time (T-24h, T-2h, boarding, in-air, landed) and is never swapped by the user.
- **GenUI `pass`:** the struck-through scheduled time next to the new time; a reason banner *above* the data ("Delay predicted · inbound aircraft late ›").
- **Inference styling:** model guesses get the `lilac` dot + "Predicted" / "Likely", separate from facts. This is our version of Flighty's ✦.
- **Notification copy:** `<object> · <change>` as the title, with numbers in the body ("New departure 11:20 (45 min late)"). No adjectives.
- **Offline-first states:** pre-compute what the next state will need (gate, seat, booking code) so Lock still shows it with no network.

### Avoid
- Purple marketing gradients and multi-hue status in Lumo's base UI. Keep one status accent (`amber`) and `danger`.
- A full-screen map as Home's background (heavy on the S9 and not our canvas).
- Dense stat dashboards on Home. Flighty's Passport is a reward screen, not a daily surface.

---

## 3. Muse (on-device captures)

Captured on the user's phone (muse.ai web app in Chrome, 19 Nov 2026). Images: `img/muse/` (see `img/muse/SOURCES.md`). `goals_2.png` shows only the status bar on a blank page (the page had not rendered), so it is not embedded.

**Problem it solves.** Muse is a personal agent you steer with prompts instead of settings. Its four tabs answer four questions: *what should I know* (Feed), *what could you do for me* (Ideas), *what are you doing for me* (Goals), and *where does my stuff live* (Spaces).

### 3a. Feed: personal briefing you steer in words

| Top: the feed prompt | Scrolled: items |
|---|---|
| ![](img/muse/feed.png) | ![](img/muse/feed_2.png) |

- **Solves:** a news feed with no settings screen. You edit one plain-language instruction and regenerate.
- A **"YOUR FEED PROMPT" card** at the top: "Make me a feed about my interests. Keep the tone clear and direct. Ensure it is quick to skim. Try to avoid clickbait.", with `Edit` and a blue `Generate` button.
- Items: a small source glyph, a bold 3-line headline, a relative time (`7h ago`) and `···`, then a summary paragraph that opens with an inline blue source link ("OpenAI announced Monday…"), then an image. ♡ and "Discuss" sit under each item; "Discuss" hands the item to chat.

### 3b. Ideas: the agent pitches what it can do

| Top | Scrolled ("Productivity") |
|---|---|
| ![](img/muse/ideas.png) | ![](img/muse/ideas_2.png) |

- **Solves:** discoverability. The user doesn't know what an agent can do, so the agent proposes concrete jobs built from what it knows about them.
- Every card is **first person + a deliverable + the input it needs**: "I can price-watch your Black Friday wish list and tell you the moment anything drops. Send me the products and your target price. Say go and I'll buy it." / "Paste a website you love. I'll build you your own version."
- The proposals are personal, not generic: one references the user's real deadline ("plan your paper reviews back from Nov 18"), another a pending money decision ("Settle the parked $500 NBIS slice in writing").
- A meta-proposal for a dashboard: "Everything I'm doing for you, all in one place. No setup. What needs you sits up top, and it refreshes quietly every morning." That is Muse's own statement of Lumo's Home.
- Layout: a 3D object icon on the left, a bold 2-line title, a grey 3-line pitch, and `···` on the right. Cards are grouped under plain section headers ("Productivity"). There is no Start button; tapping the card opens chat.

### 3c. Goals: long-running work with a live status line

| Goals |
|---|
| ![](img/muse/goals.png) |

- **Solves:** trust in background work. Each delegated job shows *where it is now* without opening it.
- A green "● Tracking" section, then checkbox rows. Each row has a bold title and **one grey status sentence with the latest concrete fact or the blocker**:
  - "Hertz Las Vegas rental Dec 27–30 booked for $303.07 at pickup —…" (done fact + money);
  - "7 days until the cheapest departure — EVA Air Nov 25 at $904, still waiting o…" (countdown + best-so-far);
  - "Website zip delivered (366 text files); the Working Copy push is still yours t…" (**hand-back: what the user must do**);
  - "Latest 16× sensitivity build and instrument picker await testing on yo…" (waiting on the user);
  - "Decor watch paused; will resume when you ask" (paused is a sentence, not a badge).
- The checkbox lets the user close a goal; `···` on each row.

### 3d. Spaces: containers for a topic's context

| Spaces |
|---|
| ![](img/muse/spaces.png) |

- **Solves:** grouping. Research, files and chats about one topic live together ("F-1 STEM OPT Travel Risks — 2025-2…", "CoreWeave After the Close").
- A list header "Spaces ▾" (a switcher) with `···` and a blue `+`; large thumbnail cards (a generic 3D star when there is no cover) with the title and "Space · No recent activity".
- Weakness: the thumbnails carry no information, and "No recent activity" is the only status, so the cards look identical.

### 3e. Chrome and design system

- A bottom tab bar of 6 outline icons (chat, feed, ideas, goals, spaces, menu); the selected tab is filled. The Chrome URL bar is visible because it is a web app.
- Near-black canvas, dark-grey cards (radius ≈ 16), SF-like grotesk, bold large titles, grey 13–14 pt secondary text.
- One blue accent for primary actions and links; green only for "Tracking"; an ALL-CAPS kicker ("YOUR FEED PROMPT").

### Lumo adopts
- **Activity (agents) rows = Muse Goals rows:** title + one live status sentence that names the next event and its date ("Watching fares · cheapest so far ₹9,040 on 25 Nov"). The paused state is written as a sentence, not a badge.
- **Hand-back line:** when a job is waiting on the user, the status sentence says so and names the step ("Draft ready, sending is yours · Review"). Sort these rows to the top of Activity, as the Muse dashboard pitch puts it: "What needs you sits up top".
- **Spaces → entities, not folders.** Group by the people, trips and projects found in notes (P13). Give each card a real status line instead of a decorative cover.
- **Home proposals = Muse Ideas, but sparse.** At most one proposal on Home, phrased as an offer ("I can … — Start"). Dismiss it by swiping or with `···` → "Not now".
- **The steering prompt as a visible, editable object** (the Feed prompt card) for any generated surface the user wants to tune. Show it under a collapsed "How this is made" row, not at the top.

### Avoid
- A 6-icon tab bar (Lumo uses edge gestures and the Write pill).
- An ALL-CAPS kicker and per-item ♡/Discuss chrome (label noise).
- 3D object icons (they break our single icon set).
- Feeds of news. Lumo's Home is the user's own context, not content.

---

## 4. iOS 26: Lock Screen, Notification Center, Control Center

### 4a. Lock Screen

| Glass clock | Photo + clock | Edit mode | Notifications on Lock | Live Activity (flight) |
|---|---|---|---|---|
| ![](img/ios/lock_glass_clock.jpg) | ![](img/ios/lock_photo.jpg) | ![](img/ios/lock_edit_clock.jpg) | ![](img/ios/lock_notifications_stack.jpg) | ![](img/ios/newsroom_live_activities.jpg) |

- **Layout.** Date (small, semibold) above a **huge clock that fills about ⅓ of the width**. The clock is set in a tall rounded face with a Liquid Glass fill, and it tucks behind the subject on photo wallpapers. Notifications and Live Activities sit in the bottom third. Flashlight and camera are 48 pt glass circles in the bottom corners, and the home bar sits at the very bottom.
- **Edit.** Long-press opens edit mode. The clock gets a frame with a drag handle ("Drag to change the size of the clock"), "+ ADD WIDGETS" is a glass bar, and wallpaper styles change with a horizontal swipe (page dots). `Done` sits top-right.
- **Live Activity on Lock** (newsroom image, Southwest SJC→DAL):
  - a black rounded card, about 20 radius;
  - the airline mark + a "2h 24m" capsule;
  - big codes left and right, with an arc progress line and a dot;
  - a 3-column footer: Arrival Term / Arrival Gate **19** / Bag Claim **25**.
  It is Flighty's structure, adopted system-wide.

### 4b. Notification Center (stacks)

The Liquid Glass hero (`lock_notifications_stack`) shows notifications as translucent glass cards in the lower half. Each card has an app icon on the left, a bold sender on line 1, and 2 lines of body text. Media controls take the place of a notification. **Not captured yet:** a clean screenshot of an expanded stack with the "Show less" / `×` header. The Apple Support page for notifications has only icon images (https://support.apple.com/guide/iphone/view-and-respond-to-notifications-iph6534c01bc/26/ios/26). Pass 2 will retry with a review site. The Lumo spec (stack of 2 ghost layers at 0.96/0.92 scale, "Show less", swipe to clear) already matches iOS behavior.

### 4c. Control Center

| Open | Edit (remove / resize) | Controls gallery | Long-press options | Pages |
|---|---|---|---|---|
| ![](img/ios/cc_open.jpg) | ![](img/ios/cc_edit.jpg) | ![](img/ios/cc_gallery.jpg) | ![](img/ios/cc_long_press_menu.jpg) | ![](img/ios/cc_pages.jpg) |

- **Grid:**
  - a 2×2 connectivity module (airplane, AirDrop, Wi-Fi, cellular, Bluetooth; on = solid blue/green circle);
  - a 2×2 media module ("Not Playing");
  - two **tall pill sliders** (brightness, volume) that fill from the bottom, with the icon at the bottom;
  - 1×1 glass circles (rotation lock, silent, flashlight, timer, camera, remote);
  - a 2×1 Focus pill.
  The content behind is blurred heavily.
- **Pages.** Small icons down the right edge (♥, music, wifi) jump between control groups; swiping continues to the next group. [cite: Apple Support (iOS 26 Control Center figure) | Jump to other groups of controls.](https://support.apple.com/guide/iphone/use-and-customize-control-center-iph59095ec58/26/ios/26)
- **Edit** (long-press on empty space or `+` top-left): every control gets a `−` badge, and the module corners get resize handles. "Add a Control" at the bottom opens a searchable gallery sheet ("Search Controls"). [cite: Apple Support (iOS 26 Control Center figure) | Remove a control. Resize a control. Open the controls gallery.](https://support.apple.com/guide/iphone/use-and-customize-control-center-iph59095ec58/26/ios/26)
- **Long-press a control** → an in-place glass menu (Camera: Selfie, Video, Portrait, Portrait Selfie). No new screen. [cite: Apple Support (iOS 26 Control Center figure) | Touch and hold to see Camera options.](https://support.apple.com/guide/iphone/use-and-customize-control-center-iph59095ec58/26/ios/26)
- **Design system (iOS 26 Liquid Glass):**
  - glass circles and rounded rectangles with no borders, only a specular rim;
  - on-state = a solid tint fill with a white glyph; off = glass with a white glyph;
  - SF Symbols at one weight; essentially no text labels in the grid.

### Lumo adopts
- **Lock (Android 10 constraint: we own a `showWhenLocked` surface and the wallpaper, not the keyguard):**
  - a **huge `statusRow`-tabular clock**, ~96–120 sp, with the date above in `subhead`;
  - our top glow behind it;
  - at most one **Live row** (Flighty / iOS Live Activity structure) in the bottom third: object, hero number, 2–3 labeled facts (Gate / Seat / Boards).
- **CC:**
  - keep the spec grid (2×2 connectivity, tall sliders, 1×1 glyph tiles);
  - add **long-press a tile → in-place menu** (e.g. Wi-Fi → network list, Silent → Vibrate/Silent/Ring), and long-press empty space → edit mode with `−` badges;
  - no text labels in the grid.
- **NC:** keep the stacks; the Live row pins at the top of "Today", above the stacks.
- **Banner:** glass-free. Use a `group` card with an 18 radius at the top, the same anatomy as an NC card, so a banner settles into NC without restyling.

### Avoid
- Real translucency/blur on the S9 (Android 10 has no `RenderEffect`, and live blur is expensive). Use `scrim` + `elevated` as the spec says.
- A clock that tucks behind the subject (needs segmentation; it's iOS-only polish).
- Control pages with a side index; one page is enough for our set of controls.

---

## 5. Instinct (agent that lives in your texts)

| Choice (iMessage) | Booking + reactions | Trusted people | IKEA return | WhatsApp flow | Web: trusted people |
|---|---|---|---|---|---|
| ![](img/instinct/imessage_pizza_choice.jpg) | ![](img/instinct/imessage_booking_reactions.jpg) | ![](img/instinct/imessage_picnic_trusted_people.jpg) | ![](img/instinct/imessage_ikea_return.jpg) | ![](img/instinct/whatsapp_booking_flow.jpg) | ![](img/instinct/web_trusted_people.jpg) |

Also saved: `imessage_pizza_confirm_map`, `imessage_first_contact`, `web_start_texting`, `web_data_controls`, `homepage_og`.

**Problem it solves.** An agent with no app of its own. You text it, and it does chores. [cite: The Verge | Conversations with Instinct’s agent happen over text — either through iMessage, WhatsApp, or email.](https://www.theverge.com/tech/1008254/instinct-agent-ai-hands-on-muse-dots) WIRED's verdict: [cite: WIRED | Instinct got the form factor right—no open text box, just iMessage, WhatsApp, and a few helpful prompts.](https://www.wired.com/story/i-finally-found-an-ai-agent-worth-the-risk/)

- **Reactions are receipts.** The agent tapbacks the user's message (👍, 💜, 📞, 🍕) instead of replying "On it!". A reaction means *seen and started*, and a text means *result or question*. [cite: The Verge | Just brief responses, the occasional emoji reaction, and a lot more action than talk.](https://www.theverge.com/tech/1008254/instinct-agent-ai-hands-on-muse-dots)
- **Result messages are one dense sentence.** "Done! Table for 2 at 8pm tomorrow, under Alex." / "Sunday, 11–1:30 at Dolores Park. Food ordered: vegetarian for Maya… $68.40, arriving 9–10 AM." Each one packs the object, time, money and who.
- **Questions are specific and closed.** "Does 9 pm work if 8 is full?", "Veg or non-veg?". It offers a fallback rather than an open question. It asks only for the one missing thing: "I need one thing: a photo of the receipt".
- **Status lives in the chat header:** "You started sharing location with Maybe: Instinct" and a quoted-reply chip that links back to the request.
- **Trust is a settings page, not a dialog:** Your link / Requests / Trusted people / Blocked / Connections, with one `Pause connections` button. [cite: AI by Aakash | Trusted people lets you link your Instinct to someone else's, so your two agents can talk to each other.](https://www.aibyaakash.com/p/instinct)
- **Failure to learn from:** [cite: Android Authority | before I had explicitly approved the final message, Instinct went ahead and sent the email.](https://www.androidauthority.com/using-ai-agent-instinct-one-month-later-impressions-3720825/) WIRED also notes that it [cite: WIRED | doesn’t text too much.](https://www.wired.com/story/i-finally-found-an-ai-agent-worth-the-risk/)

### Lumo adopts
- **Receipt glyph:** when the brain picks up a note line or Ask request, put a small `tint` ✓ (or a clock for scheduled) on that line in Notes. No "Got it" text and no Banner.
- **Result copy = one sentence, facts first** (object · time · money · who). The same string is reused as the NC card body and the Activity row.
- **A closed question with a default:** "9 pm instead? · Yes · Other time" as an inline card in Ask, never an open "What would you like?".

### Avoid
- Sending anything outward without an explicit tap. ActionPolicy already requires approval for writes; the Instinct email incident is the reason to keep it fail-closed.
- Emoji as the only status. Reactions work in a chat but are illegible on Lock/NC; use the glyph + one sentence.

---

## 6. Nothing OS 5.0 + Essential Space

| Essential Space home | Capture | Collections | Lock glance | Split shade | Essential Apps |
|---|---|---|---|---|---|
| ![](img/nothing/essential_space_tasks.jpg) | ![](img/nothing/essential_space_capture.jpg) | ![](img/nothing/essential_space_collections.jpg) | ![](img/nothing/lock_glance_contextual.jpg) | ![](img/nothing/qs_separate_gesture.jpg) | ![](img/nothing/essential_apps_prompt.jpg) |

Also saved: `smart_collections`, `widgets_flight`, `home_widgets`, `lock_clock`.

**Problem it solves.** A hardware Essential Key captures anything (a screenshot plus a voice note), and the AI turns captures into tasks and collections. [cite: Google Play | Essential Space helps you easily gather, organize, and develop your ideas.](https://play.google.com/store/apps/details?id=com.nothing.ntessentialspace)

- **Essential Space home:**
  - the header is a **sentence with one bold count**: "You have **4 tasks** today.";
  - then SUGGESTED ("You've been capturing a lot of chairs lately. Create a new collection?" with `Dismiss` / black `Review`), EVENTS (a card with title, date chip, place chip and source-domain chip, beside the captured image), and TASKS (circle checkboxes with "12:30 today");
  - a bottom pill holds the avatar, "For you", and search.
- **Lock glance** in their dot-matrix face: `FRI 25 JUL 10:27`, then `23°C SUNNY`, then `WEEKLY DESIGN SYNC STARTING 3MIN`. It is one line per fact with inline glyph capsules, and the next event is written as a countdown.
- **Split shade:** [cite: Nothing | You can split Notifications and Quick Settings, giving each its own dedicated space.](https://us.nothing.tech/nothing-os) The settings caption reads "Swipe down from the top right to open Quick Settings. Swipe down from the top left to open…" (cropped in the source image; the other half is the notifications). That is exactly SHELL-5/SHELL-6, so a mainstream Android OEM ships our gesture model.
- **Smart Collections:** [cite: Nothing | Smart Collections automatically group related captures](https://us.nothing.tech/nothing-os); the suggestion is a yellow "Suggest content" button in the create sheet.
- **Design system:** monochrome + one accent (red on Nothing OS, yellow in Essential), dot-matrix display type for headers only, grotesk for body, and small-caps section labels.

### Lumo adopts
- **Home header sentence:** "You have **2 things** today." / "Clear until 4 pm." One `title2` sentence with one bold number, replacing a greeting.
- **The suggestion card shape:** a reason sentence + evidence thumbnails + `Not now` / `Review`. Use it for the single Home proposal (§3).
- **Capture → typed card:** a voice note or screenshot that contains an event becomes an event card with place/date/source chips in Notes, linked back to the capture.
- **Lock facts as stacked one-liners** under the clock, each with a glyph, with the next event as a countdown ("Design sync · in 3 min").

### Avoid
- A dot-matrix display face and the red accent (brand-specific; we have Fraunces for the model's voice).
- Building apps from prompts (Essential Apps): out of scope, and a security surface.

---

## 7. Rabbit OS3 (agentic OS, one conversation)

| Inline approval | Agents running | Chat (light) | Files as results |
|---|---|---|---|
| ![](img/rabbit/approval_inline_choice.jpg) | ![](img/rabbit/agents_running_bar.jpg) | ![](img/rabbit/chat_privacy_answer.jpg) | ![](img/rabbit/chat_file_results.jpg) |

Also saved: `r1_device` (the r1 used as an OS3 input device).

**Problem it solves.** One cloud agent that operates your computers and talks to you from any messaging surface. Launched 22 Sep 2026. [cite: rabbit newsroom | With OS3, there is no session list or individual threads to manage, and in their place is a single, linear conversation.](https://www.rabbit.tech/newsroom/rabbitos-3-launch) [cite: WIRED | Instead, you can access OS3 through a desktop browser, Telegram on your phone, or even iMessage.](https://www.wired.com/story/rabbit-r1-os3-jesse-lyu/)

- **Transcript type:** a speaker label + time (`os3 17:58`, `you 17:58`, with "you" in red). User turns sit in a light pill on the right; agent turns are set flush left in a large light grotesk. The agent writes in lowercase.
- **Running state = a segmented bar in the transcript:** "⁘ 3 agents running ›" with ~25 square segments filling in green. The `›` expands into the per-agent step log: ✓ reading a skill, ✓ ask user, then shell commands in mono.
- **Approval is inline:** the explanation sentence ("…please approve, and do not touch the device while i do it"), a `☑ choice` label, then a filled orange `approve playback` and an outlined `do not approve`. The button names the action.
- **Results are file rows** (`HTML index.html 14 KB download`) under the message, not attachments in a bubble.
- **Chrome:** one wide input pill with a round send button; 4 glyphs under it (attach, rabbit, theme, settings).
- **Policy statement worth copying:** [cite: rabbit newsroom | OS3 acts in response to your instructions and does not run tasks on its own.](https://www.rabbit.tech/newsroom/rabbitos-3-launch)

### Lumo adopts
- **Running strip:** while background work runs, NC "Today" and the Ask page show one row: "2 tasks running ›" + a thin segmented progress line in `tint`. Tap to expand to Activity rows (§3 status sentences); each row has a stop control.
- **Approval card verbs:** the primary button repeats the action ("Send email", "Book 8 pm"); the secondary is "Don't send". Never "OK"/"Cancel". Map them to `CONFIRM` / `REJECT`.
- **One continuous thread for Ask** (no session list), consistent with Notes being one continuous day-file.

### Avoid
- Shell commands and step logs in the default view. Keep them one tap deep, for debugging only.
- All-lowercase agent voice and red user labels (affected; hurts scanning).
- Running agents unprompted (OS3 itself disclaims it). Scheduled work in Lumo must trace back to a user request.

---

## 8. Pixel 10: Magic Cue, Daily Hub, At a Glance, Journal (+ Samsung Now Brief)

"Now Brief" is Samsung's feature (Galaxy S25 / One UI). Pixel's version is **Daily Hub**, shown in At a Glance and at the top of Discover. Both are covered here.

| Daily Hub | Magic Cue in a call | Magic Cue in Messages | Journal | Journal prompts | Now Brief | Now Bar on Lock |
|---|---|---|---|---|---|---|
| ![](img/pixel/daily_hub.jpg) | ![](img/pixel/magic_cue_call.jpg) | ![](img/pixel/magic_cue_messages.jpg) | ![](img/pixel/journal_entries.jpg) | ![](img/pixel/journal_suggestions.jpg) | ![](img/samsung/now_brief_cards.jpg) | ![](img/samsung/now_bar_lock.jpg) |

Also saved: `pixel/magic_cue_hero`, `pixel/journal_calendar`, `samsung/now_brief_hand`, `samsung/now_bar_timer`. `daily_hub` and `now_brief_cards` are only ~340 px at source.

- **Daily Hub:** a "Preview" badge; "Good morning, Mori" in a large light face; a 2-line prose summary ("The weather in San Francisco is looking good, 68°F and sunny. It's a busy day, you have 2 client meetings before lunch"); event rows with a time on the right; **"Keep these on your radar"** ("Pay your contractor bill · 1 day left"); then media carousels.
- **Magic Cue:** the answer appears *inside the app where it's needed*. In the airline's call screen, a card shows SYD → LAX, Confirmation 239VS2 and Flight QA815 with "See in Gmail", 👍/👎 and "Magic Cue results may not always be right". In Messages, place chips appear above the keyboard. [cite: TechCrunch | Magic Cue’s suggestions appear within the app you’re using and are wrapped with a rainbow-colored outline to differentiate them](https://techcrunch.com/2025/08/20/google-doubles-down-on-ai-phones-with-its-pixel-10-series/)
- **Journal:** a compose-first view, reverse-chronological entries, and an emoji calendar of moods. [cite: 9to5Google | suggestions on what to write about, like Past topics, Memories (from photos or locations), and Goals](https://9to5google.com/2025/08/20/pixel-10-journal-app/) Prompts are a soft sentence ("It sounds like you were feeling a bit of a 'mixed bag'…") with chips: Past topics · Memories · Goals.
- **Samsung Now Brief / Now Bar:** a time-of-day brief ("Good morning" → "For your commute" → "Evening brief") made of tinted cards, plus a **Now Bar pill at the bottom of Lock** for the live thing (media, timer `01:32:48`); long-press it → Remove / Now bar settings.
- **Reality check: the digest got pulled.** [cite: 9to5Google | Google today stopped showing Daily Hub at the top of your Discover feed and in At a Glance on your homescreen or lockscreen.](https://9to5google.com/2025/09/08/pixel-10-daily-hub-pause/) [cite: Ars Technica | This largely useless report was pushed to the At a Glance widget multiple times per day, making it more of a nuisance than helpful.](https://arstechnica.com/google/2025/09/google-pulls-daily-hub-ai-feature-from-pixel-10-phones/) Ars also wrote that Now Brief [cite: Ars Technica | rarely offers more than the weather and calendar reminders.](https://arstechnica.com/google/2025/09/google-pulls-daily-hub-ai-feature-from-pixel-10-phones/) As of Jan 2026 it had not returned. [cite: Android Police | To this day, it has not resurfaced](https://www.androidpolice.com/where-is-pixel-10-daily-hub/)

### Lumo adopts
- **"On your radar" rows** with a countdown on the right ("1 day left"): the right shape for bills/deadlines extracted from notifications and notes.
- **In-context cue:** when an NC card matches something Lumo knows (a booking code, an address), show one inline chip on that card, outlined in `lilac` (our inference color, §2), with the source ("from Gmail"). It replaces a separate digest.
- **Lock live slot = one pill at the bottom** (Now Bar), the same slot as the §4 Live row; long-press → Hide / Settings.
- **Journal-style prompt chips** in an empty Notes day: at most 3 ("Yesterday's open items · Photos from today · Goal").

### Avoid
- **A daily digest as a product.** No scheduled "brief" push. The Home header sentence (§6) updates silently, and Lumo posts only for a change (§2 `<object> · <change>`).
- Media and content carousels (Discover-style feeds; see §3 Avoid).
- A rainbow outline. One `lilac` hairline does the same job inside our palette.

---

## 9. Arc Search: "Browse for Me"

| Browse for Me result | Suggestions with Browse-for-Me | Pinch to summarize | Voice |
|---|---|---|---|
| ![](img/arc/browse_for_me_result.jpg) | ![](img/arc/search_suggestions.jpg) | ![](img/arc/pinch_summarize.jpg) | ![](img/arc/voice_search.jpg) |

**Problem it solves.** You type a query, and instead of a list of links it reads several pages and builds one answer page. [cite: Arc Search App Store listing | let our features BROWSE FOR ME and PINCH TO SUMMARIZE take the heavy lifting out of your search journey.](https://apps.apple.com/us/app/arc-search-find-it-faster/id6472513080) (Version 1.49.0, 19 Oct 2026.)

- **The answer is a page, not a chat:** an image collage on top, a bold serif-ish title ("Georgia O'Keeffe: Pioneer of American Modernism"), then **emoji-led bold-label bullets** ("🎨 Artist — …", "🌸 Famous Works — …"), with inline source links underlined.
- **The choice sits at the suggestion row:** every typed suggestion has a small `Browse for Me` button on the right, so it is the same list with two outcomes (search vs. build).
- **Pinch to summarize:** a physical gesture on any page collapses it into the same bullet format.
- **Voice:** a full-screen tint with a ☺ face that listens; the transcript sits at the bottom.

### Lumo adopts
- **Search row split:** in Search, each query row gets a trailing `Ask Lumo ›` affordance (SRCH-4), so the same row offers search or answer, like Browse for Me.
- **Answer layout for GenUI `answer`:** a title, then 3–6 bold-label bullets, with sources as underlined inline links in `label2`, no footnote numbers.

### Avoid
- Emoji bullets and the purple-gradient brand (our icon set and canvas rule).
- A full-screen face for voice; our Live page orb (LIVE-1) already covers it.

---

## 10. OpenAI dots (always-on agents with characters)

| In progress / Past activity | Chat with connected sources | Revision → artifact | Agent posting in Slack | Connections |
|---|---|---|---|---|
| ![](img/dots/in_progress_list.jpg) | ![](img/dots/mobile_chat_approval.jpg) | ![](img/dots/mobile_chat_update.jpg) | ![](img/dots/slack_agent_message.jpg) | ![](img/dots/connections.jpg) |

Also saved: `desktop_activity`, `characters_poster`.

**Problem it solves.** Persistent agents (each with a plush character: Alfred, Felipe, Jojo…) that work in the background across your apps. Launched 29 Sep 2026. [cite: ChatGPT dots | You manage its permissions and decide when it can act on its own or needs your approval.](https://chatgpt.com/features/dots/)

- **Activity panel:**
  - sections "In progress" and "Past activity";
  - each row has an emoji-object tile, a bold verb phrase ("Update figures") and a grey present-progressive status ("Refreshing paper figures");
  - hovering an in-progress row shows a **stop** button; `×` closes the panel.
- **Chat:**
  - the character + name pill at the top, with a call button;
  - a **connected-source chip in the thread** ("Google connected ✓" in the accent color), followed by file cards ("Customer RFP · PDF document");
  - the agent's reaction (👍) on its own result card.
- **Rules:** [cite: ChatGPT dots | Set Custom Rules to allow specific actions, require approval, or block them.](https://chatgpt.com/features/dots/)
- **In other apps** the agent posts as itself with an `AGENT` tag ("Jojo AGENT").

### Lumo adopts
- **Activity row grammar:** a verb-phrase title + present-progressive status, then past tense when done ("Comparing fares" → "Compared 4 fares"). In progress above past, with stop on the in-progress row.
- **Three-state rules per action kind** in Settings: Allow · Ask · Block. This maps 1:1 to ActionPolicy (AUTO / APPROVE / deny), so users can see and edit it.
- **Source chips in Ask answers** ("Calendar ✓", "Gmail ✓") when an answer used a connected source.

### Avoid
- Mascots/characters and per-agent colors. Lumo is one assistant with one voice.
- Multiple named agents. Show tasks, not agents.

---

## 11. Dot by New Computer (2024–2025, shut down)

| Day cards (home) | Chronicle page | Conversation | Proactive push | Permissions |
|---|---|---|---|---|
| ![](img/dot/day_cards.jpg) | ![](img/dot/chronicle_page.jpg) | ![](img/dot/conversation.jpg) | ![](img/dot/proactive_push.jpg) | ![](img/dot/permissions.jpg) |

Also saved: `chronicles_scroll`.

**Status.** [cite: New Computer | Today, we are announcing that we are winding down New Computer and our product Dot.](https://new.computer/) [cite: New Computer | Dot will remain operational until October 5](https://new.computer/) (2025). It remains the best-designed "AI journal" reference (designer: Jason Yuan).

- **Home = a stack of day cards.** [cite: Dave Klein, On the Design of Dot | Each day starts with a new empty card that simply says “Today” until you enter chat mode and start talking to Dot.](https://diklein.com/writing/on-the-design-of-dot) A card fills with a 2–3 line serif summary, and **topics are underlined links** ("Peloton ride", "zoo trip", "Father's Day get-together") that open generated topic pages; photos fan in at the corner.
- **Chronicle page:** a big serif title ("Bondi blue iMac"), "Updated Yesterday", prose, then bullet facts. These are AI-written pages *per entity* that grow over time.
- **Conversation:** user turns in white bubbles on the right; Dot's turns are unboxed serif text on a warm pink-to-white gradient; a `Sources ›` chip; "Share with Dot…" input.
- **Proactive push:** "Good morning Dave! … I was thinking about your incredible vintage Apple finds and wondering…". Klein found one assumed a hike that didn't happen. That is the risk of proactive personal copy.
- **Permissions onboarding:** three cards (Notifications, Calendar, Location), each with a one-line reason, then one `Continue`.

### Lumo adopts
- **Notes day header summary:** after a day has content, a 1–2 line Fraunces summary appears above it, with **underlined entities** (people, trips, projects) that open that entity's collected lines. It is the Chronicle idea built from the user's own notes.
- **Unboxed model text** in Ask/Live (already LIVE-1: model words in Fraunces, user words in `title2`). Dot confirms the look; keep bubbles for the user only.
- **Permission asks with a reason line each**, shown when the feature first needs them, not all at once.

### Avoid
- Push copy that asserts facts Lumo inferred ("enjoying your hike"). Proactive text may only state things Lumo has a source for, or ask.
- A pink gradient canvas and a paywalled memory. The summary is core, not premium.

---

## 12. Lumo pattern language

Distilled from §1–11. Each pattern has a name, where it lives, the rule, and its sources. Tokens are from `DESIGN_TOKENS.md`.

| # | Pattern | Where | Rule | From |
|---|---|---|---|---|
| P1 | **Object · change** | Banner, NC, Lock | The title is `<object> · <change>`, and the body is the numbers. No adjectives or exclamation marks. | Flighty, Instinct |
| P2 | **Live slot** | Lock bottom, NC top | One live thing at a time: object, hero number in `title1` tabular, 2–3 labeled facts, one `amber` chip for the place to be. Changes with time; long-press → Hide. | Flighty, iOS Live Activity, Now Bar |
| P3 | **Header sentence** | Home, Lock | One `title2` sentence with one bold count ("You have **2 things** today."). It updates silently and is never pushed. | Nothing, Daily Hub |
| P4 | **Radar rows** | Home, NC Today | A deadline item with a countdown on the right ("1 day left"), sorted by time left. | Daily Hub, Essential Space |
| P5 | **Status sentence** | Activity | A verb-phrase title + one live sentence that names the next event; present-progressive while running, past tense when done; "paused" is written out; rows waiting on the user say what is theirs and sort first. | Muse Goals, dots |
| P6 | **Running strip** | NC Today, Ask | "N tasks running ›" + a thin segmented `tint` line; expands to Activity rows with stop. Hidden when N = 0. | Rabbit OS3, dots |
| P7 | **Named-verb approval** | Ask, NC card | The reason sentence, then primary = the action's verb ("Send email"), secondary = "Don't send". `CONFIRM`/`REJECT`. Nothing outward happens without the tap. | Rabbit, dots, Instinct (failure) |
| P8 | **Closed question** | Ask, Banner | Ask only for the one missing thing, with a proposed default: "9 pm instead? · Yes · Other time". | Instinct |
| P9 | **Receipt glyph** | Notes, Ask | A small `tint` ✓ / clock on the user's line when Lumo picks it up. There is no acknowledgment text. | Instinct reactions |
| P10 | **Inference mark** | Everywhere | Model guesses get a `lilac` dot or hairline + "Likely"/source ("from Gmail"). Facts are unmarked. | Flighty ✦, Magic Cue |
| P11 | **In-place cue** | NC cards, Search | Show the suggestion on the thing it is about (one chip on the card), not in a separate digest. | Magic Cue, Arc Browse for Me |
| P12 | **One proposal** | Home | At most one offer: a reason sentence + evidence + `Not now` / `Review`. | Muse Ideas, Essential Space |
| P13 | **Day summary with entities** | Notes | 1–2 Fraunces lines above a finished day; underlined entities open that entity's lines. | Dot, Pixel Journal |
| P14 | **Answer page** | Ask (GenUI `answer`) | A title, 3–6 bold-label bullets, inline underlined sources, source chips. No chat bubble around it. | Arc, Brain GenUI, Dot |
| P15 | **Rules ledger** | Settings | Each action kind: Allow · Ask · Block, the same as ActionPolicy; one "Pause all" switch. | dots, Instinct, Rabbit |
| P16 | **Split pulls** | Shell | Top-left → NC, top-right → CC (SHELL-5/6). Validated by Nothing OS 5.0 "Separate". | Nothing, iOS |
| P17 | **Hold for options** | CC tiles, Live slot | A long-press opens an in-place menu; no new screen. | iOS CC, Now Bar |
| P18 | **Quiet by default** | System | No scheduled briefs or "thinking of you" pushes. Post only on a change the user would act on. | Daily Hub pull, Dot push, Instinct |

**Cross-cutting don'ts:** blur/glass (S9 cost), mascots, per-feature accent colors, emoji as status, feeds of content, a session list for Ask, step logs in the default view.

**Open gaps:** a clean iOS expanded-stack screenshot (§4b) is still missing; the Daily Hub and Now Brief source images are low-res (~340 px).
