# /// script
# requires-python = ">=3.10"
# dependencies = ["pyyaml>=6"]
# ///
"""Keep the example HA files and the app's copies in step.

    uv run tools/check_examples.py          # fails when app/src/test/resources/agent/example-agent.json is stale
    uv run tools/check_examples.py --write  # regenerates it from examples/home-assistant/dashboard.yaml

The app's unit tests parse the JSON copy (AgentHomeConfig) and check the built-in defaults against it.
"""
import json
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
DASH = ROOT / "examples/home-assistant/dashboard.yaml"
PKG = ROOT / "examples/home-assistant/packages/agent_clock.yaml"
OUT = ROOT / "app/src/test/resources/agent/example-agent.json"


class Loader(yaml.SafeLoader):
    pass


Loader.add_multi_constructor("!", lambda loader, suffix, node: None)  # HA tags such as !include


def main() -> int:
    agent = yaml.load(DASH.read_text(encoding="utf-8"), Loader=Loader)["agent"]
    text = json.dumps(agent, indent=1, ensure_ascii=False) + "\n"
    pkg = yaml.load(PKG.read_text(encoding="utf-8"), Loader=Loader)
    scripts = {f"script.{k}" for k in pkg.get("script", {})}
    used = set()
    for b in agent["buttons"]:
        for key in ("tap", "hold"):
            steps = b.get(key) or []
            for s in steps if isinstance(steps, list) else [steps]:
                if str(s.get("entity_id", "")).startswith("script."):
                    used.add(s["entity_id"])
    for a in agent.get("alarm", {}).get("actions", []):
        if str(a["tap"].get("entity_id", "")).startswith("script."):
            used.add(a["tap"]["entity_id"])
    missing = sorted(used - scripts)
    if missing:
        print("scripts used by the dashboard but not defined in the package:", missing)
        return 1
    if "--write" in sys.argv:
        OUT.write_text(text, encoding="utf-8")
        print(f"wrote {OUT.relative_to(ROOT)}")
        return 0
    if not OUT.is_file() or OUT.read_text(encoding="utf-8") != text:
        print(f"{OUT.relative_to(ROOT)} is stale: run uv run tools/check_examples.py --write")
        return 1
    print("examples OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
