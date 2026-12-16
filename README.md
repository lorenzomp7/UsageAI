# UsageAI

🇮🇹 [Leggi in italiano](README.it.md)

Alerts you when you cross the usage thresholds of your AI subscriptions, so you don't reach the reset out of breath.

> **Note on the language of the apps:** the Android and Windows apps currently have an Italian interface. In this README, on-screen labels are translated into English and the original Italian label is given in parentheses where you need to find it (for example, "Silence until reset" (*«Silenzia fino al reset»*)).

Supported services:

| Service | What it reads | Access on Android | Access on Windows |
|---|---|---|---|
| **Claude** | 5-hour session, week, per-model weeks (Fable too), extra spend for the month, available limit resets | In-app login, email link or `sessionKey` | `sessionKey`; optionally also the Claude Code status line |
| **ChatGPT / Codex** | Codex 5-hour session and week, additional limits, workspace spend, credits, available resets | **Code** (sign in from the browser), in-app login or cookie | Automatic if you use the Codex CLI (through `codex app-server`); otherwise cookie |
| **Gemini** | 5-hour session and week of the Google AI plan | Cookie (Google blocks logins in apps); if the internal query changes, it reads the usage page | Cookie |
| **Gemini CLI** (Windows only) | Per-model quotas of the CLI (Pro, Flash, Flash Lite) | – | Tick "Use the Gemini CLI login on this PC" (off by default) |
| **Antigravity** (Windows only) | 5-hour session and week for Gemini and for Claude/GPT, from the open Antigravity app | – | Tick "Read quotas from the Antigravity app open on this PC" (off by default) |
| **Cursor** | Included usage for the month, API and Auto pools, extra spend | In-app login or `WorkosCursorSessionToken` | `WorkosCursorSessionToken` |
| **GitHub Copilot** | AI credits for the month (or premium requests), additional usage beyond what is included (with an alert when you exceed it) | **Sign in with GitHub** (code, see below) or GitHub token | **Sign in with GitHub** (code, see below) or GitHub token |
| **OpenCode** (OpenCode Go too) | OpenCode Go 5-hour session, week and month, Zen balance | OpenCode Go API key, in-app login or cookie | API key or cookie |
| **Amp** | Amp Free, Agent plan, personal and workspace credits | Access token | Automatic with the Amp CLI (`amp usage`); otherwise token |
| **Windsurf** | Daily and weekly quota, plan | In-app login or session (JSON) | Session (JSON) |
| **Perplexity** | Plan credits, purchased and bonus credits, expiring credits, searches for the month (if Perplexity reports them) | In-app login (email) or cookie | Cookie / session-token |
| **Grok** (SuperGrok) | Credits for the period (week or month), usage per product (Grok app and Grok Build), purchased balance, available limit resets | **Code** (sign in from the browser) or Grok CLI token | Automatic if you use the Grok CLI; otherwise token |
| **Mistral** | Included API budget and Vibe for the month | In-app login (email) or cookie | admin.mistral.ai cookie |
| **OpenRouter** | Spending limit of the key, prepaid credit | API key | API key |
| **Kimi Code** | Week, short windows (e.g. 5 hours), extra spend for the month and extra credit | Kimi Code API key | Automatic if you use the Kimi Code CLI; otherwise API key |
| **z.ai** (GLM Coding Plan) | 5-hour session, week and MCP tools of the Coding Plan | API key ("cn:" in front for bigmodel.cn) | API key |
| **DeepSeek** | Prepaid balance (topped up and granted) | API key | API key |
| **Moonshot (API)** | Prepaid balance of the API platform (cash, vouchers, debt) | API key ("cn:" in front for moonshot.cn) | API key |
| **xAI (API)** | Prepaid balance of the xAI API platform (not Grok) | Team ID and management key | Team ID and management key |
| **DeepInfra** | Prepaid balance, amount due, suspension | API key | API key |
| **fal** | Credit balance | API key (with billing read access) | API key (with billing read access) |

The regular ChatGPT chat has no usage counter: for OpenAI, only the Codex limits are read.

There are two apps that do the same thing:

| | Android (`android/`) | Windows (`windows/`) |
|---|---|---|
| Where you see it | Notifications + Home widgets (the most critical window of each service, the most critical one on top) | Tray icon with the % of the most critical window; menu with all services |
| How often it checks | 15 minutes (the minimum Android allows) | 1 to 60 minutes (5 by default), or adaptive (2-30) |
| Where credentials are kept | Encrypted with the Android Keystore (they do not carry over to a new phone: re-enter them there) | Windows Credential Manager |
| Multiple accounts | Up to 3 per service ("Add account" button) | Up to 3 per service ("Accounts" tab) |
| Cost | Free | Free |
| History | 30 days with the chart of the period ("History" button of each service) | 30 days with the chart ("History…" menu) |
| Widgets and tile | 2×2 ring widget (one service, one account or the most critical), multi-service widget, "forecast" widget, list of all services, Quick Settings tile | – |
| Status bar and automations | Ongoing notification with bar (Live Update on Android 16), % next to the clock for 1-3 services, Tasker and Automate | – |
| Watch | "UsageAI" tile and complication for Wear OS with the most critical services (data from the phone) | – |

## Alerts

They apply to all services. **Every option can be switched on and off on its own** (Windows: Settings → Alerts and one tab per service; Android: main screen):

| Switch | Default | What it turns off |
|---|---|---|
| Notifications on | on | All notifications (data keeps updating). On Windows also from the icon menu |
| Automatic check (Android only) | on | The background check every 15 minutes; "Refresh now" remains |
| Pinned notification (Android only) | off | The ongoing notification with the bar when a session exceeds the threshold (80% by default) |
| Percentages in the status bar (Android only) | off | The small icons with the % next to the clock, for 1-3 services |
| Tasker and Automate (Android only) | off | The values sent to Tasker and Automate at every check and the "service above X%" condition |
| Protect credentials (Android only) | off | Fingerprint or PIN before "Paste", "Clear", "Sign in" and "Code" |
| Wear OS watch (Android only) | off | Sending the 3 most critical services to the watch at every check |
| Short-session thresholds | on | Alerts on 5-hour sessions |
| Long-period thresholds | on | Alerts on week and month |
| Pace | on | The "you're going too fast" alert |
| Forecast | on | The "at the current pace you'll run out before the reset" alert (long periods) |
| Days of use per week | all (7) | Pace, forecast and quota count only Mon-Sat, Mon-Fri or Mon-Thu |
| Daily quota | on | The alert on 14.29% per day (20% with Mon-Fri) |
| Expired access | on | The alert when a credential expires |
| Expiring credits | off | The alert 3 days before Perplexity credits expire or before the first Codex or Grok limit reset expires |
| Low prepaid balance | below 5 | The "Balance" row of prepaid services turns orange (with "⚠" on Windows) below this amount, in the balance's currency |
| Reset alert | off | The "available again" alert when an almost exhausted window resets |
| Service status | on | The yellow or red dot next to Claude, ChatGPT/Codex, Cursor, Copilot and Gemini |
| Major outages | off | The notification when a major outage starts (during quiet hours it waits for the end, and arrives only if it is still ongoing) |
| Unused quota | off | The "still 65% left to use" alert when a window is about to reset with a lot of free quota |
| Weekly reserve | none | A share of the long periods (10, 20 or 30%) kept for emergencies: alert 5 points before and when you enter it |
| Plenty of room in the session | off | The "plenty of room" alert halfway through a short session used less than 15% |
| Monday summary | on | On Monday from 8 (or at the end of quiet hours, if they cover it) a notification with the past week: peak, end and days above quota |
| Quiet hours | off | At night (23-7 by default) non-critical notifications wait for the end and arrive in a single summary |
| Check <service> | on if configured | A single service; the credential stays saved |
| Start with Windows (Windows only) | off | Automatic startup |
| Tray icon (Windows only) | number | The number is the % of the **most critical window** (first the exhausted one, then the one that runs out before the reset, then the highest), the color comes from the **most consumed** window (orange from 60%, red from 85%). The two small bars show the session above and the long period (week or month) below, with their own scale: green below 50%, orange from 50%, red from 80% |
| Estimated cost (Windows only) | on | The estimate in € from the local Claude Code and Codex logs and the row in the menu |
| Adaptive check (Windows only) | off | The interval that changes by itself between 2 and 30 minutes depending on usage (see below) |
| Local server (Windows only) | off | The values as JSON at `http://127.0.0.1:8787/usage`, only for programs on this PC |
| Always-on-top panel (Windows only) | off | The small panel with the 3 most critical windows, above other windows (turned on from the icon menu) |

How they work:

- **Short thresholds** (sessions up to 12 hours, e.g. the 5-hour ones): default 80%.
- **Long thresholds** (week or month): default 50, 75, 90%.
- Each threshold alerts you only once per window and re-arms at the reset.
- **Pace**: alerts you if a long period is going faster than the elapsed time. Example: at 3 days out of 7 the constant pace is 43%; if you are at 55% with a margin of 10, the alert fires. It also applies to Cursor and Copilot months. It does not fire below 20%, to avoid false alarms at the start of a period.
- **Forecast**: for every window with a reset, the app projects the current pace (% used / time elapsed) up to the reset: "At the current pace you'll reach the Fri 09:00 reset at about 78%: no problem" (above 90%: "at the limit") or "At the current pace you'll run out Thu around 16:00, before the Fri 09:00 reset". If the reset or the end is 6 days away or more, the date is shown too (e.g. "Thu 03/12"). In the first 10% of the period (for sessions, the first 15 minutes) there is no forecast. For Claude, if the response contains its own forecast (the "pace" field), that one is used ("Claude's forecast: …") and the app's calculation stays as a fallback; if the exhaustion time given by Claude is already past, the app's calculation applies. The alert applies to long periods (not to short sessions), arrives once per period, only if at the reset you would arrive above 100% plus the pace margin (with margin 10: above 110%), and never below 20%. Forecast and pace do not add up: when the forecast alert arrives, the pace counts as already notified until you get back on track (then it re-arms); if instead the pace already alerted when the forecast could already be calculated, the forecast waits until you get back on track (a pace alert in the first 10% of the period does not block it). The pace margin also applies to the forecast. In the widget, a window that is exhausted or that runs out before the reset always shows the forecast ("Exhausted until Fri 17:00", "You'll run out Thu 16:00, before the reset"). Widgets and the Windows icon put the most critical window first: first the exhausted one, then the one that runs out before the reset (the nearest), then the highest %. If you start strong and then slow down, the recent pace counts: 25% in the first 12 hours and 30% a day later give "At the pace of the last 24 h you'll reach the reset … at about 58%: no problem" and no alert, whereas the average pace would say 140%.
- **Recent pace**: with enough data the forecast uses the pace of the last 24 hours (for sessions the last 30 minutes) and says so: "At the pace of the last 24 h you'll run out Sat around 18:50, before the Mon 00:00 reset", "At the pace of the last 30 min…". This way an acceleration after quiet days shows up immediately. At least 20 hours of data are needed (20 minutes for sessions); if they are missing, for example after a reset, the average pace of the period remains ("At the current pace…"). If the PC or phone stayed off (at night, over the weekend), the pace starts from the last reading before the gap, so it also covers the hours without use, and the sentence states the real time: "At the pace of the last 3 days…". With days of use, only the increases on days of use count and at least 20 hours of use are needed: Sunday's usage with Mon-Fri does not trigger alerts on Monday, and on Monday, until the hours of use after the weekend are enough, the average pace applies. The recent pace applies only to windows whose duration is known: for Perplexity or Grok credits without a period start there is no forecast, as before.
- **Forecast range**: for long periods, with at least 14 days of history (mod. 21), below the forecast there is "Likely range at reset: between 70% and 95%". Every past day with data (last 30) is a scenario: from the current moment to the reset, the increases you had that day in the same hours are added up hour by hour (with days of use only those count); a day counts if the measurements cover at least 12 hours of it, the increase across a gap of more than 2 hours (PC or phone off) is spread over the hours of the gap, and after a faulty drop (60 → 0 → 60) only the amount exceeding the maximum already reached counts; the two numbers are the 10th and 90th percentile. It is computed at every check, not when you open the screen; in the Windows menu it sits below the forecast.
- **Reserve and deficit**: below every long period, the "Pace" row says how far ahead or behind you are compared with the constant pace and how much you can use in the remaining days: halfway through the week at 70% "Pace: in deficit of 20% (ideal 50%) · you can use 8.6% per day until the reset"; at 30% "in reserve of 20%"; near 50% "on track". On the last day: "you can use 40.0% until the reset". It is only text: the today's-quota alert stays on the fixed quota (14.29% per day, with Mon-Fri 20%).
- **Days of use**: if you don't use AI on weekends, choose Mon-Fri (or Mon-Sat or Mon-Thu). Pace, forecast, daily quota and the budget of long periods count only those days, with boundaries at local midnight (also with daylight saving time). Example: a week that resets on Monday at 09:00, Thursday evening at 20:00 at 70% → with Mon-Fri you are "on track (ideal 69%)", with 7 days you would be "in deficit of 21%". With Mon-Fri the daily quota is 100% / 5 = 20%; for a month, the days of use of its calendar count (December 2026 Mon-Fri: 100% / 23 = 4.35%). Short sessions always count real time.
- **Pace marker on the bars**: on the bars of the 3×3 widget and of the app, a dashed vertical marker shows where you would be using the limit uniformly; the part of the bar beyond the marker is darker (you are consuming faster than average). Example: week at 50% after 2 days out of 7 → marker at 29%. The screen reader says "constant pace 29%, in deficit of 21%".
- **Daily quota**: a long period divided by its days (with days of use, only those) gives how much you can use per day: week = 100% / 7 = 14.29% (Mon-Fri: 100% / 5 = 20%), 30-day month = 3.33%. If in a calendar day (from midnight) you exceed the quota, you get an alert, once a day. The app and the menu also show "today +X% on 14.3% per day". Today's count starts from the last value seen yesterday; after a reset it starts again from zero.
- If a service does not respond, the others are still checked. If access to a service expires, you receive a single notification.
- **Stale data**: if a service has been in error for more than two checks (on Android 30 minutes; on Windows twice the interval, at least 10 minutes), its rows still show the last data read and say how long it has been stale: "data from 45 min ago", "data from 2 h ago", beyond two days "data from 28/11 14:05". In the app it is a gray row below the window, in the 3×3 widget it sits before the subtitle, in the Windows menu at the end of the row ("Week: 63% · reset … (data from 2 h ago)"). When the service responds again it disappears.
- **Upcoming resets**: the resets of the next 7 days of all services, in time order and grouped by day ("Today", "Tomorrow", "Wed 03/12"), with rows like "15:00 · Claude · 5-hour session (82%)" (at most 20). On Android it is a section below the services, on Windows the "Upcoming resets" submenu (empty: "No resets in the next 7 days"). Informational-only rows are not included.
- **Expiring credits** (off by default): when Perplexity credits expire within 3 days (72 hours) you receive "Perplexity: expiring credits" with "$4.20 expire on 05/12 (in 2 d 5 h). Use them before they expire.", only once per expiry even if you restart the app. The "Expiring credits" row remains visible anyway in the app and in the menu.
- **Low prepaid balance** (DeepSeek): the "Balance: $4.20" row turns orange on Android and gets "⚠" in front in the Windows menu when the balance drops below the threshold (default 5, in the balance's currency: dollars or yuan). It is only a color: no notification.
- **Copilot beyond what is included**: when the AI credits used exceed those included in the plan, "Copilot: beyond included credits" arrives once (per account, again the following month). No switch: "Notifications on" is enough; during quiet hours it waits for the end. Changing the Copilot credential (pasting a token, even the same one, or redoing "Sign in with GitHub") or turning Copilot off and on counts as a new account: if it is already beyond the included amount, the alert arrives one more time, just once. The app cannot tell which account a token belongs to, and one extra alert is better than a missed one.
- **Reset alert** (off by default): when a window that was at least at 80% resets (drop of at least 30 points) you receive "Claude · 5-hour session: available again", once per reset even if you restart the app. A drop that arrives more than 5 minutes before the reset time does not count (account change, faulty response), nor does a reset more than 12 hours earlier (PC off, service disabled for a long time); when you change a service's credential the app forgets only its last consumption (with the same account, alerts already given do not come back). If the service zeroes the usage before updating the reset time, the alert arrives anyway; if instead it zeroes it long before the announced time (more than 5 minutes), the reset alert does not arrive. A drop of at least 30 points before the initial reset time is ignored (faulty response, for example 0% for a moment); if it lasts more than 60 minutes, with readings no more than 30 minutes apart, it is real (plan change mid-period) and the window starts again as new: thresholds above the current value, pace, forecast and unused quota alert again. In the last hour before the reset, instead, the drop is never accepted, so the reset alert remains.
  - **Android:** a system alarm starts a check about 1 minute after the reset time, so the alert arrives within a few minutes instead of up to 15 minutes later. The one-minute wait also applies with the "Alarms and reminders" permission (button below the switch): the permission only makes the alarm punctual, without it the alarm can be a few minutes late. With the phone in Doze (screen off and still for a long time) Android may postpone the check or the network, so the alert may be late. The alarm is rescheduled after a phone reboot.
  - **Windows:** the next check starts about 1 minute after the reset instead of waiting for the interval, but never earlier than 30 seconds after the previous check.
  - Only windows with a known reset time count: for those without (e.g. some periods with no renewal date) there is neither the reset alert nor the early check.
- **Unused quota** (off by default): if a week or month resets within 12 hours and more than 40% is left, or a 5-hour session resets within 60 minutes and more than 50% is left, you receive "Claude · Week: still 65% left to use" with the reset time. The four thresholds can be changed in the settings. It arrives only once per window and does not arrive if in that window you already received "you'll run out before the reset", nor if, at the current pace, the window runs out before the reset (forecast of the app or of the service). On Android it uses a separate channel, "Unused quota", without sound.
- **Weekly reserve** (none by default): choose 10, 20 or 30% and it applies to all long periods (week and month) of all services. With 20% you receive "Claude · Week: 5% before the reserve" when you reach 75% and "Claude · Week: you're in the reserve" at 80%, once per period (if you jump from 70 to 85% you receive only the second). Changing the reserve mid-period re-arms the alerts; a real drop below the two thresholds re-arms them too (a suspicious drop still in progress does not). In the app the bar has the reserved part hatched and below it there is "Reserve 20%: free until 80% (now 63%)"; the Windows menu has the same row.
- **Plenty of room in the session** (off by default): halfway through a short session (e.g. after 2 and a half hours out of 5) used less than 15% you receive "Claude · 5-hour session: plenty of room" with "Only 10% used and 2 h 10 min left until the reset.", once per session (also for Gemini and Kimi, which give a slightly different reset at every check). It never arrives during quiet hours or during a suspicious drop (the 0% of a faulty response) and it is not queued. On Android it uses the "Summaries and suggestions" channel, without sound.
- **Monday summary** (on by default): on Monday from 8 "UsageAI: your week" arrives with one part for every long period that has measurements in the history of the past week (Monday to Monday), for example "Claude · Week: peak 92%, end 85%, 2 days above quota" (quota with days of use; after a faulty drop only the amount exceeding the maximum already reached counts). Once a week; without data it does not arrive. If quiet hours cover 8, it arrives at the first check after the end. On Android it uses the "Summaries and suggestions" channel, without sound.
- **Quiet hours** (off by default, 23-7 local time): during the chosen hours alerts do not arrive immediately but stay queued, even if you restart the app; at the end a single summary arrives ("UsageAI: 3 alerts during quiet hours") with the titles. Only expired access and exhaustion expected within 1 hour go through immediately. The summary arrives at the first check after the end: on Android within 15 minutes (more if the phone is in Doze), on Windows within the chosen interval. Alerts queued for more than 24 hours are discarded, as are those of a window that has meanwhile reset or that you have silenced, and expiring credits already expired; with notifications off nothing is queued. On Windows the balloon has a length limit: a long summary is cut with "…".
- **Buttons and groups (Android only):** every alert has a "Refresh" button, which starts a check right away ("Refreshing"), and, if the window has a reset time, "Silence until reset", which removes that window's notifications and hides its alerts until the next reset. Alerts of the same service are grouped with a summary notification. On Windows notifications have no buttons (a pystray limit).
- **Service status** (on by default): at every check the app reads the public status pages of the configured and enabled services, in parallel and **without credentials or cookies**: `status.claude.com`, `status.openai.com`, `status.cursor.com` and `www.githubstatus.com` (the `api/v2/status.json` file of Statuspage.io), and for Gemini the Google Workspace incident feed (`www.google.com/appsstatus/dashboard/incidents.json`, read at most every 30 minutes because it weighs about 280 KB; the most serious active incident concerning Gemini counts). With a minor problem (or maintenance) a yellow dot appears, with an outage a red dot: in the app next to the service name, with the row "● Outage in progress: … · tap for the status page", in the 3×3 widget in front of the label and in the Windows menu ("Claude · ● outage in progress" and the item "Claude status: …"). Tapping (or the menu item) opens the status page. If a status page does not respond, the previous status stays; after 60 minutes without readings the dot disappears. Status readings do not end up in the diagnostic log and, on Android, they start after the usage alerts, with at most 8 seconds per page. This way a read error or a limit that does not go down during an outage does not look like the fault of the app or of the account.
  - **Major outages** (notification off by default): "Claude: outage in progress" when a service goes into a major outage, only once (even if the phone or PC stays idle for more than an hour during the same outage). During quiet hours it waits: at the first check after the end it arrives only if the outage is still in progress (one already over is not needed). On Android it uses the "Service status" channel.

## Saved responses (Windows only)

When a service responds with fields never seen before (or the first time), the app saves a copy **already cleaned** of tokens,
cookies, emails and identifiers in `%APPDATA%\UsageAI\registrazioni` (one per day per address, at most 200 files).
They are used to read undocumented fields (Claude's forecast, Perplexity searches…) on real data. Nothing leaves
the PC: the folder opens from the icon menu ("Saved responses folder") and can be turned off in Settings.

## Tile and widgets (Android only)

- **Quick Settings tile**: open Quick Settings → pencil (Edit) → drag "UsageAI" among the active tiles. It shows the % of the most critical window among the active services and the service name, for example "72% · Claude". A tap starts a check and the value updates in a few seconds (without a connection it shows "Waiting for network"); a long press opens the app. The tile is on if a window has reached its lowest threshold (short sessions or long periods, if those thresholds are active).
- **"UsageAI · service" widget (2×2)**: when you add it to the Home screen you choose the service **or an extra account** ("Claude · Work") among the configured and enabled ones, and the window, or "the most critical"; choosing the service shows only the main account. It shows the service, the window, a colored ring with the % in the center (green below 60%, orange up to 85%, then red) and the reset below; a tap refreshes. To change service or window: long press on the widget → Edit. You can add more than one, for example one for Claude and one for Codex. If the service is turned off or the credential removed, the widget says so and a tap reopens the choice.
  - **"The most critical among all services"** is the first entry of the choice: the widget always shows the most critical window, of any service, and changes service by itself when another overtakes the first. Below the ring there are the service and the reset, for example "Claude" and "reset in 3h20".
- **"UsageAI · more services" widget (4×1, resizable)**: from 1 to 4 services, each with its own drawing. When you add it you choose:
  - the **look**: ring, bar, big number or traffic light (a circle in the color of the level with the % below), always green, orange or red like the ring;
  - **what to show**: the most critical ones chosen by UsageAI (1, 3 or 4, they change by themselves when one service overtakes another) or up to 4 services chosen by you, in the order in which you tick them. A chosen service that is later turned off says "service off", one with no checks yet "no data".

  In the 4×1 the drawings are in a row; if you enlarge it in height (4×2) four services go on two rows. Beside or below every drawing there are the service and when the reset arrives ("in 3h20", "Fri 09:00"). A tap on the widget or on the top-right button refreshes, with a short vibration that follows the notification vibration settings and "Do not disturb" (if it is off there, no vibration: the refresh starts anyway). "⚠" in front of the name marks a service whose last check did not succeed. The text does not go below about 10 sp: if the widget is narrow the reset row disappears first, then the name is shortened and, at the limit, fewer services are shown. Every widget has its own look and services, so you can put more than one; to change it: long press → Edit.
- **"UsageAI · list" widget (4×3, resizable)**: all windows of all services, from the most critical, with %, bar, reason ("exhausted") and reset; the list scrolls, so with many services nothing is lost. At the top the time of the last check (and how many services are in error) and the refresh button; before the first check a tap on the empty list opens the app. A tap on a row opens the usage page of that service. If you reduce it below 115 dp in height (one row of icons, or a bit more) it shows only the most critical window, always with the refresh button.
- **"UsageAI · forecast" widget (3×3)**: the most critical window of every service with the forecast and the pace marker.

## Status bar, pinned notification and Tasker (Android only)

They are enabled from the main screen with "Status bar, pinned notification, Tasker and watch…"; all are off by default and
are saved with "Save".

- **Pinned notification**: when a short session (e.g. the 5-hour one) reaches the threshold (80% by default) an ongoing
  notification with the bar appears, for example "Claude 5 h 82% · reset in 1 h 05". It updates at every check without making a sound
  and disappears by itself below the threshold or at the reset, even without a check. If more sessions are above the threshold,
  it shows the most critical. From Android 14 it can be swiped away: it reappears at the next check.
- **Android 16**: the same notification asks to be "promoted" (live update): it appears at the top and
  on the lock screen, with the % in the status bar chip. The permission (`POST_PROMOTED_NOTIFICATIONS`) does not
  need to be requested, but the user can remove the promotion from the settings: in that case the screen shows the
  "Allow live updates" button. Without promotion, and before Android 16, the normal notification with the bar remains.
- **Percentages in the status bar**: for 1-3 chosen services, a silent notification per service with a small
  icon drawn on the fly with the % of its most critical window (e.g. "72"; from 100 up "100", "120"), updated
  at every check. Every icon disappears by itself at the reset of the window shown or, if no check updates it
  within 30 minutes (two intervals), because the data is old; it reappears at the next check. With the same data it is
  not redrawn. The "Percentages in the status bar" channel has low importance, not minimum: with minimum
  Android does not show the icon in the status bar. The order of the icons is decided by Android and, if space is lacking, it
  shows fewer. Turning notifications off from the main screen ("Save") makes the pinned notification and icons disappear immediately.
- **Tasker and Automate**: at every check, for every window with a percentage, a broadcast with action
  `io.github.lorenzomp7.usageai.UPDATE` sent **only** to the packages of Tasker (`net.dinglisch.android.taskerm` and
  `net.dinglisch.android.tasker`) and Automate (`com.llamalab.automate`), never to other apps and never with credentials. Extras, all as text:

  | Extra | Example |
  |---|---|
  | `service` | `claude` |
  | `service_name` | `Claude` |
  | `window` | `claude:five_hour` |
  | `window_label` | `5-hour session` |
  | `percent` | `82` (integer, rounded down below 100) |
  | `resets_at` | `2026-11-30T15:00:00Z` (ISO 8601 in UTC, empty if missing) |
  | `resets_in_min` | `65` (minutes rounded up, 0 if the reset has passed, empty if missing) |

  In Tasker: profile → Event → System → Intent Received, action `io.github.lorenzomp7.usageai.UPDATE`; in the task the
  values are `%service`, `%percent`, `%resets_in_min`… In Automate: "Broadcast receive" block with the same action.
- **Tasker condition**: among Tasker's state plugins there is "UsageAI · service above X%". You choose the service,
  the window (or "the most critical of the service") and the threshold. Example "Claude 5 hours above 80%": profile → State →
  Plugin → UsageAI · service above X% → Claude, 5-hour session, 80 → task that turns off the automation. The condition is
  true when the window is at the threshold or above, false below the threshold or after the reset, unknown if data is missing
  or if the integration is off. At every check UsageAI asks Tasker to re-evaluate it immediately. Anyone can ask
  UsageAI for the condition, but the answer says only "above or below the threshold" and only with the integration on; it arrives
  only with an ordered broadcast (as Tasker sends it). The same condition is evaluated at most once a
  second (repeated requests get the same answer) and each service at most 8 times a second: beyond that,
  the answer is "unknown".

## Shortcuts, mini-chart and multiple accounts

- **Shortcuts (Android only)**: long-press the UsageAI icon. There is always "Refresh now" (starts a check) and,
  after the first check, up to 3 shortcuts with the names of the most critical services: they open the service's usage page
  in the browser. The labels have no percentages or credentials; the list is rewritten only when the most critical
  services change (Android limits rewrites done in the background).
- **Colored bar on Android 16**: the pinned notification bar is split into segments, green up to the notification
  threshold, orange from the threshold to 90% and red from 90% to 100%. The notification is republished only if title,
  text or percentage change (or if it was removed). Before Android 16 the normal bar remains.
- **Mini-chart (Android only)**: next to the % of every row of the app and of the "UsageAI · list" widget a small
  line with the trend of the current period (from the start of the period to now; last 30 days if the duration is not
  known), read from the history. It appears from 3 measurements up. It is not in the list widget reduced to one row, in the
  3×3 widget, in the ring or in the Windows menu (there you have the "History…" window).
- **Multiple accounts for the same service**: for example a personal Claude and a "Work" one. Besides the main one you can
  add up to 2 accounts per service (3 in total), each with a name (1 to 20 characters, without `: ; , =`). On Android: "Add account"
  button in the service's section (present when the main one is configured), then "Paste" its
  credential; each account has "Paste", "Code" (if the service has it), "Rename" and "Remove". On Windows: "Accounts" tab
  of Settings (service, name and credential; to remove, the checkbox next to the account), then each
  account has its own tab to change the credential. The account's rows sit with those of the service, with the
  name in front ("Work · 5-hour session"); alerts, history and widgets work as for the main one.
  - **Per-account widget (Android only)**: in the "UsageAI · more services" widget, with "Services chosen by you", every
    account is a choice of its own ("Claude · Work", right after its service); choosing the service ("Claude") shows
    only the main one. With "The most critical" the most critical window of the whole service counts, accounts
    included. In the ring widget (2×2) you can also choose an account; if you rename it, the 2×2 takes the new name;
    if you remove it, the 2×2 asks for the choice again (an account added later with the same number does not appear in its
    place). The "forecast" widget stays per service
    (the most critical window of the whole service, accounts included, with the account name in front); the %
    next to the clock in the status bar show only the main one. "⚠" marks only the one with the error: the
    main one or that account. There is no account selector at the top, by design: all rows sit in the
    service's section, with the name in front, so no account stays hidden.
  - **No "Sign in" for extra accounts**: the in-app login uses the site's cookies, which are only one per site,
    and a second login would replace the main one. Use "Paste" or "Code". The login found on the PC
    (Codex, Grok, Kimi CLI) also applies only to the main one.
  - Account credentials stay encrypted like those of the main one (Keystore on Android, Credential
    Manager on Windows), with separate caches and renewed tokens: renewing the token of a second Codex account
    does not touch the main one. Account names are not secret and stay only on the device.
  - Turning a service off ("Check …") also stops its accounts; removing an account leaves the main one and the
    others in place.
- **Wear OS watch**: the "UsageAI" tile, with the app icon, shows the 3 most critical windows (for
  each the name on one line, for example "Claude 5 h", and below "82% · 1 h 05"; orange from 75% and red from 90%)
  and at the bottom the time of the data ("upd. 14:32", "data from 2 h ago"); it is compact to fit small watches too.
  The data is sent by the phone at every check with Google's Data Layer: only service name, percentage and
  reset time; the watch has no credentials and does not go online for the services.
  - **Complication** "UsageAI" on the watch face: the percentage of the most critical service (ring or short text,
    depending on the face, with the short name: "82%" and "Claude"), updated when the phone sends new data
    (no periodic updates). With sending off or without data it is empty; if the phone sends no data for 3
    hours (or the window shown resets earlier) it empties by itself, instead of showing an old value. It is added from the face: long
    press → Edit → tap a complication slot → "UsageAI".
  - It is turned on in "Status bar and automations" → "Wear OS watch" (off by default: until you turn it on,
    the app never calls Play Services). Turning it off deletes the data on the watch, even if a check
    was sending at that moment, and the tile says "Sending off on the phone".
  - **`UsageAI-Wear.apk` is only for the watch: do not open it on the phone.** It has the same package name
    as the phone app; for this reason it always has version number 1 and the phone rejects it ("App not
    installed") instead of replacing UsageAI. On the phone only `UsageAI.apk` goes.
  - On the watch you need `UsageAI-Wear.apk` from "Latest build", to be installed with the watch's wireless debugging
    (Developer options → Wireless debugging: `adb pair` and `adb connect`, then `adb -s <watch> install
    UsageAI-Wear.apk`); then you add the "UsageAI" tile among the watch's tiles. If the watch is
    installed after the phone had already sent data, the tile shows it immediately.
    If `adb install` answers `INSTALL_FAILED_VERSION_DOWNGRADE` (the watch has an old test build with a higher version
    number), first run `adb -s <watch> uninstall io.github.lorenzomp7.usageai`.
  - Phone and watch must have APKs with the **same signature** (those of "Latest build", or from the same CI run
    for test builds): with different signatures data does not arrive.
  - The watch APK does not update by itself like the phone one: for a new version you reinstall
    (`adb -s <watch> install -r UsageAI-Wear.apk`, it works even with the same version number).
  - UsageAI alerts reach the watch like the phone's other notifications; the pinned notification usually
    does not, because Android does not forward "ongoing" notifications.

## Downloading the apps

Every push to `main` that touches `android/` or `windows/` builds the corresponding app with GitHub Actions and updates the release **[Latest build](../../releases/tag/ultima-build)** (*«Ultima build»*; the tag is `ultima-build`). For the watch there is also `UsageAI-Wear.apk`, **only for the watch: do not open it on the phone** (see "Wear OS watch"). Pushes to `main_claude` build and test the apps in the same way, but do not touch the release. If a push does not start the build (it happens with some pushes made by integrations), the **Sentinella build** (build sentinel) workflow notices on its run (scheduled every half hour, but GitHub delays it: usually a few times a day) and starts it **only once**: if that build fails it does not relaunch it. After a failed build, every new HEAD seen by the Sentinella that did not start the build by itself (for example a change to the README alone) gets at most one, because the changes since the last successful build remain: if it fails again, it stops there. Changes to tests, fixtures, tools, `pricing.json` or workflows only are built and tested, but **do not publish** a new APK or exe (no update notification); from the Actions tab, "Run workflow" with "force" (*«forza»*) publishes anyway. All free: public repos do not pay for Actions minutes.

At the top of the release page there is the **"What to download"** (*«Cosa scaricare»*) table: phone → `UsageAI.apk`, watch → `UsageAI-Wear.apk`, PC → `UsageAI.exe`, with version, date, SHA-256 and how to install. The title states the day and the numbers of the latest build ("Ultima build di UsageAI · 9 dic 2026 (Android N · Windows M)"); the small date GitHub puts next to it ("2 weeks ago") is that of the first publication of the release and does not change. Title, description and the `ultima-build` tag update by themselves at every publication (`tools/pagina_release.py`, from both workflows); the tag moves only forward and, at every push to `main`, the **Tag ultima-build su main** workflow moves it to the latest commit of `main`: this way the release does not show "… commits to main since this release". The code inside the apps is that of the commits listed in the description ("Da quale codice" section). If GitHub does not allow moving the tag, it stays where it is and the log says so. The workflows' automatic token cannot move it when the new commits change files in `.github/workflows/`: for this there is the optional secret **`USAGEAI_TAG_TOKEN`**, used only to move the tag. It is created once: github.com → Settings → Developer settings → Personal access tokens → Fine-grained tokens → "Generate new token", only the UsageAI repo, "Contents" and "Workflows" permissions with read and write, expiry of your choice; then it must be put **in the `firma` Environment** (UsageAI → Settings → Environments → `firma` → "Add environment secret", name `USAGEAI_TAG_TOKEN`), **not** among the repo secrets, for the same reason as the signing secrets (see "Where to put the secrets"). For this reason the jobs that move the tag (Android and Windows publication, "Pagina della release", "Tag ultima-build su main") use the `firma` Environment, but only the Android signing reads the key secrets from it. If `USAGEAI_TAG_TOKEN` was already among the repo secrets (Settings → Secrets and variables → Actions → Repository secrets), create it first in the Environment and then **delete the repo copy**. Do not enable required reviewers on the `firma` Environment: they would stop every push to `main` waiting for an approval. When it expires, the tag goes back to lagging behind only in the cases above: renew it in the same way. The copies with the build number (`UsageAI-1089.apk`, `UsageAI-83.exe`…) are used by in-app updates: at every publication the new one and the 2 previous ones remain and the older ones are deleted, but never the one indicated by `update-android.json` or `update-windows.json`; if that file is missing, cannot be read or does not indicate a valid file, nothing is deleted and the log says so. To rebuild the page without a new build: Actions tab → **Pagina della release** → "Run workflow" (no update notice in the apps). If in a local copy of the repo `git fetch --tags` answers "would clobber existing tag", use `git fetch --tags --force`.

Note: GitHub suspends scheduled workflows (the Sentinella) after 60 days without activity on the repo; you re-enable them from the Actions tab. Builds on push always stay active.

- `UsageAI.apk` → open it from the phone and install it (installation from unknown sources must be allowed for the browser).
- `UsageAI.exe` → run it on Windows. SmartScreen may warn you because the exe is not signed: "More info" → "Run anyway".

The published APK is a **release build** (not "debuggable": with USB debugging settings and credentials cannot be read) signed with a **secret signing key**, always the same, so each new version installs over the previous one without uninstalling. The workflow has two jobs:

- `build`, on every branch and PR, **without secrets**: tests, unsigned release build, alignment with `zipalign`. Outside `main`, or on `main` when the app has not changed since the published commit, it signs the test APK with `android/app/debug.keystore` (installable but not published). If the release build or lint fails, the report is in the `UsageAI-android-lint` artifact.
- `firma-pubblica` (public signing), only for pushes and manual runs on `main` (also those by the Sentinella): downloads the unsigned APK, signs it with `apksigner` using the secret key, checks that the certificate is the one pinned in the app, publishes, immediately deletes the temporary key file and updates the release page. It does not run Gradle or the app's code. If the secrets are missing it stops with "Mancano i secret della chiave di firma" (signing key secrets missing). If publication stops halfway, do not relaunch only this job: it has the same `versionCode` and the "higher than the published one" check stops it. Start the whole workflow again ("Run workflow"), which takes a new number.

**Where to put the secrets**: not among the repo secrets (a workflow modified on another branch could read them), but in an **Environment called `firma` limited to the `main` branch**: Settings → Environments → New environment → name `firma` → Deployment branches and tags: "Selected branches and tags" → add `main`. There you add `USAGEAI_KEYSTORE_BASE64` (the keystore in base64), `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS` and, if the key password differs from the keystore one, `USAGEAI_KEY_PASSWORD`. **Before merging this version of the workflow into `main`**, create the `firma` Environment already limited to `main`: if it is missing, at first use GitHub creates it by itself **without branch limits**. And if the four secrets (`USAGEAI_KEYSTORE_BASE64`, `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS`, `USAGEAI_KEY_PASSWORD`) or `USAGEAI_TAG_TOKEN` are already among the repo Secrets (Settings → Secrets and variables → Actions → Repository secrets), **delete them from there**: they must be only in the Environment. It is also worth protecting `main` (Settings → Rules or Branches: no force pushes or deletion, and if you want changes only through PRs), because whoever can write to `main` can use the key.

When moving from version 1 (Claude only), Claude's thresholds, state and login remain.

**Safeguard the key**: keep a copy (keystore and password) outside GitHub, in a safe place. If it is lost, no new version can ever be installed over the existing ones: a new key and a reinstall on every phone would be needed. If it falls into other hands, they could sign APKs that the app would accept as updates.

**Switching to the secret key (one time only)**: installations made before this change are signed with `debug.keystore` and Android does not install over an APK with a different signature. **First uninstall UsageAI, then install** `UsageAI.apk` from the [Latest build](../../releases/tag/ultima-build) release; installing over it does not work. Settings and credentials must be re-entered; from then on updates come from the app. Versions without the "Updates" (*«Aggiornamenti»*) section at the bottom of the main screen do not have in-app updating (all are called 2.5: the build number is what counts), so they do not notify: the switch must be done by hand. Versions with in-app updating but signed with the old key notice it and, instead of trying the update, explain the same steps.

## Updating the apps

- **Android**: at opening and once a day the app reads `update-android.json` from the "Latest build" release. If there is a newer version, **one notification per version** arrives ("Updates" channel); at the bottom of the main screen, "Updates" section, you see the installed version and the available one, and the "Check for updates" button. At opening, a new version never seen opens the update window once. Pressing "Install" the app downloads the APK, checks that the **SHA-256** is the published one and that the **signature** is the same as the installed app's, then Android asks for confirmation (if the app has meanwhile gone to the background, the confirmation arrives as a notification). An APK badly downloaded, different from the published one or signed with another key is rejected. As long as the signing key stays secret, this also protects against a crafted APK. The first time Android asks to allow UsageAI to install unknown apps. Data and credentials remain. Installation starts only from a button in the app, never by itself.
- **Windows**: at startup and every 24 hours the app reads `update-windows.json`. If there is a newer exe you receive a notification and the icon menu shows **"New version available (build N): download"**, which opens the download. Close UsageAI and replace the old `UsageAI.exe` in the same place (so automatic startup and the Claude Code link keep working). After the click a balloon arrives with the file's SHA-256 fingerprint: with `certutil -hashfile UsageAI-<N>.exe SHA256` (the name of the downloaded file) you check that it is the published one. During quiet hours the alert waits for the end.
- Every GitHub Actions build has a number that grows by itself: on Android the `versionCode` is 1000 + build number, on Windows the build number is inside the exe. Only from pushes to `main` does the release receive the APK or exe with the number in the name (`UsageAI-1057.apk`, `UsageAI-57.exe`: the latest and the 2 previous ones, for updates already started with the previous JSON), then the JSON file that indicates them, then the copies with the fixed names `UsageAI.apk` and `UsageAI.exe` for manual download. On `main` a build that has already started is not cancelled by a new push, and publication stops if the number is not higher than the one already published.
- For development: local builds have `versionCode` 7 (`assembleDebug` is signed with `debug.keystore`, `assembleRelease` comes out unsigned) and cannot be installed over the GitHub ones without uninstalling; the exe started with `python main.py` never notifies.

## How to get the credentials

Every service has instructions inside the app too (Windows: Settings → the service's tab; Android: "Paste" button). In short, from Chrome or Edge on the PC, already logged in:

- **Claude**: claude.ai → `F12` → Application → Cookies → `https://claude.ai` → value of `sessionKey`.
- **ChatGPT/Codex**: on Android the easiest way is **"Code"**: the app shows a code, you open the OpenAI page, sign in and enter it. It must be enabled once in ChatGPT → Settings → Security ("device code login for Codex"). Alternatively: chatgpt.com → `F12` → Network → reload → click a request to chatgpt.com → Request Headers → the whole value of `cookie`. On Windows it is not needed if you use the Codex CLI: UsageAI asks `codex app-server` for the limits (the token stays with the CLI, which renews it by itself); if it does not start, it reads `%USERPROFILE%\.codex\auth.json`.
- **Gemini**: gemini.google.com/usage → `F12` → Network → reload → "usage" request → the whole value of `cookie`. Google often renews these cookies: when the app reports expired access, copy them again.
- **Gemini CLI** (Windows only): nothing to paste, and it does not turn on by itself. Gemini CLI must be installed and signed in on this PC (`gemini`, then the Google login); then, in the Settings Gemini CLI tab, tick "Use the Gemini CLI login on this PC" (off by default; unticking it disables it). UsageAI reads `%USERPROFILE%\.gemini\oauth_creds.json` on the spot, does not copy the token and does not renew it: if it has expired the tab says to open Gemini CLI, without the "access expired" notification (the CLI's token expires every hour and is renewed by using the CLI). It is a different count from the web app's, and it may be a different account.
- **Antigravity** (Windows only): nothing to paste. Open the Antigravity app (signed in) and tick "Read quotas from the Antigravity app open on this PC" in the Settings Antigravity tab (off by default; unticking it disables it). UsageAI reads the quotas from the app's local server only while it is open; with the app closed the tab says "Antigravity is not open…" and the last data remains with "data from … ago". The token the app receives at startup stays only in memory and goes only to `127.0.0.1`. It is the route indicated by CodexBar for the Gemini quotas of personal, AI Pro and Ultra accounts after 18/06/2026.
- **Cursor**: cursor.com/dashboard → `F12` → Application → Cookies → `https://cursor.com` → value of `WorkosCursorSessionToken`.
- **Copilot**: the easiest way is **"Sign in with GitHub"** (Android: button below Copilot; Windows: Settings → Copilot tab): the app shows a code, you open github.com/login/device, sign in and enter it; the app checks every 5 seconds and receives a token that reads only the profile (`read:user` permission), saved encrypted like a pasted one (on Windows press "Save"). It works from the phone without a PC. The button uses the "UsageAI" OAuth App on GitHub (device flow enabled; the `client_id` is not secret). Alternatively: install GitHub CLI, `gh auth login`, then `gh auth token` and paste the token.
- **OpenCode**: the easiest way is an OpenCode Go API key: opencode.ai → console → API keys, create the key and paste it (it reads the Go windows). For the Zen balance the console is needed: on Android use **"Sign in"**; from the PC open opencode.ai/console → `F12` → Network → reload → a request to opencode.ai → Request Headers → the whole value of `cookie` (it must contain `__Host-console_session` or `auth`). The app recognizes by itself whether you pasted a key or a cookie.
- **Amp**: on Windows nothing is needed if you use the Amp CLI: UsageAI asks `amp usage` for the usage (the token stays with the CLI; if access has expired run `amp login`). Otherwise, and on Android, create an access token on ampcode.com → Settings and paste it.
- **Windsurf**: on the PC open windsurf.com/profile already logged in → `F12` → Console → paste this command (it reads 4 localStorage values, `devin_session_token`, `devin_auth1_token`, `devin_account_id`, `devin_primary_org_id`, and copies them to the clipboard as a JSON line) and paste the line into the app:
  ```
  copy(JSON.stringify(Object.fromEntries(["devin_session_token","devin_auth1_token","devin_account_id","devin_primary_org_id"].map(k=>[k,(()=>{const v=localStorage.getItem(k);try{return JSON.parse(v)}catch{return v}})()]))))
  ```
  On Android there is also **"Sign in"**: after signing in with email the app reads the same 4 values by itself (to be tried; Google sign-in does not work in WebViews). If the site takes you to app.devin.ai, the app reads them there.
- **Perplexity**: www.perplexity.ai → `F12` → Application → Cookies → value of `__Secure-authjs.session-token` (or `__Secure-next-auth.session-token`). The app tries the possible names by itself.
- **Grok**: not needed on Windows if you use the official CLI (`grok login`, it reads `%USERPROFILE%\.grok\auth.json`). On Android use **"Code"** (sign-in from the phone's browser, without a PC) or paste the value of `key` from that file.
- **Kimi Code**: create an API key in the Kimi Code console (kimi.com/code) and paste it. On Windows it is not needed if you use the Kimi Code CLI (it reads `%USERPROFILE%\.kimi-code\credentials\kimi-code.json`; if the login has expired open Kimi Code).
- **Mistral**: admin.mistral.ai/subscription → `F12` → Network → reload → "subscription" request → the whole value of `cookie` (it must contain `ory_session_…`).
- **OpenRouter**: create a key at openrouter.ai/settings/keys. To get a useful alert, set a spending limit (daily, weekly or monthly) on the key: without a limit only the prepaid credit remains.
- **z.ai**: create an API key on z.ai (GLM Coding Plan) and paste it. If your account is on the Chinese platform (open.bigmodel.cn), write `cn:` before the key, for example `cn:abc123…`.
- **DeepSeek**: create a key at platform.deepseek.com → API keys (it starts with `sk-`) and paste it. UsageAI reads only the prepaid balance.
- **Moonshot (API)**: create an API key at platform.moonshot.ai (Console → API keys) and paste it. For the Chinese platform write `cn:` before the key. It is different from the Kimi Code key.
- **xAI (API)**: at console.x.ai → Settings → Management Keys create a management key with billing read access. Paste the team ID, a space and the key (for example `team-123 xai-…`). Regular API keys do not work. It is a different service from Grok (SuperGrok subscription).
- **DeepInfra**: create an API key at deepinfra.com/dash and paste it.
- **fal**: at fal.ai/dashboard/keys create a key with billing read permission (BILLING or READONLY preset) and paste it.
- On Windows, very long credentials (for example the whole cookies of chatgpt.com or gemini.google.com) are saved split across several Credential Manager entries ("UsageAI", `cred:<service>#1`, `#2`…): do not delete them by hand one by one.

## Claude Code: limits from the status line (Windows only)

If you use [Claude Code](https://code.claude.com/docs/en/statusline), UsageAI can read Claude's limits (5-hour session and week) from its status line: they update at every message, without waiting for the check, and remain visible even when the `sessionKey` expires (with the note "only while you use Claude Code"). The `sessionKey` remains the main source.

- **Connect**: Settings → Claude tab → "Connect to Claude Code". UsageAI saves the status line you had, makes a backup copy of `~/.claude/settings.json` (`settings.json.usageai-YYYYMMDD-HHMMSS.bak`), copies into `%APPDATA%\UsageAI\barra-<build>` a small exe only for the status line (`usageai-barra.exe`, without an interface: it starts in a few tenths of a second) and registers it as the status line command. Your previous status line is still shown: UsageAI runs it and prints its output; if you had none before, it shows "UsageAI · 5 hours 23% · week 41%".
- **Disconnect**: "Disconnect" restores the previous status line, identical (or removes it, if there was none before).
- `settings.json` is modified only when you press one of the two buttons. If it is not valid JSON, or if the current status line is not UsageAI's, it is not touched.
- **What is saved**: only the percentages and reset times, in `%APPDATA%\UsageAI\claude-statusline.jsonl` (a few hundred lines, the oldest are deleted). No folders, sessions or anything else from Claude Code's JSON.
- **It does not use the Claude Code login**: it reads only the JSON that Claude Code passes to the status line, never `~/.claude/.credentials.json` nor the OAuth tokens (Anthropic's terms do not allow their use outside its own apps).
- Moving, renaming (e.g. `UsageAI-2.5.exe`) or updating `UsageAI.exe` does not break the status line: Claude Code uses the copy in `%APPDATA%\UsageAI\barra-<build>`, which stays that of the version you connected with. **After an update press "Connect" again** to move to the status line exe of the new version (the old copy is removed). If you pointed a project's status line (the project's `.claude/settings.json`) at the old copy by hand, update that path too. **Do not delete the `%APPDATA%\UsageAI` folder** without first pressing "Disconnect", otherwise Claude Code's status line stays empty.
- The command must work both in Git Bash and in PowerShell, so without quotes: if the `%APPDATA%` path contains spaces or accented letters (e.g. user name "Lorenzo M"), UsageAI uses the Windows short name (8.3, e.g. `C:/Users/LORENZ~1/…`) or `~/AppData/…`; if neither works, "Connect" says so and changes nothing.
- If "Disconnect" does not find the saved status line (`%APPDATA%\UsageAI\statusline-originale.json`), it does not touch `settings.json` and points to the latest backup copy to restore by hand.
- If your previous status line refreshed on a timer (`refreshInterval`), with UsageAI it does so at most every 30 seconds.
- With `CLAUDE_CONFIG_DIR` set, UsageAI uses that folder; if it contains more than one separated by commas (as for ccusage), the status line uses the first and the estimated cost reads them all.
- Claude Code uses the status line with this precedence: organization-managed settings, then the project's `.claude/settings.local.json` and `.claude/settings.json`, then `~/.claude/settings.json` (the one UsageAI changes). If one of the first has a status line of its own, that one wins. The status line also stays empty in folders not yet trusted by Claude Code or with `disableAllHooks`.

## History

Every check adds the percentages read to a local file, so you can see how the period went.

- **What is saved**: for every window with a percentage (not informational rows) the time, the window key,
  the % with one decimal and the reset time. No credentials, accounts or anything else. Android: `storico.txt` in the
  app's private storage (excluded from backup and from the move to a new phone); Windows: `%APPDATA%\UsageAI\storico.txt`.
- **How often**: at every check, but a measurement is written only if the % has changed by at least 0.1, if the period has
  restarted (different reset) or if at least an hour has passed since the last one. This keeps the file small.
- **How much**: 30 days and at most about 1 MB. Beyond 1 MB the file is rewritten keeping the newest measurements (up to
  about 900 KB); measurements older than 30 days are removed one day later at the latest.
- **The chart** (Android: "History" button below each service; Windows: "History…" menu): you choose the window
  and see the current period, from the start to the reset, with the line of the measured % (one point per measurement), the
  dashed diagonal of the constant pace (with days of use, the weekend stays flat), the "now" line
  and the start and end dates. After a reset the new period starts empty. For windows without a reset or
  duration (e.g. credits) the last 30 days are shown.

## Estimated cost (Windows only)

How much your use of Claude Code and Codex with the subscription would cost at API rates. **It is only an
estimate: the real cost is the subscription.** In the menu: "Today ≈ €4.20 on API · week ≈ €18" (week = last
7 days, today included); "Estimated cost…" opens the 30-day table (Claude Code, Codex, total), the models
of the last 7 days and the models without a price.

- **Folders read**: Claude Code `%CLAUDE_CONFIG_DIR%\projects` (if set), `~/.config/claude/projects` and
  `~/.claude/projects`; Codex `%CODEX_HOME%` (or `~/.codex`), inside `sessions/` and `archived_sessions/`. Only `*.jsonl`
  files, read-only.
- **What is read**: from the log lines only the token counters (input, cache, output), the model and the time.
  **Not read** are the text of the conversations, credentials, tokens or CLI settings, and **nothing
  leaves the PC**. In `%APPDATA%\UsageAI\costi.json` remain the totals per file, day and model (60 days) and how far
  each file has been read: only new lines are read, at most 50 MB per pass, and the file is
  rewritten only when there is something new. Files are identified by a fingerprint (sha256) of the path and
  responses already counted by a short fingerprint of their IDs: `costi.json` contains no paths, project names
  or message or session IDs.
- **Rules** (from CodexBar and Token View): for Claude, repeated lines of the same response count once
  (in the same file the last one; across different files, for example a resumed session, the first, remembering the last
  20,000 responses), incomplete requests and the `<synthetic>` model do not; for Codex the differences of each session's
  total are counted, the cached part at its price, and above 272K input tokens input costs double and
  output 1.5 times. Files deleted by Claude Code stay counted.
- **Prices**: official Anthropic and OpenAI price lists copied on 30/11/2026 (`windows/usageai/prezzi.py`, with the
  sources). A model without a price appears as "missing price" with its tokens and is never counted as 0.
  Vertex names (`claude-sonnet-4-5@20250929`) and Bedrock names
  (`us.anthropic.claude-sonnet-4-5-20250929-v1:0`) are also recognized. Limits: no long-context price for Claude (Sonnet
  above 200K input tokens and Haiku 5.5 above 100K cost more: not applied) and 1-hour cache writes counted
  as 5-minute ones.
- **Exchange rate**: $1 = €0.92 by default, an approximation to change in Settings (from 0.5 to 2).
- **To be confirmed**: the log field names are not documented; they are those described by CodexBar
  (`message.usage`, `message.model`, `token_count`, `turn_context`…) and the tests use constructed lines. If with real
  logs the totals stay at 0, send me one Claude Code log line and one Codex line cleaned of text.
- It is turned off with "Estimated cost from the Claude Code and Codex logs" in Settings: when off it reads nothing.

## Adaptive check, local server and panel (Windows only)

**Adaptive check** (Settings → Alerts, below "Check every (minutes)"; off by default): instead of
the fixed interval UsageAI chooses by itself how often to check, always between 2 and 30 minutes. The first matching
row applies (CodexBar's table, `docs/refresh-loop.md`):

| Situation | Next check |
|---|---|
| PC on battery, or without keyboard or mouse for more than an hour | 30 min |
| Click on the icon, "Refresh now" or Settings saved at most 5 minutes ago | 2 min |
| …at most an hour ago | 5 min |
| Claude Code or Codex wrote a log in the last 5 minutes | 5 min |
| …1 to 4 hours ago | 15 min |
| Otherwise | 30 min |

Of the Claude Code and Codex logs only the names and dates of today's and yesterday's files are looked at (at most 200 entries
for Claude Code and 200 for Codex; Claude Code projects from the most active), never the content. The icon menu does not signal when it opens: the click on the icon counts (it does "Refresh now").
With the reset alert on, the nearest check between the two always applies. Every choice ends up in
`%APPDATA%\UsageAI\usageai.log` ("adaptive check: next check in 2 min").

**Local server** (Settings → Alerts; off by default; port 8787, from 1024 to 65535): for a status bar,
a script or Rainmeter. It answers only to `GET`:

```
curl http://127.0.0.1:8787/usage
{"app": "UsageAI", "updated_at": "2026-11-30T10:15:00Z", "windows": [{"service": "claude",
 "service_name": "Claude", "key": "claude:five_hour", "label": "Sessione 5 ore", "percent": 82.0,
 "resets_at": "2026-11-30T11:20:00Z", "info": null}, …], "errors": {"codex": "…"}}
```

`/health` answers `{"status":"ok"}`; everything else 404, other methods 405. Informational rows (balances,
credits) have an empty `percent` and the text in `info`. **Why only this PC**: the server is bound to `127.0.0.1`
(never to the network), accepts only requests with `Host: 127.0.0.1:<port>` or `localhost:<port>` (so a web page
cannot read it with a DNS trick), sends no CORS headers and contains no credentials: only percentages,
resets and errors as in the menu. For this reason no token is needed. A connection that sends nothing closes after 10
seconds. At most 8 connections at once: the others close immediately. If the port is busy a notification arrives (if notifications are on) and a line in the log: change it
in Settings.

**Always-on-top panel** (icon menu → "Always-on-top panel"; off by default; idea from
Token View): a small dark panel, borderless and 90% transparent, that stays above other windows with the
3 most critical windows (same order as the icon), for example "Claude 5 h · 82% · 1 h 05" and
"ChatGPT/Codex week · 63% · Fri 09:00"; without data "UsageAI · no data". It updates every 5 seconds, can be
dragged with the mouse (the position remains even after a restart) and a double click on a row opens the usage page
of that service. If tkinter gives an error the panel turns itself off, with a line in the log.

**Estimated-cost prices** (idea from Token View): prices are also in `pricing.json` at the top of this repo,
with the same values as `windows/usageai/prezzi.py`. The app downloads it from
`raw.githubusercontent.com/lorenzomp7/UsageAI/main/pricing.json` at startup and every 6 hours (HTTPS only, even after
redirects, at most 256 KB, only validated numbers: 4 numbers between 0 and 10000 per model, at most 500 models) and
keeps a copy in `%APPDATA%\UsageAI\prezzi.json`; an invalid file is discarded and the previous prices remain. This way
a new price arrives without updating the app. **Your own prices**: Settings → Alerts → "Custom prices…"
creates and opens `%APPDATA%\UsageAI\prezzi_personali.json` (same shape, with a note and an example); they take precedence over
those of the repo, which take precedence over the defaults. A badly written entry (not 4 numbers between 0 and 10000) is discarded by
itself and the others apply; the log says so only once, until the file changes. To go back to the defaults
delete the file. The "Estimated cost" window says where they come from: "Prices: from the repo, updated on 30/11/2026
(+ 2 custom); exchange rate $1 = €0.92".

## Diagnostic log

When a service stops working ("Response from … changed", "Access expired"), the log says what happened
in the last 200 requests, one line per request (the oldest drop out; on Android identical consecutive requests,
such as waiting for a code login, become a single line with "(×N)"):
`2026-11-30 10:15:30 · claude · access denied · HTTP 401 · claude.ai/api/organizations · {"error":"invalid <rimosso>"}`.

- **It contains**: time, service, outcome (ok, access denied, too many requests, service error, unexpected response,
  network error), HTTP code, address without parameters and, only for error responses, the first 300 characters
  of the response. Successful responses (2xx) have no excerpt, because they contain the account's data.
- **It does not contain**: passwords, cookies, tokens, `sessionKey`, API keys, headers (`Authorization`, `Cookie`),
  address parameters, emails, names, profile pictures and account identifiers. The response is
  masked **before** being cut (at most the first 16 KB): tokens and keys become `<rimosso>` (removed), names and
  identifiers `<id>`, emails `utente@example.com`. For a network error there is only the error type. Left
  outside the masking are only rare forms (short tokens without a known prefix, names in free text): before
  sending it, take a look anyway.
- **Android**: main screen → "Diagnostics" → "Copy log" copies the log with the app and Android version,
  ready to paste into a chat or a report; "Clear" empties it. The file stays in the app's private storage
  and is excluded from backup and from the move to a new phone.
- **Windows**: icon menu → "Open the log" opens `%APPDATA%\UsageAI\diagnosi.log` in the text editor;
  "Clear the log" empties it.
- The log never leaves the device by itself: you send it, if you want.

## Things to know

- **None of these addresses is a documented API** from the vendors: they are the ones their web pages use. If they change, a service stops reading data until its file is updated (Windows: `windows/usageai/providers/`; Android: `Services.kt` and `Parsers.kt`). The others keep working.
- Gemini is the most fragile: it uses an internal query with a signature that Google can change at any time. **On Android** there is a fallback: if the query fails because the response has a new format or the signature is rejected (not because of "too many requests", service errors, lack of network or an account that reports no limits), the app loads gemini.google.com/usage in an invisible WebView with the cookies you pasted, reads its text ("Current usage" and "Weekly limit" parts, percentages and reset time) and below Gemini "Source: read from the page" appears. The windows are the same, so alerts continue. If reading from the page fails, the app does not retry it for an hour and shows the query's error. The cookies stay in the WebView only in memory for those seconds (at most 25) and are then deleted with the site's cache and data; the diagnostic log gets only the length of the text, never the text. The titles and reset phrases were written without a real page and must be confirmed with text copied from the page (Ctrl+A, Ctrl+C, in Italian and English, without name or email); if the page states the reset time with a date the app does not understand, the reset stays empty. **On Windows** there is no fallback: a WebView is missing.
- Mistral reads the budgets from the subscription web page (not from an API): it is the second most fragile after Gemini.
- OpenRouter uses the official, documented API. The reset times of the key's limits are computed (midnight UTC, Monday for weekly ones, the first of the month for monthly ones).
- z.ai and DeepSeek use the official API keys; for z.ai the limits come from an undocumented address (the same as CodexBar), DeepSeek's balance from the documented API. DeepSeek has only the informational balance row, without a percentage: if you choose it in a widget it shows "no data". The 5-hour session reset is discarded if z.ai gives it farther than 5 hours.
- Moonshot (API), xAI (API), DeepInfra and fal use the documented balance APIs, one call per check; like DeepSeek they have only the informational "Balance" row (the low-balance threshold applies, in the balance's currency). xAI reads the "recorded" balance, which halfway through the billing cycle may be higher than what you see in the console. The sample responses in the tests are constructed: they must be confirmed with a real recording. The balance of Anthropic and OpenAI APIs cannot be read with an API key: that is why they are not included.
- Gemini CLI (Windows only) uses the CLI's internal addresses (`cloudcode-pa.googleapis.com`, `loadCodeAssist` and `retrieveUserQuota`), the same as CodexBar. **From 18/06/2026 Google no longer provides these quotas to personal, AI Pro and Ultra accounts**: with these accounts "Google no longer provides Gemini CLI quotas…: use the 'Gemini' tab" appears. It works with Standard, Enterprise and Workspace accounts. Period durations do not arrive (only the reset time) and the sample responses in the tests are constructed.
- Grok reads SuperGrok credits with the CLI login (or "Code"), the quota used by the Grok app and Grok Build, the purchased balance and the limit resets (from grok.com, with the same login, read-only: UsageAI never redeems a reset). If the credits do not report the percentage, it asks grok.com for it. The separate weekly limit of **Grok Bot** is not read yet: a recording is needed (see [docs/registrare-risposte.md](docs/registrare-risposte.md)).
- "Code" for Codex and Grok uses the client identifiers of the official CLIs: the vendors could change or restrict them. That is why the other login methods remain too.
- Rows such as "ChatGPT credits", "Limit resets available" or "Extra credit" are informational only: no percentage and no alerts. The row of Codex and Grok resets also says when the first one expires ("1 (the first expires on 12/12)", on Android and on Windows) and, with "Expiring credits" on, alerts 3 days before. UsageAI never redeems a reset.
- Copilot: the `copilot_internal` API is not guaranteed to accept every type of token; the GitHub CLI token is the most likely one. The token from "Sign in with GitHub" (`read:user` permission) must also still be tried on a real account. If you get "token not accepted", tell me. GitHub grants at most 50 code requests per hour per app.
- OpenCode uses undocumented addresses (the same as CodexBar): the OpenCode Go API with the key and the console with the cookie, which wants the workspace id in the `x-org-id` header (the app reads it once and remembers it). The Zen balance appears only for prepaid pay-as-you-go accounts. The OpenCode CLI login is not read.
- Amp reads free text (the same as `amp usage`, from the undocumented address used by CodexBar): if Amp changes a sentence, that row stops being read and the others remain. "Amp Free" in percentage resets at 20:00 New York time; in dollars the duration is quota ÷ hourly refill and the reset is when it is full again. The paid-plan rows ("Agent of plan …") must be confirmed with real text.
- Windsurf uses an undocumented address (`GetPlanStatus`, the same as CodexBar) with **binary** request and response (protobuf): the field numbers come from CodexBar. The "Day" (1 day) and "Week" (7 days) durations are not given by Windsurf: they must be confirmed. Binary responses are not saved among the recorded responses and the diagnostic log shows only "(binary, N bytes)".
- Antigravity (Windows only) reads the desktop app's local server with the token the app itself receives at startup (the same way as CodexBar): address and response are undocumented; the process name on Windows and the local port are to be confirmed with a test (see [docs/registrare-risposte.md](docs/registrare-risposte.md), section 5). `agy` is not used (from 1.2.2 its server wants a token that cannot be read and `agy -p` can open the browser) and it is not on Android (it would need the Google login with Antigravity's client).
- **Android, a credential that can no longer be read**: if a saved credential can no longer be decrypted (new phone or restored data) the service stays configured, shows the error and you receive the access alert once: sign in again or paste it again. A transient Keystore error does not give it up for lost: after 3 checks in a row with an error and at least 30 minutes from the first one, it counts as unreadable. If a "Code" is redone while a check is in progress, Codex and Grok show "Access changed during the check" and update at the next check.
- Credentials give access to your accounts: they stay on the device and are sent only to the website of the respective service.

## Adding a service

- Windows: a file in `windows/usageai/providers/` with `parse()` and a `Provider` class, registered in `providers/__init__.py`.
- Android: an `object` in `Services.kt`, the response parsing in `Parsers.kt`, the name in `PROVIDER_NAMES` (`UsageLogic.kt`).
- Tests with sample responses are in `windows/tests/test_providers.py` and `android/app/src/test/.../UsageLogicTest.kt`.
- The sample responses shared by the two apps are in `fixtures/`. To record real ones from the browser (with Proxelar) and clean them of tokens and cookies: [docs/registrare-risposte.md](docs/registrare-risposte.md).

The addresses and response formats were derived from the open source project [CodexBar](https://github.com/steipete/CodexBar) (MIT license), which does the same thing on macOS. The Codex formats (additional limits, credits, spend, `app-server`, code login) come from the code of [Codex CLI](https://github.com/openai/codex) (Apache-2.0), Kimi's from [Kimi Code](https://github.com/MoonshotAI/kimi-code) (MIT), Grok's code login from the Grok CLI (Apache-2.0), the resets, the per-product quota and the grok.com fallback from CodexBar's code and tests (protobuf field numbers included), z.ai from the documentation and CodexBar's plugin, DeepSeek's balance from DeepSeek's official documentation, OpenCode, Amp and Windsurf from CodexBar's code (addresses, field names, Amp's phrases and, for Windsurf, protobuf field numbers). No code copied: only field names and call steps.

Balances of Moonshot, xAI, DeepInfra and fal, and Gemini CLI: from CodexBar's plugins and documentation; adaptive check and local server from CodexBar (`docs/refresh-loop.md`, `docs/cli.md`); `pricing.json` and the panel from Token View's idea. Antigravity from CodexBar's documentation and code (`docs/antigravity.md`, `AntigravityStatusProbe.swift`, `AntigravityQuotaSummaryParser.swift`).

## Development

**Windows** (Python 3.12)
```
cd windows
pip install -r requirements.txt pytest tzdata
python -m pytest -q tests
python main.py
```

`tzdata`: the time zones for the tests on Windows.

**Android** (JDK 17, Android SDK, Gradle 8.11.1 installed by hand: the repo has no wrapper; the same version as the CI)
```
cd android
gradle testDebugUnitTest assembleDebug
```

The logic (thresholds, pace, response parsing) is the same in the two apps, with the same tests.
