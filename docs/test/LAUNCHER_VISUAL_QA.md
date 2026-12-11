# Launcher visual acceptance

## What's broken

- The previous build seeded a personal Work tab in startup and targeted a named Notion page. Public onboarding should start with **Home** alone; Work and all other Focuses are user-created. Existing user scopes must be preserved on update.
- On the Galaxy S9 at 1080 × 2220, the plus appeared as a very small, low-contrast glyph in the Focus navigation. It must stay visible with zero or many Focuses.
- Home had no unambiguous Lumo Settings shortcut. The search field opened the keyboard, which crowded out the initial shortcuts.
- Agent reused the Search drawer, so the launcher clock, drawer grip, and keyboard left too little room for the conversation.
- The old swipe moved the entire surface, then cleared the transform while Android was still building the next page. Preserve transition continuity without moving the header or blocking vertical scroll.

## Check before shipping

1. On a fresh profile, Home is the only Focus tab. Add a custom Focus from the visible, labeled plus. A previous install keeps its custom scopes and journals.
2. Use short and long drags between adjacent Focuses. The body tracks the finger; tab strip and top controls stay still. The page must not snap back when Android returns the next page late. A vertical scroll, native back gesture, or gesture on a card must not switch Focus.
3. Open Lumo Settings directly from Home, with no IME. Separately open Search with the IME visible and verify that the shortcut row is still reachable on a short viewport. Close Settings back to Home.
4. Models has exactly three text choices: Small (interactive and low-effort background), Reasoning, and Classifier. Provider connection has credentials and status, not another model picker. Voice shows local transcription and Live separately.
5. Run the browser gesture and layout checks. On S9 capture only Lumo screens (no source contents or credential fields), exercise Home → Settings and add/drag a test-scoped Focus, and note any visible jank. Browser gesture behavior is not an S9 frame-rate result.
6. Use short synthetic previews with public places. Tap the actual Maps/Uber handoff, look for the exact destination inside the target app, and stop before navigation or a ride request. Never sign in, book, send, or apply a lasting rule. Distinguish a successful payload or app launch from verified prefill.
7. With the Search keyboard visible, submit a short synthetic query. Agent should dismiss the keyboard, fill the safe screen, and show its own Back/Chats header without Home's clock or the drawer grip. Swiping a long reply should scroll the transcript, not dismiss Agent. Type and submit a follow-up in Agent and check the keyboard yields space again. Check Agent's Back arrow and system Back; Search itself should still be a drawer.
