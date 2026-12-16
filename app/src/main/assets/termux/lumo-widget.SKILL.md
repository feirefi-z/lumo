---
name: lumo-widget
description: Design, build, test and update custom Lumo launcher Start Screen widgets of any kind and any visual style (interactive counters, checklists, timers, switchers, live API data, charts, clocks, dashboards) with lumo widget-save. Use whenever the user asks to create, edit, restyle, list, pin or delete a Lumo widget, or when Widget Maker mode is active.
---

# Lumo widgets

A Lumo widget is one JSON object: **state** plus **layers** that draw from it, plus **actions** that change it. Lumo runs everything on the phone with a small sandboxed expression language. You are only involved when creating or editing. Taps, timers and API refreshes never call you, so everything the widget must do later has to be written into the JSON now.

## Workflow

1. Work out what the widget shows, what a tap does, and whether it needs live data. If it is an edit, run `lumo widget-get <id>` first and change that JSON, keeping its `id`.
2. Write the JSON. Read `REFERENCE.md` (next to this file) for every prop and function. Read `EXAMPLES.md` for complete widgets to adapt.
3. Save it with `lumo widget-save '<single-line json>'`. If it prints `not saved, fix these:`, fix every listed problem and save again. Read the warnings as well.
4. **Look at it.** Run `lumo widget-render <id>` (optionally `small|medium|wide`) and view the jpg path it prints. Fix overlaps, cramped text and poor contrast, then save again.
5. Test interactions with `lumo widget-tap <id> <x> <y>` (0..1 tile coordinates). It prints the new state. Render again to see the result.
6. Reply in one or two plain sentences saying what the widget does. Lumo shows the live preview card with an "add to start" button, so don't paste the JSON.

Use `lumo widget-pin <id>` only if the user asks to put it on Start.

## Skeleton

```json
{"v":2,"id":"water","title":"Water","size":"medium","bg":"#0F172A",
 "state":{"cups":0,"goal":8},
 "on":{"tap":"cups = cups >= goal ? 0 : cups + 1"},
 "layers":[
  {"type":"arc","cx":0.5,"cy":0.45,"r":0.32,"stroke":"#1E293B","sw":0.08},
  {"type":"arc","cx":0.5,"cy":0.45,"r":0.32,"stroke":"#38BDF8","sw":0.08,"sweep":"=360 * cups / goal"},
  {"type":"text","text":"{{cups}}/{{goal}}","x":0.5,"y":0.36,"size":0.2,"align":"center","weight":"semibold"},
  {"type":"text","text":"cups","x":0.5,"y":0.83,"size":0.1,"align":"center","color":"#94A3B8"}]}
```

## Rules that matter

- Coordinates and sizes are fractions of the tile (0..1). `r` and `sw` are fractions of the tile's shorter side. Text `size` is a fraction of tile height.
- Any prop can be dynamic. A string that starts with `=` is an expression (`"=360 * cups / goal"`). A string containing `{{...}}` is a template. Anything else is a literal.
- Actions are statements such as `cups += 1; toast('saved')`. Write them as a string, or as a list of strings run in order. They go in `on.tap`, `on.load`, `on.tick`, a layer's `tap`, or a fetch's `then`.
- Put every value the widget changes in `state` with a starting value. Nothing persists outside `state`.
- Live data: use `fetch` with an https URL (it can use templates like `{{items[i].sym}}`), and map the response with `then` actions (`res` holds the parsed JSON). Pick public APIs that need no key unless the user gives one. Before saving, check the response shape with `curl -s '<url>' | head -c 1500`.
- Phone stats (RAM, swap, storage, temperatures, core clocks, uptime) come from the built-in `sys` object (see REFERENCE.md). It is live and real, so never run a Termux script that re-saves a widget to feed it data.
- Lists of things (todos, stocks, days) use one layer with `"repeat":"=list"`, which gives you `item`, `index` and `total`. A layer `tap` inside a repeat knows which `index` was tapped.
- Sizes: `small` is a 1×1 square, `medium` a 2×2 square, `wide` 4×2 (aspect about 2). The user can resize, so use `size`/`aspect` in expressions if a layout needs to adapt, or keep content safely inside the tile at every size.
- Style is fully up to you: flat Metro, neon, glass-like gradients, retro, minimal. Use `bg`, `bgGradient`, `border`, `grad` on shapes, `alpha`, `rotate` and fonts (`weight`: light, semilight, regular, semibold, bold, mono). Keep strong contrast and generous padding (about 0.06 at the edges).
- Lumo bakes rounded corners into tiles itself, so don't draw your own outer rounding.
- Write ids in lower case with `-` only. Saving with an existing id updates that widget and keeps the user's live state for keys whose initial value didn't change.
