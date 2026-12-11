#!/usr/bin/env python3
"""Wrap the two snapshots produced by LauncherMaintenanceDemoTest in the real Home shell."""
import argparse
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path)
args = parser.parse_args()
repo = Path(__file__).resolve().parents[2]
assets = repo / "app/src/main/assets/genui"
snapshots = repo / "app/build/launcher-maintenance-demo"
read = lambda name: (assets / name).read_text(encoding="utf-8")
css = "\n".join(read(name) for name in ("components.css", "lumo-tokens.css", "glyphs.css", "lumo-glyphs.css", "openui.css"))
shell = read("shell.html").replace("{{CSS}}", css).replace("{{OPENUI}}", read("openui-host.js") + "\n" + read("openui.js"))
first = (snapshots / "01-default.html").read_text(encoding="utf-8")
second = (snapshots / "02-agent-policy-after-restart.html").read_text(encoding="utf-8")
demo = """
<header id="demo" style="position:sticky;top:0;z-index:20;padding:12px;background:#16251f;color:white;font:14px system-ui">
  <strong>Lumo Agent · Home freshness replay</strong>
  <p>Synthetic feed: 1-hour, 8-hour, and 7-day-old posts. The oldest stays in the source but never appears on Home.</p>
  <button id="default" aria-pressed="true">Default (48h)</button>
  <button id="after" aria-pressed="false">After Agent Apply + restart (6h)</button>
  <span id="result" role="status">Two notices on Home.</span>
</header>
"""
# The buttons swap the snapshots generated in the regression test. This file does not call an agent or connect to a device.
switcher = """
<script>
for (const id of ['default', 'after']) {
  document.getElementById(id).onclick = () => {
    document.getElementById('surface').replaceChildren(document.getElementById('snapshot-' + id).content.cloneNode(true));
    document.getElementById('default').setAttribute('aria-pressed', String(id === 'default'));
    document.getElementById('after').setAttribute('aria-pressed', String(id === 'after'));
    document.getElementById('result').textContent = id === 'default' ? 'Two notices on Home.' : 'Only the newest notice remains on Home.';
  };
}
</script>
"""
page = shell.replace("{{CONTENT}}", first).replace('<main id="surface">', demo + '<main id="surface">')
page = page.replace("</body>", '<template id="snapshot-default">' + first + '</template>'
    + '<template id="snapshot-after">' + second + '</template>' + switcher + '</body>')
args.output.write_text(page, encoding="utf-8")
