# UsageAI

Ti avvisa quando superi le soglie di consumo dei tuoi abbonamenti AI, per non arrivare al reset col fiato corto.

Servizi supportati:

| Servizio | Cosa legge | Accesso su Android | Accesso su Windows |
|---|---|---|---|
| **Claude** | Sessione 5 ore, settimana, settimane per modello (anche Fable), spesa extra del mese, reset dei limiti disponibili | Login nell'app, link email o `sessionKey` | `sessionKey`; in più, facoltativa, la barra di stato di Claude Code |
| **ChatGPT / Codex** | Sessione 5 ore e settimana di Codex, limiti aggiuntivi, spesa del workspace, crediti, reset disponibili | **Codice** (accesso dal browser), login nell'app o cookie | Da solo, se usi la CLI di Codex (tramite `codex app-server`); altrimenti cookie |
| **Gemini** | Sessione 5 ore e settimana del piano Google AI | Cookie (Google blocca il login nelle app) | Cookie |
| **Cursor** | Uso incluso del mese, pool API e Auto, spesa extra | Login nell'app o `WorkosCursorSessionToken` | `WorkosCursorSessionToken` |
| **GitHub Copilot** | Crediti AI del mese (o richieste premium), uso aggiuntivo oltre i compresi | Token GitHub | Token GitHub |
| **Perplexity** | Crediti del piano, acquistati e bonus, crediti in scadenza, ricerche del mese (se Perplexity le riporta) | Login nell'app (email) o cookie | Cookie / session-token |
| **Grok** (SuperGrok) | Crediti del periodo (settimana o mese) | **Codice** (accesso dal browser) o token della CLI di Grok | Da solo, se usi la CLI di Grok; altrimenti token |
| **Mistral** | Budget API incluso e Vibe del mese | Login nell'app (email) o cookie | Cookie di admin.mistral.ai |
| **OpenRouter** | Limite di spesa della chiave, credito prepagato | Chiave API | Chiave API |
| **Kimi Code** | Settimana, finestre brevi (es. 5 ore), spesa extra del mese e credito extra | Chiave API di Kimi Code | Da solo, se usi la CLI di Kimi Code; altrimenti chiave API |

La chat normale di ChatGPT non ha un contatore di consumo: di OpenAI si leggono solo i limiti di Codex.

Ci sono due app che fanno la stessa cosa:

| | Android (`android/`) | Windows (`windows/`) |
|---|---|---|
| Dove la vedi | Notifiche + widget nella Home (il valore più alto di ogni servizio) | Icona nella barra delle notifiche con la % più alta; menu con tutti i servizi |
| Ogni quanto controlla | 15 minuti (il minimo concesso da Android) | Da 1 a 60 minuti (5 di default) |
| Dove restano le credenziali | Cifrate con il Keystore di Android | Gestione credenziali di Windows |
| Costo | Gratis | Gratis |

## Avvisi

Valgono per tutti i servizi. **Ogni opzione si accende e si spegne da sola** (Windows: Impostazioni → Avvisi e una scheda per servizio; Android: schermata principale):

| Interruttore | Default | Cosa spegne |
|---|---|---|
| Notifiche attive | acceso | Tutte le notifiche (i dati continuano ad aggiornarsi). Su Windows anche dal menu dell'icona |
| Controllo automatico (solo Android) | acceso | Il controllo ogni 15 minuti in background; resta «Aggiorna ora» |
| Soglie sessioni brevi | acceso | Gli avvisi sulle sessioni da 5 ore |
| Soglie periodi lunghi | acceso | Gli avvisi su settimana e mese |
| Ritmo | acceso | L'avviso «stai andando troppo veloce» |
| Quota giornaliera | acceso | L'avviso sul 14,29% al giorno |
| Accesso scaduto | acceso | L'avviso quando una credenziale scade |
| Controlla <servizio> | acceso se configurato | Un singolo servizio; la credenziale resta salvata |
| Avvia con Windows (solo Windows) | spento | L'avvio automatico |
| Icona nella barra (solo Windows) | numero | Il numero è la % del periodo lungo più consumato, colorata secondo la finestra più critica (arancione dal 60%, rosso dall'85%). Le due barrette mostrano la sessione sopra e il periodo lungo (settimana o mese) sotto, con una scala propria: verde sotto il 50%, arancione dal 50%, rosso dall'80% |

Come funzionano:

- **Soglie brevi** (sessioni fino a 12 ore, es. le 5 ore): default 80%.
- **Soglie lunghe** (settimana o mese): default 50, 75, 90%.
- Ogni soglia ti avvisa una sola volta per finestra e si riattiva al reset.
- **Ritmo**: ti avvisa se un periodo lungo va più veloce del tempo passato. Esempio: a 3 giorni su 7 il ritmo costante è il 43%; se sei al 55% con margine 10, arriva l'avviso. Vale anche per i mesi di Cursor e Copilot. Non scatta sotto il 20% per evitare falsi allarmi a inizio periodo.
- **Quota giornaliera**: un periodo lungo diviso per i suoi giorni dà quanto puoi usare al giorno: settimana = 100% / 7 = 14,29%, mese di 30 giorni = 3,33%. Se in un giorno di calendario (da mezzanotte) superi la quota, ricevi un avviso, una volta al giorno. L'app e il menu mostrano anche «oggi +X% su 14,3% al giorno». Il conteggio di oggi parte dall'ultimo valore visto ieri; dopo un reset riparte da zero.
- Se un servizio non risponde, gli altri vengono controllati lo stesso. Se l'accesso a un servizio scade, ricevi una sola notifica.

## Risposte salvate (solo Windows)

Quando un servizio risponde con campi mai visti (o la prima volta), l'app ne salva una copia **già pulita** da token,
cookie, email e identificativi in `%APPDATA%\UsageAI\registrazioni` (una al giorno per indirizzo, al massimo 200 file).
Servono a leggere i campi non documentati (previsione di Claude, ricerche di Perplexity…) su dati veri. Niente esce
dal PC: la cartella si apre dal menu dell'icona («Cartella delle risposte salvate») e si spegne in Impostazioni.

## Scaricare le app

Ogni push su `main` che tocca `android/` o `windows/` compila l'app corrispondente con GitHub Actions e aggiorna la release **[Ultima build](../../releases/tag/ultima-build)**. I push su `main_claude` compilano e provano le app allo stesso modo, ma non toccano la release. Se un push non fa partire la build (capita con alcuni push fatti da integrazioni), il workflow **Sentinella build** se ne accorge e la avvia da solo entro mezz'ora. Tutto gratis: le repo pubbliche non pagano i minuti di Actions.

Nota: GitHub sospende i workflow programmati (la Sentinella) dopo 60 giorni senza attività sulla repo; li riattivi dalla scheda Actions. Le build sui push restano sempre attive.

- `UsageAI.apk` → aprilo dal telefono e installalo (va consentita l'installazione da fonti sconosciute per il browser).
- `UsageAI.exe` → avvialo su Windows. SmartScreen potrebbe avvisarti perché l'exe non è firmato: «Ulteriori informazioni» → «Esegui comunque».

L'APK pubblicato è una **build release** (non «debuggable»: con il debug USB non si possono leggere impostazioni e credenziali) firmata con una **chiave di firma segreta**, sempre la stessa, così ogni nuova versione si installa sopra la precedente senza disinstallare. Il workflow ha due job:

- `build`, su ogni branch e PR, **senza secret**: test, build release senza firma, allineamento con `zipalign`. Fuori da `main` firma l'APK di prova con `android/app/debug.keystore` (installabile ma non pubblicato). Se la compilazione o il lint della release falliscono, il report è nell'artifact `UsageAI-android-lint`.
- `firma-pubblica`, solo per i push e gli avvii manuali su `main` (anche quelli della Sentinella): scarica l'APK non firmato, lo firma con `apksigner` usando la chiave segreta, controlla che il certificato sia quello fissato nell'app, pubblica e cancella subito il file temporaneo della chiave. Non esegue Gradle né il codice dell'app. Se i secret mancano si ferma con «Mancano i secret della chiave di firma».

**Dove mettere i secret**: non tra i secret della repo (li potrebbe leggere un workflow modificato su un altro branch), ma in un **Environment chiamato `firma` limitato al branch `main`**: Settings → Environments → New environment → nome `firma` → Deployment branches and tags: «Selected branches and tags» → aggiungi `main`. Lì aggiungi `USAGEAI_KEYSTORE_BASE64` (il keystore in base64), `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS` e, se la password della chiave è diversa da quella del keystore, `USAGEAI_KEY_PASSWORD`. **Prima di unire su `main`** questa versione del workflow, crea l'Environment `firma` già limitato a `main`: se manca, al primo uso GitHub lo crea da solo **senza limiti di branch**. E se i quattro secret (`USAGEAI_KEYSTORE_BASE64`, `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS`, `USAGEAI_KEY_PASSWORD`) sono già tra i Secrets della repo (Settings → Secrets and variables → Actions → Repository secrets), **eliminali da lì**: devono stare solo nell'Environment. Conviene anche proteggere `main` (Settings → Rules o Branches: niente push forzati né cancellazione, e se vuoi modifiche solo tramite PR), perché chi può scrivere su `main` può usare la chiave.

Passando dalla versione 1 (solo Claude) le soglie, lo stato e il login di Claude restano.

**Custodisci la chiave**: tienine una copia (keystore e password) fuori da GitHub, in un posto sicuro. Se va persa, nessuna versione nuova si potrà più installare sopra quelle esistenti: servirebbe una chiave nuova e una reinstallazione su ogni telefono. Se finisce in mano ad altri, potrebbero firmare APK che l'app accetterebbe come aggiornamenti.

**Passaggio alla chiave segreta (una volta sola)**: le installazioni fatte prima di questo cambio sono firmate con `debug.keystore` e Android non installa sopra un APK con una firma diversa. **Prima disinstalla UsageAI, poi installa** `UsageAI.apk` dalla release [Ultima build](../../releases/tag/ultima-build); installarlo sopra non funziona. Impostazioni e credenziali vanno reinserite; da lì in poi gli aggiornamenti arrivano dall'app. Le versioni 2.5 e precedenti non hanno ancora l'aggiornamento dall'app, quindi non avvisano: il passaggio va fatto a mano. Le versioni con l'aggiornamento dall'app ma firmate con la chiave vecchia se ne accorgono e, invece di provare l'aggiornamento, spiegano gli stessi passi.

## Aggiornare le app

- **Android**: all'apertura e una volta al giorno l'app legge `update-android.json` dalla release «Ultima build». Se c'è una versione più nuova arriva **una notifica per versione** (canale «Aggiornamenti»); in fondo alla schermata principale, sezione «Aggiornamenti», vedi la versione installata e quella disponibile, e il pulsante «Controlla aggiornamenti». All'apertura, una versione nuova mai vista apre una volta la finestra di aggiornamento. Premendo «Installa» l'app scarica l'APK, controlla che lo **SHA-256** sia quello pubblicato e che la **firma** sia uguale a quella dell'app installata, poi Android chiede conferma (se l'app nel frattempo è finita in background, la conferma arriva come notifica). Un APK scaricato male, diverso da quello pubblicato o firmato con un'altra chiave viene rifiutato. Finché la chiave di firma resta segreta, questo protegge anche da un APK costruito ad arte. La prima volta Android chiede di consentire a UsageAI l'installazione di app sconosciute. Dati e credenziali restano. L'installazione parte solo da un pulsante nell'app, mai da sola.
- **Windows**: all'avvio e ogni 24 ore l'app legge `update-windows.json`. Se c'è un exe più nuovo ricevi una notifica e nel menu dell'icona compare **«Nuova versione disponibile (build N): scarica»**, che apre il download. Chiudi UsageAI e sostituisci il vecchio `UsageAI.exe` nello stesso posto (così l'avvio automatico e il collegamento a Claude Code continuano a funzionare).
- Ogni build di GitHub Actions ha un numero che cresce da solo: su Android il `versionCode` è 1000 + numero della build, su Windows il numero della build è dentro l'exe. Solo dai push su `main` la release riceve l'APK o l'exe con il numero nel nome (`UsageAI-1057.apk`, `UsageAI-57.exe`, tenuti gli ultimi 3), poi il file JSON che li indica, poi le copie con il nome fisso `UsageAI.apk` e `UsageAI.exe` per lo scaricamento a mano. Su `main` un build già partito non viene annullato da un push nuovo, e la pubblicazione si ferma se il numero non è più alto di quello già pubblicato.
- Per lo sviluppo: le build locali hanno `versionCode` 7 (`assembleDebug` è firmata con `debug.keystore`, `assembleRelease` esce senza firma) e non si installano sopra quelle di GitHub senza disinstallare; l'exe avviato con `python main.py` non avvisa mai.

## Come prendere le credenziali

Ogni servizio ha le istruzioni anche dentro l'app (Windows: Impostazioni → scheda del servizio; Android: pulsante «Incolla»). In breve, da Chrome o Edge sul PC, già loggato:

- **Claude**: claude.ai → `F12` → Application → Cookies → `https://claude.ai` → valore di `sessionKey`.
- **ChatGPT/Codex**: su Android il modo più semplice è **«Codice»**: l'app mostra un codice, apri la pagina di OpenAI, accedi e lo inserisci. Va abilitato una volta in ChatGPT → Impostazioni → Sicurezza («accesso con codice dispositivo per Codex»). In alternativa: chatgpt.com → `F12` → Network → ricarica → clicca una richiesta a chatgpt.com → Request Headers → tutto il valore di `cookie`. Su Windows non serve se usi la CLI di Codex: UsageAI chiede i limiti a `codex app-server` (il token resta alla CLI, che lo rinnova da sola); se non parte, legge `%USERPROFILE%\.codex\auth.json`.
- **Gemini**: gemini.google.com/usage → `F12` → Network → ricarica → richiesta «usage» → tutto il valore di `cookie`. Google rinnova spesso questi cookie: quando l'app segnala l'accesso scaduto, ricopiali.
- **Cursor**: cursor.com/dashboard → `F12` → Application → Cookies → `https://cursor.com` → valore di `WorkosCursorSessionToken`.
- **Copilot**: installa GitHub CLI, `gh auth login`, poi `gh auth token` e incolla il token.
- **Perplexity**: www.perplexity.ai → `F12` → Application → Cookies → valore di `__Secure-authjs.session-token` (o `__Secure-next-auth.session-token`). L'app prova da sola i nomi possibili.
- **Grok**: non serve su Windows se usi la CLI ufficiale (`grok login`, legge `%USERPROFILE%\.grok\auth.json`). Su Android usa **«Codice»** (accesso dal browser del telefono, senza PC) oppure incolla il valore di `key` da quel file.
- **Kimi Code**: crea una chiave API nella console di Kimi Code (kimi.com/code) e incollala. Su Windows non serve se usi la CLI di Kimi Code (legge `%USERPROFILE%\.kimi-code\credentials\kimi-code.json`; se il login è scaduto apri Kimi Code).
- **Mistral**: admin.mistral.ai/subscription → `F12` → Network → ricarica → richiesta «subscription» → tutto il valore di `cookie` (deve contenere `ory_session_…`).
- **OpenRouter**: crea una chiave su openrouter.ai/settings/keys. Per avere un avviso utile dalle un limite di spesa (giornaliero, settimanale o mensile).

## Claude Code: limiti dalla barra di stato (solo Windows)

Se usi [Claude Code](https://code.claude.com/docs/en/statusline), UsageAI può leggere i limiti di Claude (sessione 5 ore e settimana) dalla sua barra di stato: si aggiornano a ogni messaggio, senza aspettare il controllo, e restano visibili anche quando il `sessionKey` scade (con la nota «solo mentre usi Claude Code»). Il `sessionKey` resta la fonte principale.

- **Collegare**: Impostazioni → scheda Claude → «Collega a Claude Code». UsageAI salva la barra di stato che avevi, fa una copia di sicurezza di `~/.claude/settings.json` (`settings.json.usageai-AAAAMMGG-HHMMSS.bak`), copia in `%APPDATA%\UsageAI\barra-<build>` un piccolo exe solo per la barra (`usageai-barra.exe`, senza interfaccia: parte in pochi decimi di secondo) e lo registra come comando della barra. La barra di prima continua a essere mostrata: UsageAI la esegue e ne stampa l'output; se prima non ne avevi una, mostra «UsageAI · 5 ore 23% · settimana 41%».
- **Scollegare**: «Scollega» rimette la barra di stato di prima, identica (o la toglie, se prima non c'era).
- `settings.json` viene modificato solo quando premi uno dei due pulsanti. Se non è un JSON valido, o se la barra attuale non è quella di UsageAI, non viene toccato.
- **Cosa viene salvato**: solo le percentuali e gli orari di reset, in `%APPDATA%\UsageAI\claude-statusline.jsonl` (poche centinaia di righe, le più vecchie si cancellano). Niente cartelle, sessioni o altro dal JSON di Claude Code.
- **Non usa il login di Claude Code**: legge solo il JSON che Claude Code passa alla barra di stato, mai `~/.claude/.credentials.json` né i token OAuth (le condizioni di Anthropic non ne permettono l'uso fuori dalle sue app).
- Spostare, rinominare (es. `UsageAI-2.5.exe`) o aggiornare `UsageAI.exe` non rompe la barra: Claude Code usa la copia in `%APPDATA%\UsageAI\barra-<build>`, che resta quella della versione con cui hai collegato. **Dopo un aggiornamento premi di nuovo «Collega»** per passare all'exe della barra della nuova versione (la copia vecchia viene tolta). Se hai fatto puntare a mano la barra di un progetto (`.claude/settings.json` del progetto) alla copia vecchia, aggiorna anche quel percorso. **Non cancellare la cartella `%APPDATA%\UsageAI`** senza aver premuto prima «Scollega», altrimenti la barra di stato di Claude Code resta vuota.
- Il comando deve funzionare sia in Git Bash sia in PowerShell, quindi senza virgolette: se il percorso di `%APPDATA%` contiene spazi o lettere accentate (es. nome utente «Lorenzo M»), UsageAI usa il nome corto di Windows (8.3, es. `C:/Users/LORENZ~1/…`) o `~/AppData/…`; se nessuno dei due va, «Collega» lo dice e non cambia nulla.
- Se «Scollega» non trova la barra salvata (`%APPDATA%\UsageAI\statusline-originale.json`), non tocca `settings.json` e indica l'ultima copia di sicurezza da ripristinare a mano.
- Se la barra di prima si aggiornava a tempo (`refreshInterval`), con UsageAI lo fa al massimo ogni 30 secondi.
- Claude Code usa la barra con questa precedenza: impostazioni gestite dall'organizzazione, poi `.claude/settings.local.json` e `.claude/settings.json` del progetto, poi `~/.claude/settings.json` (quella che cambia UsageAI). Se una delle prime ha una barra propria, vince quella. La barra resta vuota anche nelle cartelle non ancora considerate attendibili da Claude Code o con `disableAllHooks`.

## Registro diagnostico

Quando un servizio smette di funzionare («Risposta di … cambiata», «Accesso scaduto»), il registro dice cosa è successo
nelle ultime 200 richieste, una riga per richiesta (le più vecchie escono; su Android le richieste uguali di seguito,
come l'attesa di un accesso con codice, diventano una riga sola con «(×N)»):
`2026-11-30 10:15:30 · claude · accesso negato · HTTP 401 · claude.ai/api/organizations · {"error":"invalid <rimosso>"}`.

- **Contiene**: ora, servizio, esito (ok, accesso negato, troppe richieste, errore del servizio, risposta inattesa,
  errore di rete), codice HTTP, indirizzo senza parametri e, solo per le risposte di errore, i primi 300 caratteri
  della risposta. Le risposte riuscite (2xx) non hanno estratto, perché contengono i dati dell'account.
- **Non contiene**: password, cookie, token, `sessionKey`, chiavi API, intestazioni (`Authorization`, `Cookie`),
  parametri degli indirizzi, email, nomi, immagini del profilo e identificativi dell'account. La risposta viene
  mascherata **prima** di essere tagliata (al massimo i primi 16 KB): token e chiavi diventano `<rimosso>`, nomi e
  identificativi `<id>`, le email `utente@example.com`. Per un errore di rete c'è solo il tipo di errore. Restano
  fuori dalla mascheratura solo forme rare (token corti senza un prefisso noto, nomi nel testo libero): prima di
  mandarlo, dagli comunque un'occhiata.
- **Android**: schermata principale → «Diagnosi» → «Copia log» copia il registro con la versione dell'app e di Android,
  pronto da incollare in una chat o in una segnalazione; «Cancella» lo svuota. Il file resta nella memoria privata
  dell'app ed è escluso dal backup e dal passaggio a un telefono nuovo.
- **Windows**: menu dell'icona → «Apri il registro» apre `%APPDATA%\UsageAI\diagnosi.log` nell'editor di testo;
  «Cancella il registro» lo svuota.
- Il registro non esce mai dal dispositivo da solo: lo mandi tu, se vuoi.

## Limiti da conoscere

- **Nessuno di questi indirizzi è un'API documentata** dai produttori: sono quelli che usano le loro pagine web. Se cambiano, un servizio smette di leggere i dati finché non si aggiorna il suo file (Windows: `windows/usageai/providers/`; Android: `Services.kt` e `Parsers.kt`). Gli altri continuano a funzionare.
- Gemini è il più fragile: usa una query interna con una firma che Google può cambiare in qualsiasi momento.
- Mistral legge i budget dalla pagina web dell'abbonamento (non da un'API): è la seconda più fragile dopo Gemini.
- OpenRouter usa l'API ufficiale e documentata. Gli orari di reset dei limiti della chiave sono calcolati (mezzanotte UTC, lunedì per i settimanali, il primo del mese per i mensili).
- Grok legge solo i crediti di SuperGrok tramite il login della CLI (o «Codice», che usa lo stesso accesso); i limiti dell'app grok.com non sono ancora coperti.
- «Codice» per Codex e Grok usa gli identificativi client delle CLI ufficiali: i produttori potrebbero cambiarli o limitarli. Per questo restano anche gli altri modi di accesso.
- Le righe come «Crediti ChatGPT», «Reset dei limiti disponibili» o «Credito extra» sono solo informative: niente percentuale e niente avvisi.
- Copilot: l'API `copilot_internal` non è garantito che accetti ogni tipo di token; il token di GitHub CLI è quello più probabile. Se ricevi «token non accettato», dimmelo.
- Le credenziali danno accesso ai tuoi account: restano sul dispositivo e vengono mandate solo al sito del rispettivo servizio.

## Aggiungere un servizio

- Windows: un file in `windows/usageai/providers/` con `parse()` e una classe `Provider`, registrata in `providers/__init__.py`.
- Android: un `object` in `Services.kt`, la lettura della risposta in `Parsers.kt`, il nome in `PROVIDER_NAMES` (`UsageLogic.kt`).
- I test con risposte d'esempio stanno in `windows/tests/test_providers.py` e `android/app/src/test/.../UsageLogicTest.kt`.
- Le risposte d'esempio condivise dalle due app stanno in `fixtures/`. Per registrarne di vere dal browser (con Proxelar) e pulirle da token e cookie: [docs/registrare-risposte.md](docs/registrare-risposte.md).

Gli indirizzi e i formati delle risposte sono stati ricavati dal progetto open source [CodexBar](https://github.com/steipete/CodexBar) (licenza MIT), che fa la stessa cosa su macOS. I formati di Codex (limiti aggiuntivi, crediti, spesa, `app-server`, accesso con codice) vengono dal codice di [Codex CLI](https://github.com/openai/codex) (Apache-2.0), quelli di Kimi da [Kimi Code](https://github.com/MoonshotAI/kimi-code) (MIT), l'accesso con codice di Grok dalla CLI di Grok (Apache-2.0). Nessun codice copiato: solo i nomi dei campi e i passi delle chiamate.

## Sviluppo

**Windows** (Python 3.12)
```
cd windows
pip install -r requirements.txt pytest
python -m pytest -q tests
python main.py
```

**Android** (JDK 17, Android SDK)
```
cd android
gradle testDebugUnitTest assembleDebug
```

La logica (soglie, ritmo, lettura delle risposte) è la stessa nelle due app, con gli stessi test.
