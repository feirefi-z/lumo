---
name: lumo-widget
description: Design, build, and update custom Lumo launcher Start Screen widgets in any visual style (clocks, countdowns, trackers, rings, charts, dashboards, minimalist/retro/neon/Metro cards) using lumo widget-save. Use whenever the user asks to create, edit, restyle, list, pin, or delete a Lumo widget, or when Widget Maker mode is active.
---

# Lumo Widget Maker

Build any custom native-Canvas widget for the user's Lumo launcher Start Screen and save it with one shell command:

```bash
lumo widget-save '<SINGLE_LINE_JSON>'
```

Other commands:
- `lumo widget-get <id>` — print an existing widget's JSON before modifying it
- `lumo widget-list` — inspect existing custom widgets (`id | title | size | layers`)
- `lumo widget-pin <id>` — pin directly to Start (only if the user asks; chat already shows an "add to start" button)
- `lumo widget-delete <id>` — delete a custom widget

## Coordinate System & Schema

All positions and sizes are normalized `0.0` to `1.0` so widgets scale crisply on any tile size (`small` 1×1, `medium` 2×2, `wide` 4×2) and any screen density. Radii and stroke widths are fractions of `min(width, height)`.

```json
{
  "id": "slug_name",
  "title": "Short Title",
  "size": "small | medium | wide",
  "bg": "#111318 | accent | surface | bg | chrome",
  "bgGradient": ["#1a103d", "#0b0e17"],
  "bgAngle": 135,
  "borderColor": "#26FFFFFF",
  "borderWidth": 0.012,
  "onTap": "" | "refresh" | "increment" | "increment:5" | "decrement" | "reset" | "toggle" | "open:<app>" | "url:<https://...>" | "prompt:<text>",
  "counter": 0,
  "counterMax": 8,
  "toggled": false,
  "vars": {"key": "fallback"},
  "dataUrl": "https://any-public-json-api.example/endpoint",
  "dataMap": {
    "val": "nested.path.0.field",
    "prev": "nested.path.0.previous",
    "pct": "=pct(val,prev)",
    "diff": "=diff(val,prev)",
    "series": "nested.path.0.history_array"
  },
  "refreshMins": 15,
  "layers": []
}
```

### Live API Auto-Refresh (Zero AI on Refresh)
Whenever a widget needs live internet data (weather, prices, scores, stats, feeds — any HTTPS JSON endpoint):
- Set `dataUrl` to the HTTPS JSON endpoint, `dataMap` to dot-paths (supports array indices including `-1` for last element, plus computed `=pct(a,b)` and `=diff(a,b)`), and `refreshMins` (e.g. `15`).
- Set `onTap: "refresh"` (or leave `onTap` empty) so tapping the tile fetches fresh data directly in Lumo (<300ms, no AI).
- Always put sensible initial values in `vars` as fallbacks (you can optionally test the URL once with `curl` to verify the exact JSON path before calling `lumo widget-save`).
- If a `dataMap` path points to a JSON array of numbers (like a price history or hourly forecast), Lumo normalizes it to `0..1` and stores it in that var — bind it to any `path` or `bars` layer with `"seriesVar": "<varName>"` for live sparklines and bar charts!

### Layer Types (drawn back-to-front, max 48)
- `rect`: `x, y, w, h, r, fill, stroke, strokeWidth, alpha`, optional `progressExpr: "counter" | "battery" | "toggle"` (scales `w` live 0..1)
- `circle`: `cx, cy, r, fill, stroke, strokeWidth, alpha`
- `arc`: `cx, cy, r, startAngle (-90 = top), sweepAngle, stroke, strokeWidth, fill, cap ("round"|"butt"), alpha`, optional `sweepExpr: "counter" | "battery" | "hour" | "minute" | "second"`
- `line`: `x1, y1, x2, y2, stroke, strokeWidth, cap, alpha`
- `path`: `points: [[x,y], ...]` OR `seriesVar` with `x, y, w, h` bounds, `closed, fill, stroke, strokeWidth, alpha` (live sparklines, waveforms, custom icons, polygons)
- `bars`: `x, y, w, h, values: [0..1, ...]` OR `seriesVar`, `color, bgColor, gap, r, alpha` (live bar charts, habit strips, equalizers)
- `text`: `text, x, y, w (default 0.9), size (fraction of tile height, 0.04..0.7), color, weight ("light"|"semilight"|"regular"|"semibold"|"bold"|"mono"), align ("left"|"center"|"right"), maxLines, alpha`
  - For `align: "center"`, `x` is the horizontal center (e.g., `x: 0.5`). For `align: "right"`, `x` is the right edge.

### Live Dynamic Tokens (in any `text` layer)
- Time/date (auto-ticks every second when used): `{{time}}`, `{{time24}}`, `{{ampm}}`, `{{hour}}`, `{{minute}}`, `{{second}}`, `{{date}}`, `{{day}}`, `{{dayShort}}`, `{{dayNum}}`, `{{month}}`, `{{monthShort}}`, `{{year}}`
- Device: `{{battery}}`, `{{batteryNum}}`, `{{charging}}`
- Countdown: `{{countdown:YYYY-MM-DD}}` (days remaining)
- Interactive state: `{{counter}}`, `{{counterMax}}`, `{{counterPct}}`, `{{toggle:ON:OFF}}`, `{{var:key}}`

## Design Craft Rules

1. **Generous breathing room:** keep margins `>= 0.07` from all edges.
2. **No overlapping text:** verify `y + size * maxLines` stays cleanly above the next text layer's `y`.
3. **Clear visual hierarchy:** 1 hero element (big number, ring, clock, or chart) + 1–2 concise supporting labels.
4. **High contrast:** use `#FFFFFF` / `#E5E7EB` on dark surfaces, `#94A3B8` / `#99FFFFFF` for secondary labels, and a vivid accent color for the focal point.
5. **Fast iteration:** when the user asks to tweak a widget you just made, reuse the exact same `id` so it updates in place on both chat and Start.
6. **One-shot execution:** run `lumo widget-save '<json>'` with valid single-line JSON (escape single quotes safely, or use a heredoc `lumo widget-save "$(cat <<'EOF' ... EOF)"`), then reply in 1–2 short sentences.

## Reference Blueprints

**1. Interactive Ring Counter (medium):**
```json
{"id":"water_ring","title":"water","size":"medium","bgGradient":["#0B132B","#1C2541"],"bgAngle":145,"onTap":"increment","counter":0,"counterMax":8,"layers":[{"type":"arc","cx":0.5,"cy":0.46,"r":0.30,"startAngle":0,"sweepAngle":360,"stroke":"#22FFFFFF","strokeWidth":0.065},{"type":"arc","cx":0.5,"cy":0.46,"r":0.30,"startAngle":-90,"sweepExpr":"counter","stroke":"#38BDF8","strokeWidth":0.065,"cap":"round"},{"type":"text","text":"{{counter}}/{{counterMax}}","x":0.5,"y":0.36,"w":0.6,"size":0.18,"color":"#FFFFFF","weight":"semibold","align":"center","maxLines":1},{"type":"text","text":"GLASSES","x":0.5,"y":0.55,"w":0.6,"size":0.08,"color":"#94A3B8","weight":"semibold","align":"center","maxLines":1},{"type":"text","text":"tap to add","x":0.5,"y":0.84,"w":0.84,"size":0.085,"color":"#38BDF8","weight":"regular","align":"center","maxLines":1}]}
```

**2. Minimal Exam Countdown (medium):**
```json
{"id":"exam_countdown","title":"exams","size":"medium","bg":"#0D0F14","borderColor":"#1FFFFFFF","borderWidth":0.012,"layers":[{"type":"text","text":"DAYS LEFT","x":0.09,"y":0.11,"w":0.82,"size":0.085,"color":"#F59E0B","weight":"semibold","align":"left","maxLines":1},{"type":"text","text":"{{countdown:2027-03-01}}","x":0.08,"y":0.24,"w":0.84,"size":0.42,"color":"#FFFFFF","weight":"light","align":"left","maxLines":1},{"type":"line","x1":0.09,"y1":0.74,"x2":0.91,"y2":0.74,"stroke":"#22FFFFFF","strokeWidth":0.008},{"type":"text","text":"until 1 mar 2027","x":0.09,"y":0.80,"w":0.82,"size":0.095,"color":"#9CA3AF","weight":"regular","align":"left","maxLines":1}]}
```

**3. Wide Clock + Live Battery Bar (wide):**
```json
{"id":"terminal_clock","title":"clock","size":"wide","bg":"#090B10","borderColor":"#2622C55E","borderWidth":0.012,"layers":[{"type":"text","text":"{{time24}}","x":0.06,"y":0.12,"w":0.56,"size":0.48,"color":"#22C55E","weight":"mono","align":"left","maxLines":1},{"type":"text","text":"{{dayShort}} · {{date}}","x":0.06,"y":0.68,"w":0.56,"size":0.14,"color":"#94A3B8","weight":"mono","align":"left","maxLines":1},{"type":"text","text":"BAT {{battery}} {{charging}}","x":0.94,"y":0.22,"w":0.34,"size":0.13,"color":"#E2E8F0","weight":"mono","align":"right","maxLines":1},{"type":"rect","x":0.62,"y":0.46,"w":0.32,"h":0.12,"r":0.04,"fill":"#1E293B"},{"type":"rect","x":0.62,"y":0.46,"w":0.32,"h":0.12,"r":0.04,"fill":"#22C55E","progressExpr":"battery"}]}
```
