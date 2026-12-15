# Lumo widget examples

These are complete widgets that work. Adapt the idea, don't copy the look: restyle colours, fonts and layout to fit what the user asked for. Every example passes `lumo widget-save`.

## Checklist: a repeated layer where each row is tappable

```json
{"v":2,"id":"today","title":"Today","size":"medium","bg":"#111827",
 "state":{"todos":[{"t":"Gym","done":false},{"t":"Read 20 pages","done":false},{"t":"Call mom","done":false},{"t":"Revise DSA","done":false}]},
 "layers":[
  {"type":"text","text":"TODAY","x":0.08,"y":0.07,"size":0.09,"weight":"semibold","tracking":0.15,"color":"#9CA3AF"},
  {"type":"text","text":"{{count(todos, v => v.done)}}/{{len(todos)}}","x":0.92,"y":0.07,"w":0.4,"size":0.09,"align":"right","color":"#9CA3AF"},
  {"type":"rect","repeat":"=todos","x":0.06,"y":"=0.22 + index * 0.19","w":0.88,"h":0.16,"r":0.04,
   "fill":"=item.done ? '#14532D' : '#1F2937'","tap":"todos[index].done = !todos[index].done"},
  {"type":"circle","repeat":"=todos","cx":0.14,"cy":"=0.30 + index * 0.19","r":0.035,
   "fill":"=item.done ? '#22C55E' : 'transparent'","stroke":"=item.done ? '#22C55E' : '#6B7280'","sw":0.012},
  {"type":"text","repeat":"=todos","text":"{{item.t}}","x":0.22,"y":"=0.255 + index * 0.19","w":0.68,"size":0.085,"maxLines":1,
   "color":"=item.done ? '#86EFAC' : '#F9FAFB'"}]}
```

## Crypto switcher: several sources, one fetch with a templated URL, tap to cycle

```json
{"v":2,"id":"coins","title":"Coins","size":"wide","bg":"#0B0F14",
 "state":{"coins":[{"id":"bitcoin","sym":"BTC"},{"id":"ethereum","sym":"ETH"},{"id":"solana","sym":"SOL"}],"i":0,"q":{}},
 "on":{"tap":["i = (i + 1) % len(coins)","fetch()"]},
 "fetch":[{"name":"px","every":10,
   "url":"https://api.coingecko.com/api/v3/simple/price?ids={{coins[i].id}}&vs_currencies=usd&include_24hr_change=true",
   "then":"q[coins[i].id] = {p: get(res, coins[i].id + '.usd', 0), c: get(res, coins[i].id + '.usd_24h_change', 0)}"}],
 "layers":[
  {"type":"text","text":"{{coins[i].sym}}","x":0.05,"y":0.12,"size":0.16,"weight":"semibold","color":"#F8FAFC"},
  {"type":"text","text":"${{commas(q[coins[i].id].p ?? 0, 2)}}","x":0.05,"y":0.38,"w":0.6,"size":0.26,"weight":"light","color":"#F8FAFC","maxLines":1},
  {"type":"text","text":"{{signed(q[coins[i].id].c ?? 0, 2)}}% 24h","x":0.05,"y":0.74,"size":0.11,
   "color":"=(q[coins[i].id].c ?? 0) >= 0 ? '#22C55E' : '#EF4444'"},
  {"type":"circle","repeat":"=len(coins)","cx":"=0.93 - (total - 1 - index) * 0.035","cy":0.16,"r":0.025,
   "fill":"=index == i ? '#F8FAFC' : '#334155'"}]}
```

## Pomodoro: a countdown from state, a tick to finish it, and an effect

```json
{"v":2,"id":"focus","title":"Focus","size":"medium","bgGradient":["#7C2D12","#EA580C"],"bgAngle":120,
 "state":{"end":0,"mins":25,"fin":false},
 "on":{"tap":"end = end > now.ms ? 0 : now.ms + mins * 60000",
       "tick":["fin = end > 0 && now.ms >= end","fin && vibrate()","fin && toast('focus done')","end = fin ? 0 : end"]},
 "tick":1,
 "layers":[
  {"type":"arc","cx":0.5,"cy":0.46,"r":0.33,"stroke":"#FFFFFF33","sw":0.05},
  {"type":"arc","cx":0.5,"cy":0.46,"r":0.33,"stroke":"#FFFFFF","sw":0.05,
   "sweep":"=end > now.ms ? 360 * (end - now.ms) / (mins * 60000) : 0"},
  {"type":"text","text":"{{end > now.ms ? dur(end - now.ms) : pad(mins, 2) + ':00'}}","x":0.5,"y":0.37,"size":0.17,"align":"center","weight":"semibold"},
  {"type":"text","text":"{{end > now.ms ? 'tap to stop' : 'tap to start'}}","x":0.5,"y":0.86,"size":0.075,"align":"center","color":"#FFFFFFB3"}]}
```

## Weather with an hourly sparkline: a no-key API, an area chart from a list

```json
{"v":2,"id":"weather","title":"Weather","size":"wide","bgGradient":["#0C4A6E","#0369A1"],"bgAngle":90,
 "state":{"lat":12.97,"lon":77.59,"place":"Bengaluru","t":null,"hours":[]},
 "fetch":[{"name":"wx","every":30,
   "url":"https://api.open-meteo.com/v1/forecast?latitude={{lat}}&longitude={{lon}}&current=temperature_2m&hourly=temperature_2m&forecast_hours=24",
   "then":["t = res.current.temperature_2m","hours = res.hourly.temperature_2m"]}],
 "layers":[
  {"type":"text","text":"{{place}}","x":0.05,"y":0.1,"size":0.11,"color":"#BAE6FD"},
  {"type":"text","text":"{{t == null ? '--' : round(t)}}°","x":0.05,"y":0.3,"size":0.38,"weight":"light"},
  {"type":"path","values":"=hours","x":0.42,"y":0.22,"w":0.53,"h":0.5,"stroke":"#FFFFFF","sw":0.025,"grad":["#FFFFFF55","#FFFFFF00"],"angle":90},
  {"type":"text","text":"next 24h · {{len(hours) ? round(min(hours)) + '° – ' + round(max(hours)) + '°' : 'loading'}}","x":0.95,"y":0.8,"w":0.55,"size":0.09,"align":"right","color":"#E0F2FE"}]}
```

## Analog clock: rotation, repeat with a number, and time

```json
{"v":2,"id":"analog","title":"Analog","size":"medium","bg":"#F5F5F4",
 "layers":[
  {"type":"line","repeat":12,"x1":0.5,"y1":0.1,"x2":0.5,"y2":"=index % 3 == 0 ? 0.17 : 0.14","stroke":"#44403C","sw":0.018,"rotate":"=index * 30","px":0.5,"py":0.5},
  {"type":"line","x1":0.5,"y1":0.5,"x2":0.5,"y2":0.29,"stroke":"#1C1917","sw":0.04,"rotate":"=(now.hour % 12) * 30 + now.minute / 2","px":0.5,"py":0.5},
  {"type":"line","x1":0.5,"y1":0.5,"x2":0.5,"y2":0.2,"stroke":"#1C1917","sw":0.025,"rotate":"=now.minute * 6","px":0.5,"py":0.5},
  {"type":"line","x1":0.5,"y1":0.56,"x2":0.5,"y2":0.17,"stroke":"accent","sw":0.01,"rotate":"=now.second * 6","px":0.5,"py":0.5},
  {"type":"circle","cx":0.5,"cy":0.5,"r":0.03,"fill":"accent"}]}
```

## Habit week: per-day state keyed by date, bars and a streak

```json
{"v":2,"id":"habit","title":"Meditate","size":"wide","bg":"#1E1B4B",
 "state":{"log":{}},
 "on":{"tap":"log[time('yyyy-MM-dd')] = !(log[time('yyyy-MM-dd')] ?? false)"},
 "layers":[
  {"type":"text","text":"MEDITATE","x":0.05,"y":0.1,"size":0.1,"weight":"semibold","tracking":0.12,"color":"#C7D2FE"},
  {"type":"text","text":"{{log[time('yyyy-MM-dd')] ? 'done today ✓' : 'tap when done'}}","x":0.05,"y":0.3,"size":0.13,"color":"#FFFFFF"},
  {"type":"rect","repeat":7,"x":"=0.42 + index * 0.08","y":0.55,"w":0.06,"h":0.25,"r":0.03,
   "fill":"=(log[time('yyyy-MM-dd', now.ms - (6 - index) * 86400000)] ?? false) ? '#A78BFA' : '#312E81'"},
  {"type":"text","repeat":7,"text":"{{slice(weekday(now.ms - (6 - item) * 86400000), 0, 1)}}","x":"=0.45 + index * 0.08","y":0.83,"w":0.08,"size":0.08,"align":"center","color":"#A5B4FC"}]}
```
