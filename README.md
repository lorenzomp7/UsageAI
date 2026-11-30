# UsageAI

Ti avvisa quando superi le soglie di consumo dei tuoi abbonamenti AI, per non arrivare al reset col fiato corto.

Servizi supportati:

| Servizio | Cosa legge | Accesso su Android | Accesso su Windows |
|---|---|---|---|
| **Claude** | Sessione 5 ore, settimana, settimane per modello (anche Fable), spesa extra del mese, reset dei limiti disponibili | Login nell'app, link email o `sessionKey` | `sessionKey` |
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
| Dove la vedi | Notifiche + widget nella Home (la finestra più critica di ogni servizio, la più critica in alto) | Icona nella barra delle notifiche con la % della finestra più critica; menu con tutti i servizi |
| Ogni quanto controlla | 15 minuti (il minimo concesso da Android) | Da 1 a 60 minuti (5 di default) |
| Dove restano le credenziali | Cifrate con il Keystore di Android | Gestione credenziali di Windows |
| Costo | Gratis | Gratis |
| Widget e riquadro | Widget 2×2 ad anello, widget con più servizi, elenco di tutti i servizi, riquadro nelle Impostazioni rapide | – |

## Avvisi

Valgono per tutti i servizi. **Ogni opzione si accende e si spegne da sola** (Windows: Impostazioni → Avvisi e una scheda per servizio; Android: schermata principale):

| Interruttore | Default | Cosa spegne |
|---|---|---|
| Notifiche attive | acceso | Tutte le notifiche (i dati continuano ad aggiornarsi). Su Windows anche dal menu dell'icona |
| Controllo automatico (solo Android) | acceso | Il controllo ogni 15 minuti in background; resta «Aggiorna ora» |
| Soglie sessioni brevi | acceso | Gli avvisi sulle sessioni da 5 ore |
| Soglie periodi lunghi | acceso | Gli avvisi su settimana e mese |
| Ritmo | acceso | L'avviso «stai andando troppo veloce» |
| Previsione | acceso | L'avviso «al ritmo attuale finisci prima del reset» (periodi lunghi) |
| Giorni di uso a settimana | tutti (7) | Ritmo, previsione e quota contano solo lun-sab, lun-ven o lun-gio |
| Quota giornaliera | acceso | L'avviso sul 14,29% al giorno (con lun-ven il 20%) |
| Accesso scaduto | acceso | L'avviso quando una credenziale scade |
| Avviso di reset | spento | L'avviso «di nuovo disponibile» quando una finestra quasi esaurita si azzera |
| Quota non usata | spento | L'avviso «ancora 65% da usare» quando una finestra sta per azzerarsi con molta quota libera |
| Ore di silenzio | spento | Di notte (23-7 di default) le notifiche non critiche aspettano la fine e arrivano in un solo riassunto |
| Controlla <servizio> | acceso se configurato | Un singolo servizio; la credenziale resta salvata |
| Avvia con Windows (solo Windows) | spento | L'avvio automatico |

Come funzionano:

- **Soglie brevi** (sessioni fino a 12 ore, es. le 5 ore): default 80%.
- **Soglie lunghe** (settimana o mese): default 50, 75, 90%.
- Ogni soglia ti avvisa una sola volta per finestra e si riattiva al reset.
- **Ritmo**: ti avvisa se un periodo lungo va più veloce del tempo passato. Esempio: a 3 giorni su 7 il ritmo costante è il 43%; se sei al 55% con margine 10, arriva l'avviso. Vale anche per i mesi di Cursor e Copilot. Non scatta sotto il 20% per evitare falsi allarmi a inizio periodo.
- **Previsione**: per ogni finestra con un reset l'app proietta il ritmo attuale (% usata / tempo passato) fino al reset: «Al ritmo attuale arrivi al reset di ven 09:00 con circa il 78%: nessun problema» (sopra il 90%: «al limite») oppure «Al ritmo attuale finisci gio verso le 16:00, prima del reset di ven 09:00». Se il reset o la fine sono a 6 giorni o più, c'è anche la data (es. «gio 03/12»). Nel primo 10% del periodo (per le sessioni nei primi 15 minuti) non c'è previsione. Per Claude, se la risposta contiene la sua previsione (campo «pace»), si usa quella («Previsione di Claude: …») e il calcolo dell'app resta come riserva; se l'ora di esaurimento data da Claude è già passata, vale il calcolo dell'app. L'avviso vale per i periodi lunghi (non per le sessioni brevi), arriva una volta per periodo, solo se al reset arriveresti oltre il 100% più il margine del ritmo (con margine 10: oltre il 110%), e mai sotto il 20%. Previsione e ritmo non si sommano: quando arriva la previsione, il ritmo conta come già avvisato finché non torni in linea (poi si riarma); se invece il ritmo ha già avvisato quando la previsione era già calcolabile, la previsione aspetta che tu torni in linea (un avviso del ritmo nel primo 10% del periodo non la blocca). Il margine del ritmo vale anche per la previsione. Nel widget, una finestra esaurita o che finisce prima del reset mostra sempre la previsione («Esaurita fino a ven 17:00», «Finisci gio 16:00, prima del reset»). Widget e icona di Windows mettono per prima la finestra più critica: prima quella esaurita, poi quella che finisce prima del reset (la più vicina), poi la % più alta. Se parti forte e poi rallenti, conta il ritmo recente: 25% nelle prime 12 ore e 30% un giorno dopo danno «Al ritmo delle ultime 24 h arrivi al reset … con circa il 58%: nessun problema» e nessun avviso, mentre il ritmo medio direbbe 140%.
- **Ritmo recente**: con abbastanza dati la previsione usa il ritmo delle ultime 24 ore (per le sessioni gli ultimi 30 minuti) e lo dice: «Al ritmo delle ultime 24 h finisci sab verso le 18:50, prima del reset di lun 00:00», «Al ritmo degli ultimi 30 min…». Così un'accelerazione dopo giorni tranquilli si vede subito. Servono almeno 20 ore di dati (20 minuti per le sessioni); se mancano, per esempio dopo un reset, resta il ritmo medio del periodo («Al ritmo attuale…»). Se il PC o il telefono sono rimasti spenti (la notte, il fine settimana) il ritmo parte dall'ultima lettura prima del buco, così copre anche le ore senza uso, e la frase dice il tempo vero: «Al ritmo degli ultimi 3 giorni…». Con i giorni di uso contano solo gli aumenti nei giorni di uso e servono almeno 20 ore di uso: l'uso della domenica con lun-ven non fa scattare avvisi il lunedì, e il lunedì, finché le ore di uso dopo il fine settimana non bastano, vale il ritmo medio. Il ritmo recente vale solo per le finestre di cui si conosce la durata: per i crediti di Perplexity o Grok senza inizio del periodo non c'è previsione, come prima.
- **Riserva e deficit**: sotto ogni periodo lungo la riga «Ritmo» dice quanto sei avanti o indietro rispetto al ritmo costante e quanto puoi usare nei giorni che restano: a metà settimana al 70% «Ritmo: in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset»; al 30% «in riserva di 20%»; vicino al 50% «in linea». Nell'ultimo giorno: «puoi usare il 40,0% fino al reset». È solo un testo: l'avviso della quota di oggi resta sulla quota fissa (14,29% al giorno, con lun-ven il 20%).
- **Giorni di uso**: se non usi l'AI nel fine settimana scegli lun-ven (oppure lun-sab o lun-gio). Ritmo, previsione, quota giornaliera e budget dei periodi lunghi contano solo quei giorni, con i confini a mezzanotte locale (anche con l'ora legale). Esempio: settimana che si azzera lunedì alle 09:00, giovedì sera alle 20:00 al 70% → con lun-ven sei «in linea (ideale 69%)», con 7 giorni saresti «in deficit di 21%». Con lun-ven la quota giornaliera è 100% / 5 = 20%; per un mese contano i giorni di uso del suo calendario (dicembre 2026 lun-ven: 100% / 23 = 4,35%). Le sessioni brevi contano sempre il tempo vero.
- **Segno del ritmo sulle barre**: nelle barre del widget 3×3 e dell'app un segno verticale tratteggiato indica dove saresti usando il limite in modo uniforme; la parte della barra oltre il segno è più scura (stai consumando più in fretta della media). Esempio: settimana al 50% dopo 2 giorni su 7 → segno al 29%. Il lettore di schermo legge «ritmo costante 29%, in deficit di 21%».
- **Quota giornaliera**: un periodo lungo diviso per i suoi giorni (con i giorni di uso, solo quelli) dà quanto puoi usare al giorno: settimana = 100% / 7 = 14,29% (lun-ven: 100% / 5 = 20%), mese di 30 giorni = 3,33%. Se in un giorno di calendario (da mezzanotte) superi la quota, ricevi un avviso, una volta al giorno. L'app e il menu mostrano anche «oggi +X% su 14,3% al giorno». Il conteggio di oggi parte dall'ultimo valore visto ieri; dopo un reset riparte da zero.
- Se un servizio non risponde, gli altri vengono controllati lo stesso. Se l'accesso a un servizio scade, ricevi una sola notifica.
- **Avviso di reset** (spento di default): quando una finestra che era almeno all'80% si azzera (calo di almeno 30 punti) ricevi «Claude · Sessione 5 ore: di nuovo disponibile», una sola volta per reset anche se riavvii l'app. Un calo che arriva più di 5 minuti prima dell'ora del reset non conta (cambio di account, risposta difettosa), come pure un reset di più di 12 ore prima (PC spento, servizio disattivato a lungo); cambiando la credenziale di un servizio l'app dimentica solo il suo ultimo consumo (con lo stesso account gli avvisi già dati non tornano). Se il servizio azzera il consumo prima di aggiornare l'ora di reset, l'avviso arriva lo stesso; se invece lo azzera molto prima dell'ora annunciata (più di 5 minuti), l'avviso di reset non arriva.
  - **Android:** un allarme di sistema fa partire un controllo circa 1 minuto dopo l'ora del reset, così l'avviso arriva entro pochi minuti invece che fino a 15 minuti dopo. Il minuto di attesa c'è anche con il permesso «Sveglie e promemoria» (pulsante sotto l'interruttore): il permesso rende solo l'allarme puntuale, senza l'allarme può tardare di qualche minuto. Con il telefono in Doze (schermo spento e fermo a lungo) Android può rimandare il controllo o la rete, quindi l'avviso può tardare. L'allarme viene riprogrammato dopo un riavvio del telefono.
  - **Windows:** il controllo successivo parte circa 1 minuto dopo il reset invece di aspettare l'intervallo, ma mai prima di 30 secondi dal controllo precedente.
  - Valgono solo le finestre con un'ora di reset nota: per quelle senza (es. alcuni periodi senza data di rinnovo) non c'è né l'avviso di reset né il controllo anticipato.
- **Quota non usata** (spenta di default): se una settimana o un mese si azzera entro 12 ore e ti resta più del 40%, oppure una sessione di 5 ore si azzera entro 60 minuti e ti resta più del 50%, ricevi «Claude · Settimana: ancora 65% da usare» con l'ora del reset. Le quattro soglie si cambiano nelle impostazioni. Arriva una sola volta per finestra e non arriva se in quella finestra hai già ricevuto «finisci prima del reset». Su Android usa un canale a parte, «Quota non usata», senza suono.
- **Ore di silenzio** (spente di default, 23-7 in ora locale): nelle ore scelte gli avvisi non arrivano subito ma restano in coda, anche se riavvii l'app; alla fine arriva un solo riassunto («UsageAI: 3 avvisi durante le ore di silenzio») con i titoli. Passano subito solo l'accesso scaduto e l'esaurimento previsto entro 1 ora. Il riassunto arriva al primo controllo dopo la fine: su Android entro 15 minuti (di più se il telefono è in Doze), su Windows entro l'intervallo scelto. Gli avvisi in coda da più di 24 ore si scartano, come quelli di una finestra che nel frattempo si è azzerata o che hai silenziato; con le notifiche spente non si mette in coda nulla. Su Windows il fumetto ha un limite di lunghezza: un riassunto lungo si taglia con «…».
- **Pulsanti e gruppi (solo Android):** ogni avviso ha il pulsante «Aggiorna», che fa partire subito un controllo («Aggiornamento in corso»), e, se la finestra ha un'ora di reset, «Silenzia fino al reset», che toglie le notifiche di quella finestra e nasconde i suoi avvisi fino al reset successivo. Gli avvisi dello stesso servizio stanno in un gruppo con una notifica riassuntiva. Su Windows le notifiche non hanno pulsanti (limite di pystray).

## Risposte salvate (solo Windows)

Quando un servizio risponde con campi mai visti (o la prima volta), l'app ne salva una copia **già pulita** da token,
cookie, email e identificativi in `%APPDATA%\UsageAI\registrazioni` (una al giorno per indirizzo, al massimo 200 file).
Servono a leggere i campi non documentati (previsione di Claude, ricerche di Perplexity…) su dati veri. Niente esce
dal PC: la cartella si apre dal menu dell'icona («Cartella delle risposte salvate») e si spegne in Impostazioni.

## Riquadro e widget (solo Android)

- **Riquadro nelle Impostazioni rapide**: apri le Impostazioni rapide → matita (Modifica) → trascina «UsageAI» fra i riquadri attivi. Mostra la % della finestra più critica fra i servizi attivi e il nome del servizio, ad esempio «72% · Claude». Un tocco avvia un controllo e il valore si aggiorna in pochi secondi (senza connessione mostra «In attesa di rete»); la pressione lunga apre l'app. Il riquadro è acceso se una finestra ha raggiunto la sua soglia più bassa (sessioni brevi o periodi lunghi, se quelle soglie sono attive).
- **Widget «UsageAI · servizio» (2×2)**: quando lo aggiungi nella Home scegli il servizio (fra quelli configurati e accesi) e la finestra, oppure «la più critica». Mostra il servizio, la finestra, un anello colorato con la % al centro (verde sotto il 60%, arancione fino all'85%, poi rosso) e il reset sotto; un tocco aggiorna. Per cambiare servizio o finestra: pressione lunga sul widget → Modifica. Puoi aggiungerne più di uno, ad esempio uno per Claude e uno per Codex. Se il servizio viene spento o la credenziale tolta, il widget lo dice e un tocco riapre la scelta.
  - **«Il più critico fra tutti i servizi»** è la prima voce della scelta: il widget mostra sempre la finestra più critica, di qualunque servizio, e cambia servizio da solo quando un altro supera il primo. Sotto l'anello ci sono il servizio e il reset, ad esempio «Claude» e «reset tra 3h20».
- **Widget «UsageAI · più servizi» (4×1, ridimensionabile)**: da 1 a 4 servizi, ognuno con il suo disegno. Quando lo aggiungi scegli:
  - l'**aspetto**: anello, barra, numero grande o semaforo (un cerchio del colore del livello con la % sotto), sempre verde, arancione o rosso come l'anello;
  - **cosa mostrare**: i più critici scelti da UsageAI (1, 3 o 4, cambiano da soli quando un servizio supera un altro) oppure fino a 4 servizi scelti da te, nell'ordine in cui li spunti. Un servizio scelto ma poi spento dice «servizio spento», uno ancora senza controlli «nessun dato».

  Nel 4×1 i disegni stanno in fila; se lo allarghi in altezza (4×2) quattro servizi vanno su due righe. Accanto o sotto ogni disegno ci sono il servizio e quando arriva il reset («tra 3h20», «ven 09:00»). Un tocco sul widget o sul pulsante in alto a destra aggiorna, con una vibrazione breve che segue le impostazioni di vibrazione delle notifiche e «Non disturbare» (se lì è spenta, niente vibrazione: l'aggiornamento parte lo stesso). «⚠» davanti al nome indica un servizio il cui ultimo controllo non è andato a buon fine. Il testo non scende sotto circa 10 sp: se il widget è stretto sparisce prima la riga del reset, poi il nome si accorcia e, al limite, si vedono meno servizi. Ogni widget ha aspetto e servizi propri, quindi puoi metterne più di uno; per cambiarlo: pressione lunga → Modifica.
- **Widget «UsageAI · elenco» (4×3, ridimensionabile)**: tutte le finestre di tutti i servizi, dalla più critica, con %, barra, motivo («esaurita») e reset; l'elenco scorre, quindi con molti servizi non si perde nulla. In alto l'ora dell'ultimo controllo (e quanti servizi sono in errore) e il pulsante aggiorna; prima del primo controllo un tocco sull'elenco vuoto apre l'app. Un tocco su una riga apre la pagina di consumo di quel servizio. Se lo riduci sotto i 115 dp di altezza (una riga di icone, o poco più) mostra solo la finestra più critica, sempre con il pulsante aggiorna.

## Scaricare le app

Ogni push su `main` che tocca `android/` o `windows/` compila l'app corrispondente con GitHub Actions e aggiorna la release **[Ultima build](../../releases/tag/ultima-build)**. I push su `main_claude` compilano e provano le app allo stesso modo, ma non toccano la release. Se un push non fa partire la build (capita con alcuni push fatti da integrazioni), il workflow **Sentinella build** se ne accorge e la avvia da solo entro mezz'ora. Tutto gratis: le repo pubbliche non pagano i minuti di Actions.

Nota: GitHub sospende i workflow programmati (la Sentinella) dopo 60 giorni senza attività sulla repo; li riattivi dalla scheda Actions. Le build sui push restano sempre attive.

- `UsageAI.apk` → aprilo dal telefono e installalo (va consentita l'installazione da fonti sconosciute per il browser).
- `UsageAI.exe` → avvialo su Windows. SmartScreen potrebbe avvisarti perché l'exe non è firmato: «Ulteriori informazioni» → «Esegui comunque».

L'APK è firmato con una chiave di debug fissa (`android/app/debug.keystore`), così ogni nuova versione si installa sopra la precedente senza disinstallare. Passando dalla versione 1 (solo Claude) le soglie, lo stato e il login di Claude restano.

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
