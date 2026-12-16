# Lumo widget reference

## Top-level fields

| field | meaning |
|---|---|
| `v` | 2 |
| `id` | lower-case id, `a-z0-9-`. The same id updates the widget. |
| `title` | name shown in the widget picker |
| `size` | `small` (1×1), `medium` (2×2, default), `wide` (4×2). This is only the default; the user can resize. |
| `bg` | background colour, or an expression (`"=done ? '#14532D' : '#0F172A'"`). Default `accent`. |
| `bgGradient` | 2+ colours for a linear gradient background; overrides `bg` |
| `bgAngle` | gradient angle in degrees, default 135 (0 = left→right, 90 = top→bottom) |
| `border`, `borderWidth` | inner border colour and width (fraction of the short side, e.g. 0.02) |
| `state` | object of starting values. Anything the widget changes must be here. |
| `on.tap` | actions for a tap that no layer `tap` handles |
| `on.load` | actions run once each time the widget is saved |
| `on.tick` + `tick` | actions run every `tick` seconds (minimum 1) while Start is visible |
| `fetch` | list of HTTP sources, see below |
| `layers` | drawn in order, so later layers are on top. At most 64. |

If nothing handles a tap and the widget has fetches, a tap refreshes them.

## Prop values

- number / bool / plain string: a literal
- `"=expr"`: an expression, evaluated at every draw
- `"text {{expr}} more"`: a template; each `{{}}` is evaluated and turned into text
- lists such as `values`, `grad`, `points`: a JSON list, or an expression that returns a list

## Layer types and props

Common props on every layer:

- `visible` (bool expression)
- `alpha` (0..1)
- `rotate` (degrees), with pivot `px`, `py` (default: the layer's centre)
- `repeat` (list, number or object), which binds `item`, `index` and `total`
- `tap` (actions, run when the user taps this layer's box). `tapX` and `tapY` are bound for the tap.

Shapes take `fill`, `stroke` and `sw` (stroke width), plus `grad` (colour list, overrides fill) and `angle` (gradient direction). `cap` is `round` (default) or `butt`.

| type | props |
|---|---|
| `rect` | `x y w h` (top-left + size), `r` corner radius |
| `circle` | `cx cy r` |
| `arc` | `cx cy r start sweep`. `start` defaults to -90 (12 o'clock) and `sweep` to 360. With a fill it draws a pie wedge; with a stroke, a ring segment. |
| `line` | `x1 y1 x2 y2`, `stroke` (or `color`), `sw` |
| `path` | Either `points` `[[x,y],…]` (tile fractions, `closed`), or `values` (numbers) inside a box `x y w h` → line chart, auto-scaled (or set `min`/`max`). `stroke` draws the line, `fill`/`grad` the area under it. |
| `bars` | `values`, box `x y w h`, `color`, optional per-bar `colors`, `bg` (track colour), `gap`, `r`, `min`, `max` |
| `text` | `text`, `x y` (y = top of the text), `w` (box width, default 0.9), `size`, `color`, `weight` (light, semilight, regular, semibold, bold, mono), `align` (left, center, right; x is the left edge, centre or right edge), `maxLines` (default 2, ellipsized), `tracking` |
| `glyph` | `name`, `x y` (centre), `s` (size), `color`. Names: search pin unpin resize globe back more check start phone message camera settings app list add note hourglass music play pause prev next torch alarm bell scan nav send wallet detox. Any other name is rejected by `widget-save`, so draw other icons from shapes or use a text character. |

Colours: `#RGB`, `#RRGGBB`, `#AARRGGBB`, names (white black red green blue orange yellow purple pink gray transparent), `accent` (the user's theme colour), `fg`, `bg`, `subtle`, `surface`, or functions `mix() alpha() hsl() rgb()`.

## Expressions

These look like JavaScript:

- numbers, `'strings'` or `"strings"`, `[lists]`, `{objects}`, `true false null`
- `+ - * / %` (`+` joins strings), `== != < <= > >=`, `&& || !`, `a ? b : c`, `a ?? fallback`
- member access `a.b`, `a[i]`, `a['key']`, and `.length` on lists and strings
- lambdas: `v => v * 2`, `(v, i) => …`

Statements (actions only):

- `name = value`, `a.b[i].c = value`, `+= -= *= /= %=`
- several statements separated by `;`
- Assigning creates nested keys as needed.

Built-in names:

- `now.ms now.year now.month now.day now.weekday` (1 = Mon)
- `now.hour now.hour12 now.minute now.second now.yday now.ampm now.date`
- `battery` (0..100), `charging`, `size` (`'small'|'medium'|'wide'`), `aspect` (w/h), `accent`, `PI`
- inside `repeat`: `item index total`
- inside taps: `tapX tapY`
- inside a fetch `then`: `res`

Reading `now` or time functions makes Lumo redraw every minute; reading `now.second` or `now.ms` redraws every second.

### Live phone stats: `sys`

`sys` is real data read from the phone by Lumo itself, refreshed every 2 seconds. Reading `sys` makes the tile redraw every second while Start is visible. No Termux script or background loop is needed, so never write one to feed a widget phone stats.

- `sys.ramUsed sys.ramTotal sys.ramFree` bytes, `sys.ramPct` 0..100
- `sys.swapUsed sys.swapTotal` bytes, `sys.swapPct`
- `sys.storageUsed sys.storageTotal sys.storageFree` bytes, `sys.storagePct` (internal storage)
- `sys.uptime` ms since boot (`dur(sys.uptime)` formats it)
- `sys.cpuTemp sys.gpuTemp sys.skinTemp sys.batteryTemp` °C, `sys.batteryVolt` volts
- `sys.cpuCount`, `sys.cores` a list of `{mhz, maxMhz, pct}` per core, `sys.cpuFreqPct` the average
- `sys.load1 sys.load5 sys.load15` load averages

Android does not let apps read real CPU usage. `cores[i].pct` and `cpuFreqPct` are each core's current clock speed against its top speed: call them clock or freq in the widget, never "usage". Any `sys` value can be missing on some phones, so guard with `has(sys, 'cpuTemp')` or `get(sys, 'cpuTemp', 0)`. Bytes to GB: `fixed(sys.ramUsed / 1e9, 1)`. For a history graph, push a reading into state from `on.tick`, e.g. `"tick":3,"on":{"tick":"temps = push(temps, round(get(sys,'cpuTemp',0)), 30)"}`.

### Functions

Maths:
- `abs min max round(x, digits?) floor ceil clamp(x, lo, hi) sqrt pow sin cos tan atan2 rad deg`
- `mod(a, b)`, always ≥ 0
- `lerp(a, b, t)`
- `rand()` 0..1, `rand(n)` 0..n-1, `rand(a, b)` a..b
- `sign`

Text:
- `str num int bool upper lower trim cap`
- `pad(x, width, char='0')`
- `replace(s, from, to)`, `split(s, sep)`, `join(list, sep)`
- `contains startsWith endsWith repeatStr(s, n)`
- `slice(s|list, from, to?)`

Lists (all return new lists; assign the result back):
- `len first last at(list, i)` (negative i counts from the end)
- `push(list, v, maxLen?)` keeps the newest `maxLen`
- `unshift(list, v)`, `remove(list, i)`, `insert(list, i, v)`
- `range(n)` / `range(a, b)`
- `map filter find findIndex some every count(list, fn)`
- `sum avg`
- `sort(list, keyFn?)`, `reverse`
- `indexOf unique`
- `norm(list)`, scaled to 0..1

Objects and data:
- `keys values has(obj, key)`
- `get(obj, 'a.b.0.c', fallback?)`, a safe deep read with dot path
- `merge(a, b)`, `type(v)`
- `json(v)` turns a value into a string, `parse(s)` turns a string into a value
- `if(cond, a, b)`

Number formatting:
- `fixed(x, d)` → `"1.50"`
- `commas(x, d)` → `"1,234.50"`
- `compact(x)` → `"1.2M"`
- `signed(x, d)` → `"+2.40"`
- `pct(now, base)` is the % change

Time:
- `time('HH:mm')` (Java DateTimeFormatter patterns such as `EEE d MMM`, `h:mm a`)
- `time(pattern, ms)`
- `days('2027-03-01')` is whole days from today
- `dur(ms)` → `"25:00"`, or `"1:01:05"`
- `ago(ms)` → `"5m ago"`
- `ms('2027-03-01T09:00')` parses a date to epoch ms; `ms()` is now
- `weekday(ms?, full?)`

Colour:
- `mix(c1, c2, t)`, `alpha(c, a)`
- `hsl(h 0..360, s 0..1, l 0..1, a?)`, `rgb(r, g, b, a?)`

Effects. These run after the actions finish, and only on the phone:
- `fetch()` refreshes all sources, `fetch('name')` refreshes one
- `open('Spotify')` takes an app name or package
- `url('https://…')` also accepts `tel:` and `geo:` links
- `prompt('text')` sends text to the AI chat
- `toast('msg')`, `vibrate()`, `copy('text')`

Limits:
- 512 items per list, 4000 characters per string
- a step budget per run; runaway loops raise an error
- 96 repeated instances in total
- `state` must stay under about 48 KB

## Fetch

```json
"fetch":[{"name":"wx","url":"https://api.open-meteo.com/v1/forecast?latitude={{lat}}&longitude={{lon}}&current=temperature_2m",
          "every":30,"headers":{"Accept":"application/json"},
          "then":["temp = res.current.temperature_2m","updated = now.ms"]}]
```

- `url` is a template that must resolve to `https://`. It is re-resolved on every refresh, so switching `state` (for example the selected ticker) and calling `fetch()` loads the new source. Results for an old URL are discarded.
- `every` is in minutes (minimum 1, default 15). Sources refresh while their widget is on Start.
- `then` runs with `res` = the parsed JSON (or the raw text if it isn't JSON). Without `then`, the whole response is stored in state under `name`.
- Keep only what you need in state. Don't store a whole large response.
- An error is kept on the widget and shown by `lumo widget-get` / `widget-list`. Old values stay on screen.
- Only public data. Never put the user's secrets in a widget unless they explicitly give you a key for that purpose.
