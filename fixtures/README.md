# Fixture

Risposte d'esempio dei servizi, usate dai test di **entrambe** le app
(`windows/tests/test_integrazioni.py` e `android/app/src/test/.../IntegrazioniTest.kt`).

| Cartella | Contenuto | Provenienza |
|---|---|---|
| `codex/wham-usage.rate_limits_rs.json` | Risposta di `wham/usage` con limiti aggiuntivi, spesa del workspace, motivo del blocco e reset disponibili | Test `app-server/tests/suite/v2/rate_limits.rs` di [Codex CLI](https://github.com/openai/codex) (Apache-2.0) |
| `codex/app-server-rateLimits-read.rate_limits_rs.json` | Risposta di `codex app-server` ad `account/rateLimits/read` | Stesso test (valore atteso, in camelCase come lo serializza app-server) |
| `codex/wham-reset-credits.CodexRateLimitResetCreditsTests_swift.json` | Mod. 46: risposta di `wham/rate-limit-reset-credits` (reset dei limiti con scadenza: uno già scaduto, due validi, uno con stato sconosciuto) | Test `CodexRateLimitResetCreditsTests.swift` di CodexBar (MIT), righe 76-122; dati d'esempio di quel test, **da confermare con una registrazione** |
| `kimi/usages.managed-usage_test_ts.json` | Risposta di `api.kimi.com/coding/v1/usages` con le varianti dei nomi dei campi | Test `packages/oauth/test/managed-usage.test.ts` di [Kimi Code](https://github.com/MoonshotAI/kimi-code) (MIT) |
| `status/statuspage-{none,minor,major,critical,maintenance}.json` | Mod. 8: `api/v2/status.json` di Statuspage.io con i cinque valori di `indicator` | Costruite sulla forma pubblica di Statuspage (`status.indicator`, `status.description`), citata da [CodexBar](https://github.com/steipete/CodexBar) (MIT) `docs/status.md`; dati inventati |
| `status/google-incidents.json` | Mod. 8: feed degli incidenti di Google Workspace con Gemini attivo (lieve e grave), Gemini risolto e un altro prodotto | Costruita con i campi del feed vero (`www.google.com/appsstatus/dashboard/incidents.json`); testi e date inventati |
| `gemini/usage-page.costruita.txt` | Mod. 42: testo della pagina gemini.google.com/usage (Ctrl+A, Ctrl+C) con le parti «Current usage» e «Weekly limit» | **Costruita**, non registrata: titoli dal riferimento AIUsage (CLAUDE.md, Parsers.kt), numeri e frasi dei reset inventati. Da sostituire o affiancare con `gemini/registrate/usage-page.txt` quando c'è il testo vero (in italiano e in inglese) |
| `claude/usage.ClaudeUsageParserTest_kt.json`, `claude/usage-flat.ClaudeUsageParserTest_kt.json` | Risposta di Claude con `limits[]` (Fable) e solo chiavi piatte | Test `ClaudeUsageParserTest.kt` di [Usage Limits Mobile](https://github.com/ZepiGit/Usage-Limit-Viewer-Mobile) (MIT; dati inventati con la forma di un account vero) |
| `claude/usage-extra-reset.codexbar_docs.json` | Spesa extra attiva e blocco `cedar_ember` dei reset | Costruita sui nomi dei campi della documentazione e dei test di [CodexBar](https://github.com/steipete/CodexBar) (MIT) |
| `copilot/user-*.CopilotUsageModelsTests_swift.json` | Copilot con crediti AI (`token_based_billing`, `credits_used`, quote del mese) | Test `CopilotUsageModelsTests.swift` di CodexBar (MIT) |
| `opencode/go-usage.costruita.json`, `opencode/console-orgs.costruita.json`, `opencode/console-go-status.costruita.json`, `opencode/billing-status.costruita.json` | Mod. 16: OpenCode Go dall'API con la chiave (`usage.rolling/weekly/monthly`, `usagePercent`, `resetInSec`), elenco dei workspace della console, contatori della console (`access.meters`, `usedMicroCents`/`limitMicroCents`, `endsAt`) e saldo Zen (`balanceMicroCents` come stringa) | **Costruite**, non registrate: nomi dei campi dal codice di CodexBar (`OpenCodeGoUsageFetcher.swift`, `OpenCodeGoZenBalanceParser.swift`, MIT), valori e id inventati. Da confermare con una registrazione vera |
| `amp/display-free.AmpUsageParserTests_swift.txt`, `amp/display-tier.AmpUsageParserTests_swift.txt` | Mod. 17: testo di `amp usage` (e dell'API) con Amp Free in dollari, crediti personali e del workspace, e con il piano «Megawatt Tier» con il periodo | Test `AmpUsageParserTests.swift` di CodexBar (MIT), senza email («Signed in as utente») e senza codici ANSI |
| `amp/balance-info.costruita.json`, `amp/balance-info-auth.costruita.json` | Mod. 17: risposta di `api/internal?userDisplayBalanceInfo` (`ok`, `result.displayText`) e token non valido (`ok: false`, `error.code: "auth-required"`) | **Costruite** sulla forma del codice di CodexBar (`AmpUsageFetcher.swift`); il testo viene dai test di CodexBar. Da confermare con una registrazione vera |
| `windsurf/plan-status.costruita.hex` | Mod. 18: risposta binaria (protobuf) di `GetPlanStatus` di Windsurf, in esadecimale con i commenti: piano «Pro», 72% del giorno e 40% della settimana rimasti, reset in secondi | **Costruita**, non registrata: numeri dei campi dal codice di CodexBar (`WindsurfWebFetcher.swift`, MIT), valori inventati. Da confermare con una registrazione vera (le risposte binarie non si salvano da sole) |
| `zai/quota-limit*.codexbar_tests.json` | z.ai con le finestre del Coding Plan (`TOKENS_LIMIT` e `CREDIT_LIMIT`) e gli strumenti MCP (`TIME_LIMIT`) | Test `ProviderPluginDetailsParityTests.swift` di CodexBar (MIT) |
| `<servizio>/registrate/` | Risposte vere registrate con Proxelar e pulite | `tools/sanifica_registrazione.py`, vedi `docs/registrare-risposte.md` |

Le fixture prese dai test di altri progetti riportano solo dati d'esempio (numeri e date inventati da quei
test), non codice.

Regola: **nessuna fixture può contenere token, cookie, chiavi o email**. Lo controlla
`tools/controlla_fixture.py`, che gira anche nei test di Windows a ogni push.
