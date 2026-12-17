# FakePlayers

Makes an offline-mode Velocity network look active: fake players in tab, in the server-list count, in `/glist`, `/server` and `/list`, plus join/leave messages, chat, deaths, advancements and vote broadcasts.

Two plugins:

| Plugin | Goes on | Job |
|---|---|---|
| `FakePlayers-Velocity` | Velocity proxy | Runs the fakes: tab entries, counts, schedule, skins, commands |
| `FakePlayers-Bridge` | every Paper backend | Shows join/leave/chat/event/vote lines, sort teams, `/list`, placeholders |

## Requirements

- Velocity 3.3.0 or newer, Paper 1.21.11, Java 21
- Optional: TAB (+ TAB-Bridge), PlaceholderAPI, AuthMe, LuckPerms

## Build

```
./gradlew build
```

- `velocity/build/libs/FakePlayers-Velocity-3.0.4.jar`
- `paper/build/libs/FakePlayers-Bridge-3.0.4.jar`

## Install

1. Put the Velocity jar in the proxy's `plugins/`.
2. Put the bridge jar in `plugins/` of **every** Paper server (lobby, smp, vanilla, skyblock).
3. Make sure the server names in `config.json` (`servers`) match `velocity.toml`.
4. Restart the proxy and all backends once.
5. Edit the generated files, then `/fp reload`.

Files created on the proxy in `plugins/fakeplayers/`:

| File | Purpose |
|---|---|
| `config.json` | All settings (see below) |
| `names.txt` | Your own names: `Name;rank;skin;personality` (all but Name optional) |
| `generated.txt` | Auto-generated regulars, kept between restarts. Edit or delete lines freely |
| `chat.txt` | Ambient chat lines. `server\|line` limits a line to one server |
| `responses.txt` | Replies to real players: `keyword1,keyword2 = reply1 \| reply2`. `@join` = greeting. `%player%` = their name |
| `skins.json` | Skin cache from Mojang (automatic) |

The bridge config is `plugins/FakePlayersBridge/config.yml` on each backend.

**Upgrading:** just replace the jars. New settings are added to `config.json` / `config.yml` on start, your values are kept, and the old file is saved as `.bak`.

## Commands

Permission for all: `fakeplayers.admin`. Alias: `/fp`.

| Command | What it does |
|---|---|
| `/fp` or `/fp list` | Fakes and the server each is on |
| `/fp count` | Fake count, current target, real count, paused state |
| `/fp add <name>` | Add a fake now (real Mojang skin if the name exists) |
| `/fp remove <name>` | Remove a fake |
| `/fp say <name> <message>` | Make a fake chat on its server |
| `/fp info <name>` | Server, rank, suffix, flag, personality, ping and saved overrides of one fake |
| `/fp edit <name> <rank\|skin\|flag\|suffix\|personality\|server\|reset> [value]` | Edit one fake. Applies live and is saved in `overrides.json`, so it also applies every time that name joins. No value clears the override |
| `/fp discord` | Force a Discord channel update now |
| `/fp restart <server>` | Simulate a restart: its fakes leave in a wave and rejoin later |
| `/fp maintenance <server> <on\|off>` | No fakes on that server while on |
| `/fp pause` / `/fp resume` | Stop or restart joins, leaves, moves, chat, events, votes |
| `/fp reload` | Re-read all files. Timers and the `/glist` and `/server` overrides need a proxy restart |
| `/fp tabhook` | Re-register the TAB placeholders (use after `/tab reload` if they show as plain text) |

Player commands that now include fakes:

| Command | Where | Notes |
|---|---|---|
| `/glist`, `/glist all`, `/glist <server>` | Velocity | Replaces Velocity's own. Needs `velocity.command.glist` as before |
| `/server` | Velocity | Hover counts include fakes. Needs `velocity.command.server` |
| `/list` | Paper | Counts fakes on that server. `/list uuids` stays vanilla |

PlaceholderAPI (on Paper): `%fakeplayers_online%`, `%fakeplayers_fake_server%`, `%fakeplayers_fake_total%`.

## config.json (Velocity)

| Key | Meaning |
|---|---|
| `min`, `max` | Fake count range |
| `timezone`, `curve` | 24 values (0 = min, 1 = max) for the hour of day in that timezone |
| `reducePerRealPlayer` | Each real player lowers the fake target by this much |
| `stayMinutes` | How long a fake stays online `[min, max]` |
| `tickSeconds` | How often the join/leave logic runs |
| `latency` | Tab ping range, drifts over time |
| `updatePingCount`, `sampleSize` | Add fakes to the server-list count and hover names |
| `servers` | Server name to weight. Where fakes appear |
| `moveEverySeconds`, `movePercent` | Fakes switching servers |
| `ranks` | `name`, `prefix` (& codes), `sortKey`, `weight` |
| `personalities` | Chat style: case, punctuation, typos, filler words, talkativeness |
| `skinFallbackPool` | Real account names used when a fake's own name has no skin. Add more for variety |
| `names` | `generate`, `poolSize` for the name generator |
| `chat` | Ambient chat, reactions to real players, greetings, typo rate |
| `events` | Fake deaths and advancements: servers, frequency, vanilla translation keys |
| `votes` | Fake votes: frequency, servers (`"*"` = all), `sites`, `rewards` |
| `commands` | `glist` / `server` overrides on or off |
| `authServers` | Limbo/auth servers where fakes are hidden |
| `debug` | `[debug]` console lines |

## Bridge config.yml (each Paper server)

| Key | Meaning |
|---|---|
| `join-leave-messages`, `chat-messages`, `event-messages` | Turn each fake message type on or off |
| `chat-format` | Match your chat plugin. `%prefix% %name% %msg%`, & codes |
| `authme-support` | Hide fakes from players who haven't logged in |
| `tab-sort-teams` | Sort fakes by group in tab |
| `list-command` | Include fakes in `/list` |
| `vote-formats` | Fake vote message, `%player% %site% %reward%`. Match your voting plugin's broadcast |
| `vote-console-commands` | Optional commands run on each fake vote. Never give real rewards to fake names |
| `debug` | `[debug]` console lines |

## TAB setup (Layout off, so fakes mix with real players)

Tab lists are per server: a player sees only the fakes that are on the server they are connected to, like real players. Fakes move between servers now and then. The counts (`%online_<server>%`, `/glist`, `/server`) use the same per-server numbers, so they always match the tab list.

TAB's `layout` takes over the whole tab list and hides entries from other plugins, so keep it **off**: `layout.enabled: false` in TAB's `config.yml` on Velocity. The plugin adds the fakes to the normal tab list, next to real players.

Make the fakes look like your real players, in `config.json` -> `tab`:

| Key | Meaning |
|---|---|
| `nameFormat` | `{ping}&r{flag} &f{name}{suffix}` matches a TAB format of `%ping%&r%flag% ` + `&f%player%` + suffix. `{ping}` is the coloured `45ms ` text, updated as the fake's ping drifts |
| `flags` | Exactly what your flag placeholder returns for different countries. Repeat an entry to make it more common. Empty = no flag |
| `ranks[].suffix` | What the real group shows after the name (the default group shows a single space) |
| `sortTeams` | Leave `false` if TAB `scoreboard-teams` is off. Fakes then sort by name together with real players |

To get the flag strings: `/tab parse <player> %slabcountryflags_flag%` for players from a few different countries.

Server counts in TAB (scoreboard, footer) are registered by the proxy plugin directly in TAB's API (`tab.apiPlaceholders`, on by default; TAB 6.x needs String values). They take priority over any backend PlaceholderAPI expansion with the same name, e.g. an existing `slabfakeplayers` one.

With `tab.overrideOnline` (default on) the plugin also takes over TAB's own `%online_<server>%` and `%online%`, so your TAB config can keep the standard placeholders. `/fp tabhook` shows how many it took over. Our own names (prefixes in `tab.prefixes`, default `fakeplayers` and `slabfakeplayers`) are registered too:

| Placeholder | Value |
|---|---|
| `%fakeplayers_activity_<server>%` | Real + fake players on that server |
| `%fakeplayers_activity_total%` | Real + fake players on the whole network |

`%fakeplayers_name_N%` / `_rawname_N%` list the fakes of the viewer's server (only useful with TAB Layout). The proxy ping (server list) is set last, so MiniMOTD cannot overwrite the fake count. 

## TAB sorting (LuckPerms groups)

Only if TAB `scoreboard-teams` sorting is ON: set `tab.sortTeams` to `true` in `config.json` and fix each rank's `sortKey`. Leave it off otherwise.


The client sorts the tab list by scoreboard-team name. The bridge puts every fake in a team named `<sortKey><name>` (max 16 chars), like TAB does for real players.

1. For each rank in `config.json`, set `sortKey` to the start of the team name TAB gives a real player in that group (try `/tab debug <player>`).
2. `/fp reload`. Teams update within about 5 seconds.

Wrong position in tab means a wrong `sortKey`.

## Auth

- **Limbo/auth server (LimboAuth etc.):** list the server names in `authServers`.
- **AuthMe on the backends:** the bridge detects it and tells the proxy who is logged in.

Unauthenticated players see no fakes in tab and no fake messages. Fakes never join the auth servers.

## Troubleshooting

- **Fakes missing in tab:** look for `[debug] tab: added ...` in the proxy console. If it's there, TAB may be removing them; the plugin re-adds every 2 seconds.
- **Wrong tab order:** fix `sortKey`.
- **No join/leave/chat lines:** the bridge must be on that server and someone must be online there. Look for `skip ... nobody online` in the proxy log.
- **Default skins:** the name has no Mojang account. Add real account names to `skinFallbackPool`.
- **Skins slow at first start:** Mojang is rate limited. Skins are cached after the first lookup.
- **Fakes in `/list` but not another plugin's list:** other plugins only read real players.
- Turn `debug` off in both configs once everything works.

## Edit fakes one by one

`/fp edit Kai2004 rank vip`, `/fp edit Kai2004 skin Notch`, `/fp edit Kai2004 flag <glyph>`, `/fp edit Kai2004 server smp`, `/fp edit Kai2004 personality hype`. Overrides live in `plugins/fakeplayers/overrides.json` (edit the file and `/fp reload` if you prefer).

## NPCs (Mannequins in the world)

Needs Paper 1.21.9+ (Mannequin entity). On the Paper server, stand where you want the NPC:

| Command (permission `fakeplayers.npc`) | What it does |
|---|---|
| `/fpnpc create <fake>` | NPC for that fake at your position |
| `/fpnpc move <fake>` / `look <fake>` / `tp <fake>` | Move it to you, copy your view direction, or teleport to it |
| `/fpnpc pose <fake> <pose>` | STANDING, SNEAKING, SLEEPING, SWIMMING ... |
| `/fpnpc skin <fake> <account>` / `name <fake> <text>` | Skin account and name tag (`&` and `&#RRGGBB`) |
| `/fpnpc equip <fake>` | Copy your armour and hand items onto it |
| `/fpnpc always <fake> <on\|off>` | Show it always instead of only while that fake is online here |
| `/fpnpc list` / `remove <fake>` / `reload` | List, delete, reload `npcs.yml` |

An NPC is shown while its fake is online on that server and disappears when the fake leaves. The Mannequin API is used through reflection: if it is not there, the console says so and everything else keeps working.

## Join and leave lines

Bridge `config.yml`: `custom-join-message` and `custom-quit-message` (`&` colours, `&#RRGGBB` hex, `{PLAYER}`). Empty string = vanilla wording. Defaults: `&#00FF7A+ &f{PLAYER}` and `&#FF4D6D- &f{PLAYER}`.

## Discord voice-channel stats

Proxy `config.json` -> `discord`: set `enabled`, `botToken` (a bot with Manage Channels on those channels) and each channel's `channelId`. Each channel has `server` (a Velocity server name, or `*` for the whole network), a `format` (`{online}` and `{max}`) and `max`. Names update about every 5 minutes (Discord allows about 2 renames per 10 minutes per channel). Turn off any other bot or plugin that renames the same channels, or they will fight. Keep `config.json` private, it holds the token.

## Server selector GUIs

The bridge also answers `%bungee_<server>%` and `%bungee_total%` (real + fake players), which most server-selector GUIs use (`takeover-bungee-expansion`, on by default). If PlaceholderAPI's own bungee expansion is installed, delete `plugins/PlaceholderAPI/expansions/Expansion-bungee.jar` and restart. Other placeholders: `%fakeplayers_activity_<server>%` and `%fakeplayers_activity_total%`.

## Private messages and teleport requests

`/msg /tell /w /r` and `/tpa /tpahere /call` (and the `e` Essentials forms) aimed at a fake on the sender's server are answered by the proxy instead of "player not found". The sender gets the usual confirmation (`msg.outgoing`, EssentialsX style by default, empty = vanilla "You whisper to"), and the fake replies after a few seconds (`msg.replyPercent`, uses `responses.txt` keywords, then `msg.replies`, in the fake's chat style). `/r` answers the last fake they messaged. For `/tpa` the sender gets "Request sent" and later a timeout line (or a denial with `msg.tpaDenyPercent`). Check the wording against your own Essentials messages and change the `msg` section if it differs.

## Reactions

Fakes answer when someone says their name (`chat.mentionReplyPercent`, lines `@mention` in `responses.txt`), and sometimes react when a real player dies or gets an advancement (`chat.reactToEvents`, lines `@death` and `@adv`). The bridge reports those events (`report-deaths-and-advancements`).

## Regulars, restarts, maintenance

- `regulars`: a share of the names (`percent`) follow a fixed daily window of 1-4 hours (shifting up to 30 minutes per day, weighted by your activity curve) so the same names are online at the same times. Other names stay random.
- `restarts`: every 10 seconds the proxy pings each backend. When one stops answering, its fakes leave in a wave; when it answers again they rejoin on it in a wave. `/fp restart <server>` simulates this, `/fp maintenance <server> on` keeps fakes off a server.

## In-game menu

`/fpmenu` (permission `fakeplayers.menu`, on a Paper server) lists the fakes. Click one to cycle its rank, personality and server, set flag, skin or suffix by typing in chat, make it say something, create an NPC for it, reset it or remove it. Edits go to the proxy and are saved like `/fp edit`. Turn it off with `menu: false` in the proxy `config.json`.

## Fake votes (VotingPlugin)

Votes use your VotingPlugin text: `vote-formats` in the bridge config is the `VoteBroadcast.Format.BroadcastMsg` line, and `votes.sites` are your six site names. A fake votes on the server it is on (`votes.servers`: the servers where VotingPlugin processes votes, i.e. not the ones in its `BlockedServers`), on 1-6 sites in a row with a few seconds between them, and not again for `cooldownHours` (your 12h `VoteDelay`). It only shows the broadcast; it never gives rewards.

## DiscordSRV

With DiscordSRV on a backend, fake chat, joins and leaves are also posted to that server's main Discord chat channel (formats `discordsrv-*` in the bridge config; edit them to match your DiscordSRV messages). `discordsrv-fake-messages: false` turns it off.

## NPC movement

Each NPC turns towards the nearest player within 7 blocks (`/fpnpc watch <fake> off` to stop) and can wander around its spot: `/fpnpc walk <fake> <radius>` (0 = stand still).

## Conversations, AFK and join history

Proxy `config.json`:

- `chat.conversationPercent`, `conversationMaxTurns`, `conversationDelaySeconds`: fakes answer each other's ambient lines. Uses `responses.txt` keywords, then `@question` / `@convo` lines.
- `afk`: how often and how long fakes go AFK. The text is `afk-message` / `back-message` in the bridge `config.yml`.
- `history`: `history.json` remembers who joined. After `startNames` names, at most `newPerDay` new ones appear per day. `/fp info <n>` shows it.

## Code layout (proxy)

`FakePlayers` (startup, ping) · `Population` · `Chat` · `Commands` · `TabList` · `TabPlaceholders` · `Messaging` (bridge) · `Editor` (`/fp edit`) · `Storage` (files) · `Discord` · `JoinHistory`

## Status, welcomes and per-server replies

- `/fp status` shows fakes and real players per server, AFK count, bridge replies and the TAB hook.
- First-time players are welcomed (`chat.welcomeNew`, `welcomeMaxFakes`, `@welcome` lines). The bridge must be on the server they join first.
- `responses.txt`: prefix a key with a server name, e.g. `smp:hi=hey|yo` or `skyblock:@welcome=welcome %player%`.
- Config problems are logged on start and listed by `/fp reload`.

## AI chat and NPC movement

- `ai` in `config.json`: set `enabled` and `apiKey` (free key from console.groq.com). Scripted replies are used when it is off, over its limits or failing. Player chat is sent to the provider, so tell your players. Asked if it is a bot, a fake says yes.
- NPCs wander `npc-default-walk-radius` blocks (bridge `config.yml`). `/fpnpc walk <name> 0` keeps one still.

## NPC activities, routes and meetings

- `/fpnpc activity <name> mine|farm|fish|none`: animation only, no blocks are broken and no items are made. Fishing shows splashes, not a real bobber.
- `/fpnpc route <name> add|clear`: stand at each point facing the way the NPC should face there. It walks them in a loop, in straight lines. With an activity set, it works at each point.
- `npc-social` (bridge `config.yml`): nearby idle NPCs stop and interact.

## Admin extras

- `/fp clear` removes all fakes, `/fp afk <name>` toggles AFK.
- `/fpnpc info <name>`, `freeze <name> on|off`, `route <name> undo|show`.

## /fpmenu

One menu for fakes, this server's NPCs and network controls (needs `menu: true`). Network controls need `fakeplayers.admin` on the backend and change the whole network; toggles and min/max are saved to `config.json`.

## AI providers and NPC director

- `ai.providers` in `config.json`: add an `apiKey` to any entry and set `ai.enabled`. They are tried top to bottom; on an error or limit the next one is used, then scripted lines.
- `type`: `openai` (Groq, Gemini, OpenRouter, Ollama, most others), `responses` (OpenAI / Codex models) or `anthropic`.
- AI writes replies, some ambient lines, greetings, welcomes and reactions, and (`director`) picks what idle NPCs do. Movement itself is code. NPCs with a set activity, route or freeze are left alone.
- `/fp ai` shows usage and errors, `/fp ai test` sends one request.

## Ranks and tab order

- Preset ranks (owner to vip) are added to `ranks` once, with `weight: 0`. Raise a weight to give fakes that rank. Lower `sortKey` = higher in tab.
- `tab.listOrder` sorts fakes and real players together. A real player's rank comes from `group.<rank name>` (LuckPerms on Velocity), the rank's `permission`, or `tab.playerRanks`.

## Identities, friends, hello and bye

- A name keeps its rank, flag and personality between visits (`history.keepIdentity`). After changing rank weights, run `/fp reroll all`.
- `history.friendPercent`: a fake's friend often joins the same server shortly after.
- `chat.helloPercent` / `byePercent`: fakes greet on join and say bye before leaving (`@hello` / `@bye` in `responses.txt`).
