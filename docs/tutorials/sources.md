# Any website can be a source

1. Search for **sources** and open Sources (or go to Settings › Sources).
2. Tap **Add source**, enter a website, and sign in if the site needs it. You sign in on the site's own page, inside
   Lumo's separate browser.
3. Lumo reads the site in the background. Open the source's row while it syncs to watch each step live, for example:
   - ↳ Opening web.whatsapp.com
   - ↳ Connected · waiting 40s for new messages
   - ↳ Found 19 rows · scrolling for more
   - ↳ Read 19 rows · saving
   - ↳ Saved
4. The items then appear in Search, in Agent answers, and on Home when they need you. **Sync now** reads it again;
   **Unlink** forgets the sign-in.

If a read stops early, the row says why, for example "The last sync stopped before it finished". Verified on the phone on
7 Dec.

**Public page only** means the reader could read the page and found a sign-in option, but hasn't verified access to account records. Use **Log in** on that source to open its own website. Lumo never logs in on its own. A login block instead says **Waiting for login**.

To change the buttons on an existing source, name it in Agent: for example, “Put Open website first on Example News.” Review and apply the proposed layout. This doesn't run a button or grant access. **Unlink** is still available under **Manage**.

### Teach Lumo a public list

Link the HTTPS website first. Then type **Learn reader for example.org** in Agent, using the exact domain or source name shown in Sources. If Lumo can verify one list with distinct record links, it shows a review. **Apply** saves the mapping and schedules a read. **Undo** restores the prior configuration. Ask the same way after a change to the page layout.

This reads static public HTML without using browser credentials, following redirects, or running the website's scripts. It is not a reader for signed-in chats, order histories, or layouts built by JavaScript.
