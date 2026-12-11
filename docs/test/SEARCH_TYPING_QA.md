# Quiet Search/Agent bar device QA

Use synthetic input on a controlled Android test profile. No personal messages, unapproved API calls, or outward actions.

1. Type map, then maps, slowly and quickly. Apps and exact local answers should appear after a 100 ms pause. Indexed matches follow; late semantic matches append instead of reshuffling. Clear/paste rapidly; older results cannot appear or open for the newer draft.
2. Type “Could you find the updated apartment lease from last month?” and pause mid-sentence, then at the end. Search and Ask Agent stay beside the dock. With clearly request-like text, there is no speculative index lookup; Ask Agent is visually prominent. Explicit Search or keyboard Search searches the whole phrase locally. A deliberate Ask Agent tap is the only way this bar sends to Agent.
3. Enter a precise long search, a basic conversion, and an airport/date quick entry. The full search, local answer, and entity chips remain available.
4. With Samsung Keyboard or Gboard and a composing Japanese/Chinese IME, leave an uncommitted candidate visible longer than 100 ms; results and submission should stay inactive. Commit the candidate and verify Search. Switch Focus while search work is pending and verify old results are gone, including on Search everywhere / Back to Focus.
5. Check both actions reachability above IME at 320 and 360 dp, normal and large text, dark and light. Verify Settings and Past Chats on empty Search are unchanged.

SearchTypingTest covers mode, stale permission/draft revisions, and stable result IDs. It does not establish physical device smoothness or keyboard behavior.
