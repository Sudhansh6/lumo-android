# Unified Search and Chat: device QA

Use a controlled Android profile with synthetic data. Disable paid model providers or use an offline stub. Don't open a personal source to run these checks.

1. Open Home's bottom field and type a short app name, then paste a long question. No local results or Agent call should occur while editing. Confirm one Send button and no Search/Ask choices.
2. Submit a question that matches a synthetic note. The app should show one user turn and the matching local result before the Agent response. Repeat with the hardware Enter key and keyboard Send. A double tap or repeated Enter while a turn is pending must not add a second turn.
3. Submit a follow-up from the conversation. It uses the same local-results-then-Agent sequence. Stop during lookup or a streaming reply; it must not dispatch a stopped lookup into a model turn or start another response.
4. Open a Focus with a synthetic note inside it. Submit in Focus and verify a matching note outside it is not shown. Use Search everywhere explicitly to widen the request. Switch or lock during a pending lookup; no previous Focus results should be exposed or open after access changes.
5. On a Japanese or Chinese IME, leave an uncommitted candidate in the field. It must not submit. Commit the candidate and then Send. Confirm keyboard dismissal, readable results, and existing Settings and Past chats shortcuts at narrow width and large text.
6. Submit an empty query and an input that starts a private Phone request. Empty does nothing. The Phone request stays in the existing reviewed route, without any local search result or model call for that draft.

`SubmittedSearchTest` exercises the real AskSession submit entry with a synthetic search adapter. It checks content stays outside the chat transcript, duplicate Send, the pending presentation boundary, Stop, and scoped/limited lookup.
