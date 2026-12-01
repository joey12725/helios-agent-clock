#!/usr/bin/env bash
# Renders docs/images/{home,music,night,call}.png (800x480) from docs/mockups/screens.html with headless Chromium.
# The mockup uses the app's AgentTheme tokens (pasted in from AgentTheme.css()), fonts, MDI icons and the placeholder
# pose pack. These are mockups of the layouts, not captures from a device.
set -euo pipefail
cd "$(dirname "$0")/.."
browser=${CHROMIUM:-$(command -v chromium || command -v chromium-browser || command -v google-chrome)}
for s in home music night call; do
  "$browser" --headless=new --no-sandbox --disable-gpu --allow-file-access-from-files --hide-scrollbars \
    --window-size=800,480 --screenshot="docs/images/$s.png" "file://$PWD/docs/mockups/screens.html#$s" 2>/dev/null
done
echo "wrote docs/images/{home,music,night,call}.png"
