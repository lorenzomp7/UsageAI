# UsageAI

🇬🇧 [Read in English](README.md)

Ti avvisa quando superi le soglie di consumo dei tuoi abbonamenti AI, per non arrivare al reset col fiato corto.

Servizi supportati:

| Servizio | Cosa legge | Accesso su Android | Accesso su Windows |
|---|---|---|---|
| **Claude** | Sessione 5 ore, settimana, settimane per modello (anche Fable), spesa extra del mese, reset dei limiti disponibili | Login nell'app, link email o `sessionKey` | `sessionKey`; in più, facoltativa, la barra di stato di Claude Code |
| **ChatGPT / Codex** | Sessione 5 ore e settimana di Codex, limiti aggiuntivi, spesa del workspace, crediti, reset disponibili | **Codice** (accesso dal browser), login nell'app o cookie | Da solo, se usi la CLI di Codex (tramite `codex app-server`); altrimenti cookie |
| **Gemini** | Sessione 5 ore e settimana del piano Google AI | Cookie (Google blocca il login nelle app); se la query interna cambia, legge la pagina dei consumi | Cookie |
| **Gemini CLI** (solo Windows) | Quote per modello della CLI (Pro, Flash, Flash Lite) | – | Spunta «Usa il login di Gemini CLI di questo PC» (spenta di default) |
| **Antigravity** (solo Windows) | Sessione 5 ore e settimana di Gemini e di Claude/GPT, dall'app Antigravity aperta | – | Spunta «Leggi le quote dall'app Antigravity aperta su questo PC» (spenta di default) |
| **Cursor** | Uso incluso del mese, pool API e Auto, spesa extra | Login nell'app o `WorkosCursorSessionToken` | `WorkosCursorSessionToken` |
| **GitHub Copilot** | Crediti AI del mese (o richieste premium), uso aggiuntivo oltre i compresi (con un avviso quando lo superi) | **Accedi con GitHub** (codice, vedi sotto) o token GitHub | **Accedi con GitHub** (codice, vedi sotto) o token GitHub |
| **OpenCode** (anche OpenCode Go) | Sessione 5 ore, settimana e mese di OpenCode Go, saldo Zen | Chiave API di OpenCode Go, login nell'app o cookie | Chiave API o cookie |
| **Amp** | Amp Free, piano Agent, crediti personali e del workspace | Token di accesso | Da solo con la CLI di Amp (`amp usage`); altrimenti token |
| **Windsurf** | Quota del giorno e della settimana, piano | Login nell'app o sessione (JSON) | Sessione (JSON) |
| **Perplexity** | Crediti del piano, acquistati e bonus, crediti in scadenza, ricerche del mese (se Perplexity le riporta) | Login nell'app (email) o cookie | Cookie / session-token |
| **Grok** (SuperGrok) | Crediti del periodo (settimana o mese), uso per prodotto (app Grok e Grok Build), saldo acquistato, reset dei limiti disponibili | **Codice** (accesso dal browser) o token della CLI di Grok | Da solo, se usi la CLI di Grok; altrimenti token |
| **Mistral** | Budget API incluso e Vibe del mese | Login nell'app (email) o cookie | Cookie di admin.mistral.ai |
| **OpenRouter** | Limite di spesa della chiave, credito prepagato | Chiave API | Chiave API |
| **Kimi Code** | Settimana, finestre brevi (es. 5 ore), spesa extra del mese e credito extra | Chiave API di Kimi Code | Da solo, se usi la CLI di Kimi Code; altrimenti chiave API |
| **z.ai** (GLM Coding Plan) | Sessione 5 ore, settimana e strumenti MCP del Coding Plan | Chiave API («cn:» davanti per bigmodel.cn) | Chiave API |
| **DeepSeek** | Saldo prepagato (ricaricato e omaggio) | Chiave API | Chiave API |
| **Moonshot (API)** | Saldo prepagato della piattaforma API (contanti, buoni, debito) | Chiave API («cn:» davanti per moonshot.cn) | Chiave API |
| **xAI (API)** | Saldo prepagato della piattaforma API di xAI (non Grok) | Team ID e chiave di gestione | Team ID e chiave di gestione |
| **DeepInfra** | Saldo prepagato, importo da pagare, sospensione | Chiave API | Chiave API |
| **fal** | Saldo dei crediti | Chiave API (con la lettura della fatturazione) | Chiave API (con la lettura della fatturazione) |

La chat normale di ChatGPT non ha un contatore di consumo: di OpenAI si leggono solo i limiti di Codex.

Ci sono due app che fanno la stessa cosa:

| | Android (`android/`) | Windows (`windows/`) |
|---|---|---|
| Dove la vedi | Notifiche + widget nella Home (la finestra più critica di ogni servizio, la più critica in alto) | Icona nella barra delle notifiche con la % della finestra più critica; menu con tutti i servizi |
| Ogni quanto controlla | 15 minuti (il minimo concesso da Android) | Da 1 a 60 minuti (5 di default), oppure adattivo (2-30) |
| Dove restano le credenziali | Cifrate con il Keystore di Android (non passano a un telefono nuovo: lì vanno reinserite) | Gestione credenziali di Windows |
| Più account | Fino a 3 per servizio (pulsante «Aggiungi account») | Fino a 3 per servizio (scheda «Account») |
| Costo | Gratis | Gratis |
| Storico | 30 giorni con il grafico del periodo (pulsante «Storico» di ogni servizio) | 30 giorni con il grafico (menu «Storico…») |
| Widget e riquadro | Widget 2×2 ad anello (un servizio, un account o il più critico), widget con più servizi, widget «previsione», elenco di tutti i servizi, riquadro nelle Impostazioni rapide | – |
| Barra di stato e automazioni | Notifica fissa con barra (Live Update su Android 16), % accanto all'orologio per 1-3 servizi, Tasker e Automate | – |
| Orologio | Riquadro e complicazione «UsageAI» per Wear OS con i servizi più critici (dati dal telefono) | – |

## Avvisi

Valgono per tutti i servizi. **Ogni opzione si accende e si spegne da sola** (Windows: Impostazioni → Avvisi e una scheda per servizio; Android: schermata principale):

| Interruttore | Default | Cosa spegne |
|---|---|---|
| Notifiche attive | acceso | Tutte le notifiche (i dati continuano ad aggiornarsi). Su Windows anche dal menu dell'icona |
| Controllo automatico (solo Android) | acceso | Il controllo ogni 15 minuti in background; resta «Aggiorna ora» |
| Notifica fissa (solo Android) | spento | La notifica in corso con la barra quando una sessione supera la soglia (80% di default) |
| Percentuali nella barra di stato (solo Android) | spento | Le piccole icone con la % accanto all'orologio, per 1-3 servizi |
| Tasker e Automate (solo Android) | spento | I valori mandati a Tasker e Automate a ogni controllo e la condizione «servizio oltre X%» |
| Proteggi le credenziali (solo Android) | spento | Impronta o PIN prima di «Incolla», «Cancella», «Accedi» e «Codice» |
| Orologio Wear OS (solo Android) | spento | L'invio dei 3 servizi più critici all'orologio a ogni controllo |
| Soglie sessioni brevi | acceso | Gli avvisi sulle sessioni da 5 ore |
| Soglie periodi lunghi | acceso | Gli avvisi su settimana e mese |
| Ritmo | acceso | L'avviso «stai andando troppo veloce» |
| Previsione | acceso | L'avviso «al ritmo attuale finisci prima del reset» (periodi lunghi) |
| Giorni di uso a settimana | tutti (7) | Ritmo, previsione e quota contano solo lun-sab, lun-ven o lun-gio |
| Quota giornaliera | acceso | L'avviso sul 14,29% al giorno (con lun-ven il 20%) |
| Accesso scaduto | acceso | L'avviso quando una credenziale scade |
| Crediti in scadenza | spento | L'avviso 3 giorni prima che scadano crediti di Perplexity o il primo reset dei limiti di Codex o di Grok |
| Saldo prepagato basso | sotto 5 | La riga «Saldo» dei servizi prepagati diventa arancione (su Windows con «⚠») sotto questa cifra, nella valuta del saldo |
| Avviso di reset | spento | L'avviso «di nuovo disponibile» quando una finestra quasi esaurita si azzera |
| Stato dei servizi | acceso | Il pallino giallo o rosso accanto a Claude, ChatGPT/Codex, Cursor, Copilot e Gemini |
| Disservizi gravi | spento | La notifica quando inizia un disservizio grave (nelle ore di silenzio aspetta la fine, e arriva solo se è ancora in corso) |
| Quota non usata | spento | L'avviso «ancora 65% da usare» quando una finestra sta per azzerarsi con molta quota libera |
| Riserva settimanale | nessuna | Una parte dei periodi lunghi (10, 20 o 30%) tenuta per le emergenze: avviso 5 punti prima e quando ci entri |
| Molto spazio nella sessione | spento | L'avviso «molto spazio» a metà di una sessione breve usata meno del 15% |
| Riepilogo del lunedì | acceso | Il lunedì dalle 8 (o alla fine delle ore di silenzio, se le coprono) una notifica con la settimana passata: picco, fine e giorni sopra la quota |
| Ore di silenzio | spento | Di notte (23-7 di default) le notifiche non critiche aspettano la fine e arrivano in un solo riassunto |
| Controlla <servizio> | acceso se configurato | Un singolo servizio; la credenziale resta salvata |
| Avvia con Windows (solo Windows) | spento | L'avvio automatico |
| Icona nella barra (solo Windows) | numero | Il numero è la % della **finestra più critica** (prima l'esaurita, poi quella che finisce prima del reset, poi la più alta), il colore viene dalla finestra **più consumata** (arancione dal 60%, rosso dall'85%). Le due barrette mostrano la sessione sopra e il periodo lungo (settimana o mese) sotto, con una scala propria: verde sotto il 50%, arancione dal 50%, rosso dall'80% |
| Costo stimato (solo Windows) | acceso | La stima in € dai log locali di Claude Code e Codex e la riga nel menu |
| Controllo adattivo (solo Windows) | spento | L'intervallo che cambia da solo fra 2 e 30 minuti secondo l'uso (vedi sotto) |
| Server locale (solo Windows) | spento | I valori in JSON su `http://127.0.0.1:8787/usage`, solo per i programmi di questo PC |
| Riquadro sempre in primo piano (solo Windows) | spento | Il piccolo riquadro con le 3 finestre più critiche, sopra alle altre finestre (si accende dal menu dell'icona) |

Come funzionano:

- **Soglie brevi** (sessioni fino a 12 ore, es. le 5 ore): default 80%.
- **Soglie lunghe** (settimana o mese): default 50, 75, 90%.
- Ogni soglia ti avvisa una sola volta per finestra e si riattiva al reset.
- **Ritmo**: ti avvisa se un periodo lungo va più veloce del tempo passato. Esempio: a 3 giorni su 7 il ritmo costante è il 43%; se sei al 55% con margine 10, arriva l'avviso. Vale anche per i mesi di Cursor e Copilot. Non scatta sotto il 20% per evitare falsi allarmi a inizio periodo.
- **Previsione**: per ogni finestra con un reset l'app proietta il ritmo attuale (% usata / tempo passato) fino al reset: «Al ritmo attuale arrivi al reset di ven 09:00 con circa il 78%: nessun problema» (sopra il 90%: «al limite») oppure «Al ritmo attuale finisci gio verso le 16:00, prima del reset di ven 09:00». Se il reset o la fine sono a 6 giorni o più, c'è anche la data (es. «gio 03/12»). Nel primo 10% del periodo (per le sessioni nei primi 15 minuti) non c'è previsione. Per Claude, se la risposta contiene la sua previsione (campo «pace»), si usa quella («Previsione di Claude: …») e il calcolo dell'app resta come riserva; se l'ora di esaurimento data da Claude è già passata, vale il calcolo dell'app. L'avviso vale per i periodi lunghi (non per le sessioni brevi), arriva una volta per periodo, solo se al reset arriveresti oltre il 100% più il margine del ritmo (con margine 10: oltre il 110%), e mai sotto il 20%. Previsione e ritmo non si sommano: quando arriva la previsione, il ritmo conta come già avvisato finché non torni in linea (poi si riarma); se invece il ritmo ha già avvisato quando la previsione era già calcolabile, la previsione aspetta che tu torni in linea (un avviso del ritmo nel primo 10% del periodo non la blocca). Il margine del ritmo vale anche per la previsione. Nel widget, una finestra esaurita o che finisce prima del reset mostra sempre la previsione («Esaurita fino a ven 17:00», «Finisci gio 16:00, prima del reset»). Widget e icona di Windows mettono per prima la finestra più critica: prima quella esaurita, poi quella che finisce prima del reset (la più vicina), poi la % più alta. Se parti forte e poi rallenti, conta il ritmo recente: 25% nelle prime 12 ore e 30% un giorno dopo danno «Al ritmo delle ultime 24 h arrivi al reset … con circa il 58%: nessun problema» e nessun avviso, mentre il ritmo medio direbbe 140%.
- **Ritmo recente**: con abbastanza dati la previsione usa il ritmo delle ultime 24 ore (per le sessioni gli ultimi 30 minuti) e lo dice: «Al ritmo delle ultime 24 h finisci sab verso le 18:50, prima del reset di lun 00:00», «Al ritmo degli ultimi 30 min…». Così un'accelerazione dopo giorni tranquilli si vede subito. Servono almeno 20 ore di dati (20 minuti per le sessioni); se mancano, per esempio dopo un reset, resta il ritmo medio del periodo («Al ritmo attuale…»). Se il PC o il telefono sono rimasti spenti (la notte, il fine settimana) il ritmo parte dall'ultima lettura prima del buco, così copre anche le ore senza uso, e la frase dice il tempo vero: «Al ritmo degli ultimi 3 giorni…». Con i giorni di uso contano solo gli aumenti nei giorni di uso e servono almeno 20 ore di uso: l'uso della domenica con lun-ven non fa scattare avvisi il lunedì, e il lunedì, finché le ore di uso dopo il fine settimana non bastano, vale il ritmo medio. Il ritmo recente vale solo per le finestre di cui si conosce la durata: per i crediti di Perplexity o Grok senza inizio del periodo non c'è previsione, come prima.
- **Intervallo della previsione**: per i periodi lunghi, con almeno 14 giorni di storico (mod. 21), sotto la previsione c'è «Intervallo probabile al reset: tra il 70% e il 95%». Ogni giorno passato con dati (ultimi 30) è uno scenario: dal momento attuale al reset si sommano, ora per ora, gli aumenti che hai avuto quel giorno nelle stesse ore (con i giorni di uso contano solo quelli); un giorno conta se le misure ne coprono almeno 12 ore, l'aumento di un buco di più di 2 ore (PC o telefono spenti) si divide sulle ore del buco e dopo un calo difettoso (60 → 0 → 60) conta solo quanto si supera il massimo già raggiunto; i due numeri sono il 10° e il 90° percentile. Si calcola a ogni controllo, non quando apri la schermata; nel menu di Windows è sotto la previsione.
- **Riserva e deficit**: sotto ogni periodo lungo la riga «Ritmo» dice quanto sei avanti o indietro rispetto al ritmo costante e quanto puoi usare nei giorni che restano: a metà settimana al 70% «Ritmo: in deficit di 20% (ideale 50%) · puoi usare l'8,6% al giorno fino al reset»; al 30% «in riserva di 20%»; vicino al 50% «in linea». Nell'ultimo giorno: «puoi usare il 40,0% fino al reset». È solo un testo: l'avviso della quota di oggi resta sulla quota fissa (14,29% al giorno, con lun-ven il 20%).
- **Giorni di uso**: se non usi l'AI nel fine settimana scegli lun-ven (oppure lun-sab o lun-gio). Ritmo, previsione, quota giornaliera e budget dei periodi lunghi contano solo quei giorni, con i confini a mezzanotte locale (anche con l'ora legale). Esempio: settimana che si azzera lunedì alle 09:00, giovedì sera alle 20:00 al 70% → con lun-ven sei «in linea (ideale 69%)», con 7 giorni saresti «in deficit di 21%». Con lun-ven la quota giornaliera è 100% / 5 = 20%; per un mese contano i giorni di uso del suo calendario (dicembre 2026 lun-ven: 100% / 23 = 4,35%). Le sessioni brevi contano sempre il tempo vero.
- **Segno del ritmo sulle barre**: nelle barre del widget 3×3 e dell'app un segno verticale tratteggiato indica dove saresti usando il limite in modo uniforme; la parte della barra oltre il segno è più scura (stai consumando più in fretta della media). Esempio: settimana al 50% dopo 2 giorni su 7 → segno al 29%. Il lettore di schermo legge «ritmo costante 29%, in deficit di 21%».
- **Quota giornaliera**: un periodo lungo diviso per i suoi giorni (con i giorni di uso, solo quelli) dà quanto puoi usare al giorno: settimana = 100% / 7 = 14,29% (lun-ven: 100% / 5 = 20%), mese di 30 giorni = 3,33%. Se in un giorno di calendario (da mezzanotte) superi la quota, ricevi un avviso, una volta al giorno. L'app e il menu mostrano anche «oggi +X% su 14,3% al giorno». Il conteggio di oggi parte dall'ultimo valore visto ieri; dopo un reset riparte da zero.
- Se un servizio non risponde, gli altri vengono controllati lo stesso. Se l'accesso a un servizio scade, ricevi una sola notifica.
- **Dato fermo**: se un servizio è in errore da più di due controlli (su Android 30 minuti; su Windows due volte l'intervallo, almeno 10 minuti), le sue righe mostrano ancora l'ultimo dato letto e dicono da quanto è fermo: «dato di 45 min fa», «dato di 2 h fa», oltre due giorni «dato del 28/11 14:05». Nell'app è una riga grigia sotto la finestra, nel widget 3×3 sta davanti al sottotitolo, nel menu di Windows in fondo alla riga («Settimana: 63% · reset … (dato di 2 h fa)»). Quando il servizio torna a rispondere sparisce.
- **Prossimi reset**: i reset dei prossimi 7 giorni di tutti i servizi, in ordine di ora e raggruppati per giorno («Oggi», «Domani», «mer 03/12»), con righe come «15:00 · Claude · Sessione 5 ore (82%)» (al massimo 20). Su Android è una sezione sotto i servizi, su Windows il sottomenu «Prossimi reset» (vuoto: «Nessun reset nei prossimi 7 giorni»). Le righe solo informative non ci sono.
- **Crediti in scadenza** (spento di default): quando dei crediti di Perplexity scadono entro 3 giorni (72 ore) ricevi «Perplexity: crediti in scadenza» con «4,20 $ scadono il 05/12 (tra 2 g 5 h). Usali prima che scadano.», una sola volta per scadenza anche se riavvii l'app. La riga «Crediti in scadenza» resta comunque visibile nell'app e nel menu.
- **Saldo prepagato basso** (DeepSeek): la riga «Saldo: 4,20 $» diventa arancione su Android e ha «⚠» davanti nel menu di Windows quando il saldo scende sotto la soglia (default 5, nella valuta del saldo: dollari o yuan). È solo un colore: nessuna notifica.
- **Copilot oltre i compresi**: quando i crediti AI usati superano quelli compresi nel piano arriva una volta «Copilot: oltre i crediti compresi» (per account, di nuovo il mese dopo). Nessun interruttore: basta «Notifiche attive»; nelle ore di silenzio aspetta la fine. Cambiare la credenziale di Copilot (incollare un token, anche lo stesso, o rifare «Accedi con GitHub») o spegnere e riaccendere Copilot conta come un account nuovo: se è già oltre i compresi l'avviso arriva un'altra volta, una sola. L'app non sa da quale account viene un token, e un avviso in più è meglio di uno perso.
- **Avviso di reset** (spento di default): quando una finestra che era almeno all'80% si azzera (calo di almeno 30 punti) ricevi «Claude · Sessione 5 ore: di nuovo disponibile», una sola volta per reset anche se riavvii l'app. Un calo che arriva più di 5 minuti prima dell'ora del reset non conta (cambio di account, risposta difettosa), come pure un reset di più di 12 ore prima (PC spento, servizio disattivato a lungo); cambiando la credenziale di un servizio l'app dimentica solo il suo ultimo consumo (con lo stesso account gli avvisi già dati non tornano). Se il servizio azzera il consumo prima di aggiornare l'ora di reset, l'avviso arriva lo stesso; se invece lo azzera molto prima dell'ora annunciata (più di 5 minuti), l'avviso di reset non arriva. Un calo di almeno 30 punti prima dell'ora del reset all'inizio si ignora (risposta difettosa, per esempio 0% per un momento); se dura più di 60 minuti, con letture a non più di 30 minuti l'una dall'altra, è vero (cambio di piano a metà periodo) e la finestra riparte come nuova: soglie sopra il valore attuale, ritmo, previsione e quota non usata tornano ad avvisare. Nell'ultima ora prima del reset invece il calo non si accetta mai, così resta l'avviso di reset.
  - **Android:** un allarme di sistema fa partire un controllo circa 1 minuto dopo l'ora del reset, così l'avviso arriva entro pochi minuti invece che fino a 15 minuti dopo. Il minuto di attesa c'è anche con il permesso «Sveglie e promemoria» (pulsante sotto l'interruttore): il permesso rende solo l'allarme puntuale, senza l'allarme può tardare di qualche minuto. Con il telefono in Doze (schermo spento e fermo a lungo) Android può rimandare il controllo o la rete, quindi l'avviso può tardare. L'allarme viene riprogrammato dopo un riavvio del telefono.
  - **Windows:** il controllo successivo parte circa 1 minuto dopo il reset invece di aspettare l'intervallo, ma mai prima di 30 secondi dal controllo precedente.
  - Valgono solo le finestre con un'ora di reset nota: per quelle senza (es. alcuni periodi senza data di rinnovo) non c'è né l'avviso di reset né il controllo anticipato.
- **Quota non usata** (spenta di default): se una settimana o un mese si azzera entro 12 ore e ti resta più del 40%, oppure una sessione di 5 ore si azzera entro 60 minuti e ti resta più del 50%, ricevi «Claude · Settimana: ancora 65% da usare» con l'ora del reset. Le quattro soglie si cambiano nelle impostazioni. Arriva una sola volta per finestra e non arriva se in quella finestra hai già ricevuto «finisci prima del reset» né se, al ritmo attuale, la finestra finisce prima del reset (previsione dell'app o del servizio). Su Android usa un canale a parte, «Quota non usata», senza suono.
- **Riserva settimanale** (nessuna di default): scegli 10, 20 o 30% e vale per tutti i periodi lunghi (settimana e mese) di tutti i servizi. Con il 20% ricevi «Claude · Settimana: 5% prima della riserva» quando arrivi al 75% e «Claude · Settimana: sei nella riserva» all'80%, una sola volta per periodo (chi salta dal 70 all'85% riceve solo il secondo). Cambiare la riserva a metà periodo riarma gli avvisi; anche un calo vero sotto le due soglie li riarma (un calo sospetto ancora in corso no). Nell'app la barra ha la parte tenuta da parte tratteggiata e sotto c'è «Riserva 20%: libera fino all'80% (ora 63%)»; nel menu di Windows la stessa riga.
- **Molto spazio nella sessione** (spento di default): a metà di una sessione breve (es. dopo 2 ore e mezza su 5) usata meno del 15% ricevi «Claude · Sessione 5 ore: molto spazio» con «Solo il 10% usato e mancano 2 h 10 min al reset.», una volta per sessione (anche per Gemini e Kimi, che a ogni controllo danno un reset un po' diverso). Non arriva mai nelle ore di silenzio né durante un calo sospetto (lo 0% di una risposta difettosa) e non resta in coda. Su Android usa il canale «Riepiloghi e suggerimenti», senza suono.
- **Riepilogo del lunedì** (acceso di default): il lunedì dalle 8 arriva «UsageAI: la tua settimana» con una parte per ogni periodo lungo che ha misure nello storico della settimana passata (da lunedì a lunedì), per esempio «Claude · Settimana: picco 92%, fine 85%, 2 giorni sopra la quota» (quota con i giorni di uso; dopo un calo difettoso conta solo quanto si supera il massimo già raggiunto). Una volta a settimana; senza dati non arriva. Se le ore di silenzio coprono le 8, arriva al primo controllo dopo la fine. Su Android usa il canale «Riepiloghi e suggerimenti», senza suono.
- **Ore di silenzio** (spente di default, 23-7 in ora locale): nelle ore scelte gli avvisi non arrivano subito ma restano in coda, anche se riavvii l'app; alla fine arriva un solo riassunto («UsageAI: 3 avvisi durante le ore di silenzio») con i titoli. Passano subito solo l'accesso scaduto e l'esaurimento previsto entro 1 ora. Il riassunto arriva al primo controllo dopo la fine: su Android entro 15 minuti (di più se il telefono è in Doze), su Windows entro l'intervallo scelto. Gli avvisi in coda da più di 24 ore si scartano, come quelli di una finestra che nel frattempo si è azzerata o che hai silenziato e i crediti in scadenza già scaduti; con le notifiche spente non si mette in coda nulla. Su Windows il fumetto ha un limite di lunghezza: un riassunto lungo si taglia con «…».
- **Pulsanti e gruppi (solo Android):** ogni avviso ha il pulsante «Aggiorna», che fa partire subito un controllo («Aggiornamento in corso»), e, se la finestra ha un'ora di reset, «Silenzia fino al reset», che toglie le notifiche di quella finestra e nasconde i suoi avvisi fino al reset successivo. Gli avvisi dello stesso servizio stanno in un gruppo con una notifica riassuntiva. Su Windows le notifiche non hanno pulsanti (limite di pystray).
- **Stato dei servizi** (acceso di default): a ogni controllo l'app legge le pagine di stato pubbliche dei servizi configurati e accesi, in parallelo e **senza credenziali né cookie**: `status.claude.com`, `status.openai.com`, `status.cursor.com` e `www.githubstatus.com` (il file `api/v2/status.json` di Statuspage.io), e per Gemini il feed degli incidenti di Google Workspace (`www.google.com/appsstatus/dashboard/incidents.json`, letto al massimo ogni 30 minuti perché pesa circa 280 KB; conta l'incidente attivo più grave che riguarda Gemini). Con un problema lieve (o una manutenzione) compare un pallino giallo, con un disservizio un pallino rosso: nell'app accanto al nome del servizio, con la riga «● Disservizio in corso: … · tocca per la pagina di stato», nel widget 3×3 davanti all'etichetta e nel menu di Windows («Claude · ● disservizio in corso» e la voce «Stato di Claude: …»). Il tocco (o la voce del menu) apre la pagina di stato. Se una pagina di stato non risponde resta lo stato di prima; dopo 60 minuti senza letture il pallino sparisce. Le letture di stato non finiscono nel registro diagnostico e, su Android, partono dopo gli avvisi di consumo, con al massimo 8 secondi per pagina. Così un errore di lettura o un limite che non scende durante un disservizio non sembrano colpa dell'app o dell'account.
  - **Disservizi gravi** (notifica spenta di default): «Claude: disservizio in corso» quando un servizio passa a un disservizio grave, una volta sola (anche se il telefono o il PC restano fermi più di un'ora durante lo stesso disservizio). Nelle ore di silenzio aspetta: al primo controllo dopo la fine arriva solo se il disservizio è ancora in corso (uno già finito non serve). Su Android usa il canale «Stato dei servizi».

## Risposte salvate (solo Windows)

Quando un servizio risponde con campi mai visti (o la prima volta), l'app ne salva una copia **già pulita** da token,
cookie, email e identificativi in `%APPDATA%\UsageAI\registrazioni` (una al giorno per indirizzo, al massimo 200 file).
Servono a leggere i campi non documentati (previsione di Claude, ricerche di Perplexity…) su dati veri. Niente esce
dal PC: la cartella si apre dal menu dell'icona («Cartella delle risposte salvate») e si spegne in Impostazioni.

## Riquadro e widget (solo Android)

- **Riquadro nelle Impostazioni rapide**: apri le Impostazioni rapide → matita (Modifica) → trascina «UsageAI» fra i riquadri attivi. Mostra la % della finestra più critica fra i servizi attivi e il nome del servizio, ad esempio «72% · Claude». Un tocco avvia un controllo e il valore si aggiorna in pochi secondi (senza connessione mostra «In attesa di rete»); la pressione lunga apre l'app. Il riquadro è acceso se una finestra ha raggiunto la sua soglia più bassa (sessioni brevi o periodi lunghi, se quelle soglie sono attive).
- **Widget «UsageAI · servizio» (2×2)**: quando lo aggiungi nella Home scegli il servizio **o un account in più** («Claude · Lavoro») fra quelli configurati e accesi, e la finestra, oppure «la più critica»; scegliendo il servizio si vede solo l'account principale. Mostra il servizio, la finestra, un anello colorato con la % al centro (verde sotto il 60%, arancione fino all'85%, poi rosso) e il reset sotto; un tocco aggiorna. Per cambiare servizio o finestra: pressione lunga sul widget → Modifica. Puoi aggiungerne più di uno, ad esempio uno per Claude e uno per Codex. Se il servizio viene spento o la credenziale tolta, il widget lo dice e un tocco riapre la scelta.
  - **«Il più critico fra tutti i servizi»** è la prima voce della scelta: il widget mostra sempre la finestra più critica, di qualunque servizio, e cambia servizio da solo quando un altro supera il primo. Sotto l'anello ci sono il servizio e il reset, ad esempio «Claude» e «reset tra 3h20».
- **Widget «UsageAI · più servizi» (4×1, ridimensionabile)**: da 1 a 4 servizi, ognuno con il suo disegno. Quando lo aggiungi scegli:
  - l'**aspetto**: anello, barra, numero grande o semaforo (un cerchio del colore del livello con la % sotto), sempre verde, arancione o rosso come l'anello;
  - **cosa mostrare**: i più critici scelti da UsageAI (1, 3 o 4, cambiano da soli quando un servizio supera un altro) oppure fino a 4 servizi scelti da te, nell'ordine in cui li spunti. Un servizio scelto ma poi spento dice «servizio spento», uno ancora senza controlli «nessun dato».

  Nel 4×1 i disegni stanno in fila; se lo allarghi in altezza (4×2) quattro servizi vanno su due righe. Accanto o sotto ogni disegno ci sono il servizio e quando arriva il reset («tra 3h20», «ven 09:00»). Un tocco sul widget o sul pulsante in alto a destra aggiorna, con una vibrazione breve che segue le impostazioni di vibrazione delle notifiche e «Non disturbare» (se lì è spenta, niente vibrazione: l'aggiornamento parte lo stesso). «⚠» davanti al nome indica un servizio il cui ultimo controllo non è andato a buon fine. Il testo non scende sotto circa 10 sp: se il widget è stretto sparisce prima la riga del reset, poi il nome si accorcia e, al limite, si vedono meno servizi. Ogni widget ha aspetto e servizi propri, quindi puoi metterne più di uno; per cambiarlo: pressione lunga → Modifica.
- **Widget «UsageAI · elenco» (4×3, ridimensionabile)**: tutte le finestre di tutti i servizi, dalla più critica, con %, barra, motivo («esaurita») e reset; l'elenco scorre, quindi con molti servizi non si perde nulla. In alto l'ora dell'ultimo controllo (e quanti servizi sono in errore) e il pulsante aggiorna; prima del primo controllo un tocco sull'elenco vuoto apre l'app. Un tocco su una riga apre la pagina di consumo di quel servizio. Se lo riduci sotto i 115 dp di altezza (una riga di icone, o poco più) mostra solo la finestra più critica, sempre con il pulsante aggiorna.
- **Widget «UsageAI · previsione» (3×3)**: la finestra più critica di ogni servizio con la previsione e il segno del ritmo.

## Barra di stato, notifica fissa e Tasker (solo Android)

Si attivano dalla schermata principale con «Barra di stato, notifica fissa, Tasker e orologio…»; sono tutte spente di default e
si salvano con «Salva».

- **Notifica fissa**: quando una sessione breve (es. le 5 ore) arriva alla soglia (80% di default) compare una notifica
  in corso con la barra, per esempio «Claude 5 h 82% · reset tra 1 h 05». Si aggiorna a ogni controllo senza suonare
  e sparisce da sola sotto la soglia o al reset, anche senza un controllo. Se più sessioni sono sopra la soglia,
  mostra la più critica. Da Android 14 si può scorrere via: ricompare al controllo dopo.
- **Android 16**: la stessa notifica chiede di essere «promossa» (aggiornamento in tempo reale): compare in cima e
  sulla schermata di blocco, con la % nel chip della barra di stato. Il permesso (`POST_PROMOTED_NOTIFICATIONS`) non
  va chiesto, ma l'utente può togliere la promozione dalle impostazioni: in quel caso nella schermata compare il
  pulsante «Consenti gli aggiornamenti in tempo reale». Senza promozione, e prima di Android 16, resta la notifica
  normale con la barra.
- **Percentuali nella barra di stato**: per 1-3 servizi scelti, una notifica silenziosa per servizio con una piccola
  icona disegnata al volo con la % della sua finestra più critica (es. «72»; da 100 in su «100», «120»), aggiornata
  a ogni controllo. Ogni icona sparisce da sola al reset della finestra mostrata o, se nessun controllo la aggiorna
  entro 30 minuti (due intervalli), perché i dati sono vecchi; ricompare al controllo dopo. Con gli stessi dati non
  viene ridisegnata. Il canale «Percentuali nella barra di stato» è a importanza bassa e non minima: con la minima
  Android non mostra l'icona nella barra di stato. L'ordine delle icone lo decide Android e, se manca spazio, ne
  mostra meno. Spegnendo le notifiche dalla schermata principale («Salva») notifica fissa e icone spariscono subito.
- **Tasker e Automate**: a ogni controllo, per ogni finestra con percentuale, un broadcast con azione
  `io.github.lorenzomp7.usageai.UPDATE` mandato **solo** ai pacchetti di Tasker (`net.dinglisch.android.taskerm` e
  `net.dinglisch.android.tasker`) e Automate (`com.llamalab.automate`), mai alle altre app e mai con credenziali. Extra, tutti come testo:

  | Extra | Esempio |
  |---|---|
  | `service` | `claude` |
  | `service_name` | `Claude` |
  | `window` | `claude:five_hour` |
  | `window_label` | `Sessione 5 ore` |
  | `percent` | `82` (intero, per difetto sotto 100) |
  | `resets_at` | `2026-11-30T15:00:00Z` (ISO 8601 in UTC, vuoto se manca) |
  | `resets_in_min` | `65` (minuti per eccesso, 0 se il reset è passato, vuoto se manca) |

  In Tasker: profilo → Evento → Sistema → Intent ricevuto, azione `io.github.lorenzomp7.usageai.UPDATE`; nel task i
  valori sono `%service`, `%percent`, `%resets_in_min`… In Automate: blocco «Broadcast receive» con la stessa azione.
- **Condizione per Tasker**: fra i plugin di stato di Tasker c'è «UsageAI · servizio oltre X%». Si sceglie il servizio,
  la finestra (o «la più critica del servizio») e la soglia. Esempio «Claude 5 ore oltre 80%»: profilo → Stato →
  Plugin → UsageAI · servizio oltre X% → Claude, Sessione 5 ore, 80 → task che spegne l'automazione. La condizione è
  vera quando la finestra è alla soglia o oltre, falsa sotto la soglia o dopo il reset, sconosciuta se mancano i dati
  o se l'integrazione è spenta. A ogni controllo UsageAI chiede a Tasker di rivalutarla subito. Chiunque può chiedere
  la condizione a UsageAI, ma la risposta dice solo «sopra o sotto la soglia» e solo con l'integrazione accesa; arriva
  solo con un broadcast ordinato (come lo manda Tasker). La stessa condizione si valuta al massimo una volta al
  secondo (le richieste ripetute ricevono la stessa risposta) e ogni servizio al massimo 8 volte al secondo: oltre,
  la risposta è «sconosciuta».

## Scorciatoie, mini-grafico e più account

- **Scorciatoie (solo Android)**: tieni premuta l'icona di UsageAI. C'è sempre «Aggiorna ora» (avvia un controllo) e,
  dopo il primo controllo, fino a 3 scorciatoie con il nome dei servizi più critici: aprono la pagina del consumo del
  servizio nel browser. Le etichette non hanno percentuali né credenziali; l'elenco si riscrive solo quando cambiano
  i servizi più critici (Android limita le riscritture fatte in background).
- **Barra a colori su Android 16**: la barra della notifica fissa è divisa in segmenti, verde fino alla soglia della
  notifica, arancione dalla soglia a 90% e rosso da 90% a 100%. La notifica si ripubblica solo se cambiano titolo,
  testo o percentuale (o se è stata tolta). Prima di Android 16 resta la barra normale.
- **Mini-grafico (solo Android)**: accanto alla % di ogni riga dell'app e del widget «UsageAI · elenco» una piccola
  linea con l'andamento del periodo attuale (dall'inizio del periodo ad adesso; ultimi 30 giorni se la durata non si
  conosce), letto dallo storico. Compare da 3 misure in su. Non c'è nel widget elenco ridotto a una riga, nel widget
  3×3, nell'anello né nel menu di Windows (lì c'è la finestra «Storico…»).
- **Più account per lo stesso servizio**: per esempio un Claude personale e uno «Lavoro». Oltre al principale puoi
  aggiungere fino a 2 account per servizio (3 in tutto), ognuno con un nome (da 1 a 20 caratteri, senza `: ; , =`). Su Android: pulsante
  «Aggiungi account» nella sezione del servizio (c'è quando il principale è configurato), poi «Incolla» la sua
  credenziale; ogni account ha «Incolla», «Codice» (se il servizio lo ha), «Rinomina» e «Togli». Su Windows: scheda
  «Account» delle Impostazioni (servizio, nome e credenziale; per togliere, la casella accanto all'account), poi ogni
  account ha una sua scheda per cambiare la credenziale. Le righe dell'account stanno con quelle del servizio, con il
  nome davanti («Lavoro · Sessione 5 ore»); avvisi, storico e widget funzionano come per il principale.
  - **Widget per account (solo Android)**: nel widget «UsageAI · più servizi», con «Servizi scelti da te», ogni
    account è una scelta a sé («Claude · Lavoro», subito dopo il suo servizio); scegliendo il servizio («Claude») si
    vede solo il principale. Con «I più critici» conta la finestra più critica di tutto il servizio, account
    compresi. Nel widget ad anello (2×2) si sceglie anche un account; se lo rinomini, il 2×2 prende il nome nuovo;
    se lo togli, il 2×2 torna a chiedere la scelta (un account aggiunto dopo con lo stesso numero non compare al suo
    posto). Il widget «previsione» resta per servizio
    (la finestra più critica di tutto il servizio, account compresi, con il nome dell'account davanti); le %
    accanto all'orologio nella barra di stato mostrano solo il principale. «⚠» segna solo chi ha l'errore: il
    principale o quell'account. Non c'è un selettore dell'account in alto, per scelta: tutte le righe stanno nella
    sezione del servizio, con il nome davanti, così nessun account resta nascosto.
  - **Niente «Accedi» per gli account in più**: il login nell'app usa i cookie del sito, che sono uno solo per sito,
    e un secondo accesso sostituirebbe il principale. Si usano «Incolla» o «Codice». Anche il login trovato sul PC
    (CLI di Codex, Grok, Kimi) vale solo per il principale.
  - Le credenziali degli account restano cifrate come quelle del principale (Keystore su Android, Gestione
    credenziali su Windows), con cache e token rinnovati separati: il rinnovo del token di un secondo account Codex
    non tocca il principale. I nomi degli account non sono segreti e restano solo sul dispositivo.
  - Spegnendo un servizio («Controlla …») si fermano anche i suoi account; togliendo un account il principale e gli
    altri restano.
- **Orologio Wear OS**: il riquadro (tile) «UsageAI», con l'icona dell'app, mostra le 3 finestre più critiche (per
  ognuna il nome su una riga, per esempio «Claude 5 h», e sotto «82% · 1 h 05»; arancione dal 75% e rosso dal 90%)
  e in fondo l'ora dei dati («agg. 14:32», «dati di 2 h fa»); è compatto per stare anche negli orologi piccoli.
  I dati li manda il telefono a ogni controllo con la Data Layer di Google: solo nome del servizio, percentuale e
  ora del reset; l'orologio non ha credenziali e non va in rete per i servizi.
  - **Complicazione** «UsageAI» sul quadrante: la percentuale del servizio più critico (anello o testo breve,
    secondo il quadrante, con il nome breve: «82%» e «Claude»), aggiornata quando il telefono manda dati nuovi
    (niente aggiornamenti periodici). Con l'invio spento o senza dati è vuota; se il telefono non manda dati per 3
    ore (o la finestra mostrata si azzera prima) si svuota da sola, invece di mostrare un valore vecchio. Si aggiunge dal quadrante: pressione
    lunga → Modifica → tocca un posto delle complicazioni → «UsageAI».
  - Si accende in «Barra di stato e automazioni» → «Orologio Wear OS» (spento di default: finché non lo accendi,
    l'app non chiama mai Play Services). Spegnendolo il dato sull'orologio si cancella, anche se in quel momento
    un controllo stava inviando, e il riquadro dice «Invio spento sul telefono».
  - **`UsageAI-Wear.apk` è solo per l'orologio: non aprirlo sul telefono.** Ha lo stesso nome di pacchetto
    dell'app del telefono; per questo ha sempre il numero di versione 1 e il telefono lo rifiuta («App non
    installata») invece di sostituire UsageAI. Sul telefono va solo `UsageAI.apk`.
  - Sull'orologio serve `UsageAI-Wear.apk` di «Ultima build», da installare con il debug wireless dell'orologio
    (Opzioni sviluppatore → Debug wireless: `adb pair` e `adb connect`, poi `adb -s <orologio> install
    UsageAI-Wear.apk`); poi si aggiunge il riquadro «UsageAI» fra i riquadri dell'orologio. Se l'orologio viene
    installato dopo che il telefono aveva già mandato i dati, il riquadro li mostra subito.
    Se `adb install` risponde `INSTALL_FAILED_VERSION_DOWNGRADE` (sull'orologio c'è una prova vecchia con un numero
    di versione più alto), prima `adb -s <orologio> uninstall io.github.lorenzomp7.usageai`.
  - Telefono e orologio devono avere APK con la **stessa firma** (quelli di «Ultima build», o dello stesso giro di
    CI per le prove): con firme diverse i dati non arrivano.
  - L'APK dell'orologio non si aggiorna da solo come quello del telefono: per una versione nuova si reinstalla
    (`adb -s <orologio> install -r UsageAI-Wear.apk`, va bene anche con lo stesso numero di versione).
  - Gli avvisi di UsageAI arrivano sull'orologio come le altre notifiche del telefono; la notifica fissa di solito
    no, perché Android non inoltra le notifiche «in corso».

## Scaricare le app

Ogni push su `main` che tocca `android/` o `windows/` compila l'app corrispondente con GitHub Actions e aggiorna la release **[Ultima build](../../releases/tag/ultima-build)**. Per l'orologio c'è anche `UsageAI-Wear.apk`, **solo per l'orologio: non aprirlo sul telefono** (vedi «Orologio Wear OS»). I push su `main_claude` compilano e provano le app allo stesso modo, ma non toccano la release. Se un push non fa partire la build (capita con alcuni push fatti da integrazioni), il workflow **Sentinella build** se ne accorge al suo giro (programmato ogni mezz'ora, ma GitHub lo ritarda: di solito poche volte al giorno) e la avvia **una volta sola**: se quella build fallisce non la rilancia. Dopo una build fallita, ogni HEAD nuovo visto dalla Sentinella che non ha fatto partire la build da solo (per esempio una modifica al solo README) ne riceve al più una, perché le modifiche dall'ultima build riuscita restano: se fallisce ancora, si ferma lì. Le modifiche solo a test, fixture, strumenti, `pricing.json` o ai workflow compilano e provano, ma **non pubblicano** un APK o un exe nuovo (niente notifica d'aggiornamento); dal tab Actions, «Run workflow» con «forza» pubblica comunque. Tutto gratis: le repo pubbliche non pagano i minuti di Actions.

In cima alla pagina della release c'è la tabella **«Cosa scaricare»**: telefono → `UsageAI.apk`, orologio → `UsageAI-Wear.apk`, PC → `UsageAI.exe`, con versione, data, SHA-256 e come si installa. Il titolo dice il giorno e i numeri dell'ultima build («Ultima build di UsageAI · 9 dic 2026 (Android N · Windows M)»); la data piccola che GitHub mette accanto («2 weeks ago») è quella della prima pubblicazione della release e non cambia. Titolo, descrizione e tag `ultima-build` si aggiornano da soli a ogni pubblicazione (`tools/pagina_release.py`, da tutti e due i workflow); il tag si sposta solo in avanti e, a ogni push su `main`, il workflow **Tag ultima-build su main** lo porta sull'ultimo commit di `main`: così la release non mostra «… commits to main since this release». Il codice dentro le app è quello dei commit scritti nella descrizione (sezione «Da quale codice»). Se GitHub non permette lo spostamento il tag resta dov'è e il log lo dice. Il token automatico dei workflow non può spostarlo quando i commit nuovi cambiano i file in `.github/workflows/`: per questo c'è il secret facoltativo **`USAGEAI_TAG_TOKEN`**, usato solo per spostare il tag. Si crea una volta: github.com → Settings → Developer settings → Personal access tokens → Fine-grained tokens → «Generate new token», solo la repo UsageAI, permessi «Contents» e «Workflows» in lettura e scrittura, scadenza a scelta; poi va messo **nell'Environment `firma`** (UsageAI → Settings → Environments → `firma` → «Add environment secret», nome `USAGEAI_TAG_TOKEN`), **non** tra i secret della repo, per lo stesso motivo dei secret della firma (vedi «Dove mettere i secret»). Per questo i job che spostano il tag (pubblicazione Android e Windows, «Pagina della release», «Tag ultima-build su main») usano l'Environment `firma`, ma solo la firma Android ne legge i secret della chiave. Se `USAGEAI_TAG_TOKEN` era già tra i secret della repo (Settings → Secrets and variables → Actions → Repository secrets), crealo prima nell'Environment e poi **elimina la copia della repo**. Non attivare reviewer obbligatori sull'Environment `firma`: fermerebbero ogni push su `main` in attesa di un'approvazione. Quando scade, il tag torna a restare indietro solo nei casi sopra: si rinnova allo stesso modo. Le copie con il numero della build (`UsageAI-1089.apk`, `UsageAI-83.exe`…) servono agli aggiornamenti dall'app: a ogni pubblicazione restano la nuova e le 2 precedenti e le più vecchie si cancellano, ma mai quella indicata da `update-android.json` o `update-windows.json`; se quel file manca, non si legge o non indica un file valido, non si cancella niente e il log lo dice. Per rifare la pagina senza una build nuova: tab Actions → **Pagina della release** → «Run workflow» (nessun avviso d'aggiornamento nelle app). Se in una copia locale della repo `git fetch --tags` risponde «would clobber existing tag», usa `git fetch --tags --force`.

Nota: GitHub sospende i workflow programmati (la Sentinella) dopo 60 giorni senza attività sulla repo; li riattivi dalla scheda Actions. Le build sui push restano sempre attive.

- `UsageAI.apk` → aprilo dal telefono e installalo (va consentita l'installazione da fonti sconosciute per il browser).
- `UsageAI.exe` → avvialo su Windows. SmartScreen potrebbe avvisarti perché l'exe non è firmato: «Ulteriori informazioni» → «Esegui comunque».

L'APK pubblicato è una **build release** (non «debuggable»: con il debug USB non si possono leggere impostazioni e credenziali) firmata con una **chiave di firma segreta**, sempre la stessa, così ogni nuova versione si installa sopra la precedente senza disinstallare. Il workflow ha due job:

- `build`, su ogni branch e PR, **senza secret**: test, build release senza firma, allineamento con `zipalign`. Fuori da `main`, o su `main` quando l'app non è cambiata dal commit pubblicato, firma l'APK di prova con `android/app/debug.keystore` (installabile ma non pubblicato). Se la compilazione o il lint della release falliscono, il report è nell'artifact `UsageAI-android-lint`.
- `firma-pubblica`, solo per i push e gli avvii manuali su `main` (anche quelli della Sentinella): scarica l'APK non firmato, lo firma con `apksigner` usando la chiave segreta, controlla che il certificato sia quello fissato nell'app, pubblica, cancella subito il file temporaneo della chiave e aggiorna la pagina della release. Non esegue Gradle né il codice dell'app. Se i secret mancano si ferma con «Mancano i secret della chiave di firma». Se la pubblicazione si ferma a metà, non rilanciare solo questo job: ha lo stesso `versionCode` e il controllo «più alto di quello pubblicato» lo ferma. Avvia di nuovo tutto il workflow («Run workflow»), che prende un numero nuovo.

**Dove mettere i secret**: non tra i secret della repo (li potrebbe leggere un workflow modificato su un altro branch), ma in un **Environment chiamato `firma` limitato al branch `main`**: Settings → Environments → New environment → nome `firma` → Deployment branches and tags: «Selected branches and tags» → aggiungi `main`. Lì aggiungi `USAGEAI_KEYSTORE_BASE64` (il keystore in base64), `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS` e, se la password della chiave è diversa da quella del keystore, `USAGEAI_KEY_PASSWORD`. **Prima di unire su `main`** questa versione del workflow, crea l'Environment `firma` già limitato a `main`: se manca, al primo uso GitHub lo crea da solo **senza limiti di branch**. E se i quattro secret (`USAGEAI_KEYSTORE_BASE64`, `USAGEAI_KEYSTORE_PASSWORD`, `USAGEAI_KEY_ALIAS`, `USAGEAI_KEY_PASSWORD`) o `USAGEAI_TAG_TOKEN` sono già tra i Secrets della repo (Settings → Secrets and variables → Actions → Repository secrets), **eliminali da lì**: devono stare solo nell'Environment. Conviene anche proteggere `main` (Settings → Rules o Branches: niente push forzati né cancellazione, e se vuoi modifiche solo tramite PR), perché chi può scrivere su `main` può usare la chiave.

Passando dalla versione 1 (solo Claude) le soglie, lo stato e il login di Claude restano.

**Custodisci la chiave**: tienine una copia (keystore e password) fuori da GitHub, in un posto sicuro. Se va persa, nessuna versione nuova si potrà più installare sopra quelle esistenti: servirebbe una chiave nuova e una reinstallazione su ogni telefono. Se finisce in mano ad altri, potrebbero firmare APK che l'app accetterebbe come aggiornamenti.

**Passaggio alla chiave segreta (una volta sola)**: le installazioni fatte prima di questo cambio sono firmate con `debug.keystore` e Android non installa sopra un APK con una firma diversa. **Prima disinstalla UsageAI, poi installa** `UsageAI.apk` dalla release [Ultima build](../../releases/tag/ultima-build); installarlo sopra non funziona. Impostazioni e credenziali vanno reinserite; da lì in poi gli aggiornamenti arrivano dall'app. Le versioni senza la sezione «Aggiornamenti» in fondo alla schermata principale non hanno l'aggiornamento dall'app (tutte si chiamano 2.5: conta il numero di build), quindi non avvisano: il passaggio va fatto a mano. Le versioni con l'aggiornamento dall'app ma firmate con la chiave vecchia se ne accorgono e, invece di provare l'aggiornamento, spiegano gli stessi passi.

## Aggiornare le app

- **Android**: all'apertura e una volta al giorno l'app legge `update-android.json` dalla release «Ultima build». Se c'è una versione più nuova arriva **una notifica per versione** (canale «Aggiornamenti»); in fondo alla schermata principale, sezione «Aggiornamenti», vedi la versione installata e quella disponibile, e il pulsante «Controlla aggiornamenti». All'apertura, una versione nuova mai vista apre una volta la finestra di aggiornamento. Premendo «Installa» l'app scarica l'APK, controlla che lo **SHA-256** sia quello pubblicato e che la **firma** sia uguale a quella dell'app installata, poi Android chiede conferma (se l'app nel frattempo è finita in background, la conferma arriva come notifica). Un APK scaricato male, diverso da quello pubblicato o firmato con un'altra chiave viene rifiutato. Finché la chiave di firma resta segreta, questo protegge anche da un APK costruito ad arte. La prima volta Android chiede di consentire a UsageAI l'installazione di app sconosciute. Dati e credenziali restano. L'installazione parte solo da un pulsante nell'app, mai da sola.
- **Windows**: all'avvio e ogni 24 ore l'app legge `update-windows.json`. Se c'è un exe più nuovo ricevi una notifica e nel menu dell'icona compare **«Nuova versione disponibile (build N): scarica»**, che apre il download. Chiudi UsageAI e sostituisci il vecchio `UsageAI.exe` nello stesso posto (così l'avvio automatico e il collegamento a Claude Code continuano a funzionare). Dopo il clic arriva un fumetto con l'impronta SHA-256 del file: con `certutil -hashfile UsageAI-<N>.exe SHA256` (il nome del file scaricato) controlli che sia quello pubblicato. Nelle ore di silenzio l'avviso aspetta la fine.
- Ogni build di GitHub Actions ha un numero che cresce da solo: su Android il `versionCode` è 1000 + numero della build, su Windows il numero della build è dentro l'exe. Solo dai push su `main` la release riceve l'APK o l'exe con il numero nel nome (`UsageAI-1057.apk`, `UsageAI-57.exe`: l'ultimo e i 2 precedenti, per gli aggiornamenti già iniziati con il JSON di prima), poi il file JSON che li indica, poi le copie con il nome fisso `UsageAI.apk` e `UsageAI.exe` per lo scaricamento a mano. Su `main` un build già partito non viene annullato da un push nuovo, e la pubblicazione si ferma se il numero non è più alto di quello già pubblicato.
- Per lo sviluppo: le build locali hanno `versionCode` 7 (`assembleDebug` è firmata con `debug.keystore`, `assembleRelease` esce senza firma) e non si installano sopra quelle di GitHub senza disinstallare; l'exe avviato con `python main.py` non avvisa mai.

## Come prendere le credenziali

Ogni servizio ha le istruzioni anche dentro l'app (Windows: Impostazioni → scheda del servizio; Android: pulsante «Incolla»). In breve, da Chrome o Edge sul PC, già loggato:

- **Claude**: claude.ai → `F12` → Application → Cookies → `https://claude.ai` → valore di `sessionKey`.
- **ChatGPT/Codex**: su Android il modo più semplice è **«Codice»**: l'app mostra un codice, apri la pagina di OpenAI, accedi e lo inserisci. Va abilitato una volta in ChatGPT → Impostazioni → Sicurezza («accesso con codice dispositivo per Codex»). In alternativa: chatgpt.com → `F12` → Network → ricarica → clicca una richiesta a chatgpt.com → Request Headers → tutto il valore di `cookie`. Su Windows non serve se usi la CLI di Codex: UsageAI chiede i limiti a `codex app-server` (il token resta alla CLI, che lo rinnova da sola); se non parte, legge `%USERPROFILE%\.codex\auth.json`.
- **Gemini**: gemini.google.com/usage → `F12` → Network → ricarica → richiesta «usage» → tutto il valore di `cookie`. Google rinnova spesso questi cookie: quando l'app segnala l'accesso scaduto, ricopiali.
- **Gemini CLI** (solo Windows): niente da incollare, e non si attiva da sola. Serve Gemini CLI installata e collegata su questo PC (`gemini`, poi il login con Google); poi, nella scheda Gemini CLI delle Impostazioni, metti la spunta «Usa il login di Gemini CLI di questo PC» (spenta di default; togliendola si disattiva). UsageAI legge `%USERPROFILE%\.gemini\oauth_creds.json` al momento, non copia il token e non lo rinnova: se è scaduto la scheda dice di aprire Gemini CLI, senza la notifica «accesso scaduto» (il token della CLI scade ogni ora e si rinnova usando la CLI). È un conteggio diverso da quello dell'app web, e può essere un altro account.
- **Antigravity** (solo Windows): niente da incollare. Apri l'app Antigravity (accesso fatto) e metti la spunta «Leggi le quote dall'app Antigravity aperta su questo PC» nella scheda Antigravity delle Impostazioni (spenta di default; togliendola si disattiva). UsageAI legge le quote dal server locale dell'app solo mentre è aperta; con l'app chiusa la scheda dice «Antigravity non è aperta…» e resta l'ultimo dato con «dato di … fa». Il token che l'app riceve all'avvio resta solo in memoria e va solo a `127.0.0.1`. È la via indicata da CodexBar per le quote di Gemini degli account personali, AI Pro e Ultra dopo il 18/06/2026.
- **Cursor**: cursor.com/dashboard → `F12` → Application → Cookies → `https://cursor.com` → valore di `WorkosCursorSessionToken`.
- **Copilot**: il modo più semplice è **«Accedi con GitHub»** (Android: pulsante sotto Copilot; Windows: Impostazioni → scheda Copilot): l'app mostra un codice, apri github.com/login/device, accedi e lo inserisci; l'app controlla ogni 5 secondi e riceve un token che legge solo il profilo (permesso `read:user`), salvato cifrato come quello incollato (su Windows premi «Salva»). Funziona dal telefono senza PC. Il pulsante usa l'OAuth App «UsageAI» su GitHub (device flow attivo; il `client_id` non è segreto). In alternativa: installa GitHub CLI, `gh auth login`, poi `gh auth token` e incolla il token.
- **OpenCode**: il modo più semplice è una chiave API di OpenCode Go: opencode.ai → console → API keys, crea la chiave e incollala (legge le finestre di Go). Per il saldo Zen serve la console: su Android usa **«Accedi»**; dal PC apri opencode.ai/console → `F12` → Network → ricarica → una richiesta a opencode.ai → Request Headers → tutto il valore di `cookie` (deve contenere `__Host-console_session` o `auth`). L'app riconosce da sola se hai incollato una chiave o un cookie.
- **Amp**: su Windows non serve niente se usi la CLI di Amp: UsageAI chiede i consumi a `amp usage` (il token resta alla CLI; se l'accesso è scaduto esegui `amp login`). Altrimenti, e su Android, crea un access token su ampcode.com → Settings e incollalo.
- **Windsurf**: sul PC apri windsurf.com/profile già loggato → `F12` → Console → incolla questo comando (legge 4 valori del localStorage, `devin_session_token`, `devin_auth1_token`, `devin_account_id`, `devin_primary_org_id`, e li copia negli appunti come una riga di JSON) e incolla la riga nell'app:
  ```
  copy(JSON.stringify(Object.fromEntries(["devin_session_token","devin_auth1_token","devin_account_id","devin_primary_org_id"].map(k=>[k,(()=>{const v=localStorage.getItem(k);try{return JSON.parse(v)}catch{return v}})()]))))
  ```
  Su Android c'è anche **«Accedi»**: dopo l'accesso con email l'app legge da sola gli stessi 4 valori (da provare; l'accesso con Google non funziona nelle WebView). Se il sito ti porta su app.devin.ai, l'app li legge lì.
- **Perplexity**: www.perplexity.ai → `F12` → Application → Cookies → valore di `__Secure-authjs.session-token` (o `__Secure-next-auth.session-token`). L'app prova da sola i nomi possibili.
- **Grok**: non serve su Windows se usi la CLI ufficiale (`grok login`, legge `%USERPROFILE%\.grok\auth.json`). Su Android usa **«Codice»** (accesso dal browser del telefono, senza PC) oppure incolla il valore di `key` da quel file.
- **Kimi Code**: crea una chiave API nella console di Kimi Code (kimi.com/code) e incollala. Su Windows non serve se usi la CLI di Kimi Code (legge `%USERPROFILE%\.kimi-code\credentials\kimi-code.json`; se il login è scaduto apri Kimi Code).
- **Mistral**: admin.mistral.ai/subscription → `F12` → Network → ricarica → richiesta «subscription» → tutto il valore di `cookie` (deve contenere `ory_session_…`).
- **OpenRouter**: crea una chiave su openrouter.ai/settings/keys. Per avere un avviso utile, imposta sulla chiave un limite di spesa (giornaliero, settimanale o mensile): senza limite resta solo il credito prepagato.
- **z.ai**: crea una chiave API su z.ai (GLM Coding Plan) e incollala. Se il tuo account è sulla piattaforma cinese (open.bigmodel.cn), scrivi `cn:` prima della chiave, per esempio `cn:abc123…`.
- **DeepSeek**: crea una chiave su platform.deepseek.com → API keys (inizia con `sk-`) e incollala. UsageAI legge solo il saldo prepagato.
- **Moonshot (API)**: crea una chiave API su platform.moonshot.ai (Console → API keys) e incollala. Per la piattaforma cinese scrivi `cn:` prima della chiave. È diversa dalla chiave di Kimi Code.
- **xAI (API)**: su console.x.ai → Settings → Management Keys crea una chiave di gestione con la lettura della fatturazione. Incolla il team ID, uno spazio e la chiave (per esempio `team-123 xai-…`). Le chiavi delle API normali non funzionano. È un servizio diverso da Grok (abbonamento SuperGrok).
- **DeepInfra**: crea una chiave API su deepinfra.com/dash e incollala.
- **fal**: su fal.ai/dashboard/keys crea una chiave con il permesso di lettura della fatturazione (preset BILLING o READONLY) e incollala.
- Su Windows le credenziali molto lunghe (per esempio i cookie interi di chatgpt.com o gemini.google.com) si salvano divise in più voci della Gestione credenziali («UsageAI», `cred:<servizio>#1`, `#2`…): non cancellarle a mano una per una.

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
- Con `CLAUDE_CONFIG_DIR` impostata UsageAI usa quella cartella; se ne contiene più d'una separate da virgola (come per ccusage), la barra usa la prima e il costo stimato le legge tutte.
- Claude Code usa la barra con questa precedenza: impostazioni gestite dall'organizzazione, poi `.claude/settings.local.json` e `.claude/settings.json` del progetto, poi `~/.claude/settings.json` (quella che cambia UsageAI). Se una delle prime ha una barra propria, vince quella. La barra resta vuota anche nelle cartelle non ancora considerate attendibili da Claude Code o con `disableAllHooks`.

## Storico

Ogni controllo aggiunge le percentuali lette a un file locale, così si vede come è andato il periodo.

- **Cosa si salva**: per ogni finestra con una percentuale (non le righe informative) l'ora, la chiave della finestra,
  la % con un decimale e l'ora del reset. Niente credenziali, account o altro. Android: `storico.txt` nella memoria
  privata dell'app (escluso dal backup e dal passaggio a un telefono nuovo); Windows: `%APPDATA%\UsageAI\storico.txt`.
- **Ogni quanto**: a ogni controllo, ma una misura si scrive solo se la % è cambiata di almeno 0,1, se il periodo è
  ripartito (reset diverso) o se è passata almeno un'ora dall'ultima. Così il file resta piccolo.
- **Quanto**: 30 giorni e al massimo circa 1 MB. Oltre 1 MB il file si riscrive tenendo le misure più nuove (fino a
  circa 900 KB); le misure di oltre 30 giorni si tolgono al più tardi un giorno dopo.
- **Il grafico** (Android: pulsante «Storico» sotto ogni servizio; Windows: menu «Storico…»): si sceglie la finestra
  e si vede il periodo attuale, dall'inizio al reset, con la linea della % misurata (un punto per misura), la
  diagonale tratteggiata del ritmo costante (con i giorni di uso, il fine settimana resta piatto), la linea di
  «adesso» e le date di inizio e fine. Dopo un reset il periodo nuovo parte vuoto. Per le finestre senza reset o
  durata (es. crediti) si vedono gli ultimi 30 giorni.

## Costo stimato (solo Windows)

Quanto costerebbe alle tariffe delle API l'uso che fai di Claude Code e di Codex con l'abbonamento. **È solo una
stima: il costo reale è l'abbonamento.** Nel menu: «Oggi ≈ 4,20 € in API · settimana ≈ 18 €» (settimana = ultimi
7 giorni, oggi compreso); «Costo stimato…» apre la tabella dei 30 giorni (Claude Code, Codex, totale), i modelli
degli ultimi 7 giorni e i modelli senza prezzo.

- **Cartelle lette**: Claude Code `%CLAUDE_CONFIG_DIR%\projects` (se impostata), `~/.config/claude/projects` e
  `~/.claude/projects`; Codex `%CODEX_HOME%` (o `~/.codex`), dentro `sessions/` e `archived_sessions/`. Solo i file
  `*.jsonl`, in sola lettura.
- **Cosa si legge**: delle righe dei log solo i contatori dei token (ingresso, cache, uscita), il modello e l'ora.
  **Non si leggono** il testo delle conversazioni, le credenziali, i token o le impostazioni delle CLI, e **niente
  esce dal PC**. In `%APPDATA%\UsageAI\costi.json` restano i totali per file, giorno e modello (60 giorni) e fin
  dove ogni file è stato letto: si leggono solo le righe nuove, al massimo 50 MB per passata, e il file si
  riscrive solo quando c'è qualcosa di nuovo. I file sono indicati da un'impronta (sha256) del percorso e le
  risposte già contate da un'impronta corta dei loro ID: in `costi.json` non ci sono percorsi, nomi di progetti
  né ID di messaggi o sessioni.
- **Regole** (da CodexBar e Token View): per Claude le righe ripetute della stessa risposta contano una volta
  (nello stesso file l'ultima; tra file diversi, ad esempio una sessione ripresa, la prima, ricordando le ultime
  20.000 risposte), le richieste incomplete e il modello `<synthetic>` no; per Codex si contano le differenze del totale
  di ogni sessione, la parte in cache al suo prezzo, e oltre 272K token in ingresso l'ingresso costa il doppio e
  l'uscita 1,5 volte. I file cancellati da Claude Code restano contati.
- **Prezzi**: listini ufficiali di Anthropic e OpenAI copiati il 30/11/2026 (`windows/usageai/prezzi.py`, con le
  fonti). Un modello senza prezzo compare come «prezzo mancante» con i suoi token e non viene mai contato come 0.
  Si riconoscono anche i nomi di Vertex (`claude-sonnet-4-5@20250929`) e di Bedrock
  (`us.anthropic.claude-sonnet-4-5-20250929-v1:0`). Limiti: niente prezzo del lungo contesto per Claude (Sonnet
  sopra i 200K token in ingresso e Haiku 5.5 sopra i 100K costano di più: non applicato) e le scritture in cache
  a 1 ora contate come quelle a 5 minuti.
- **Cambio**: 1 $ = 0,92 € di default, un'approssimazione da cambiare nelle Impostazioni (da 0,5 a 2).
- **Da confermare**: i nomi dei campi dei log non sono documentati; sono quelli descritti da CodexBar
  (`message.usage`, `message.model`, `token_count`, `turn_context`…) e i test usano righe costruite. Se con log
  veri i totali restano a 0, mandami una riga di log di Claude Code e una di Codex ripulite dal testo.
- Si spegne con «Costo stimato dai log di Claude Code e Codex» nelle Impostazioni: da spento non legge nulla.

## Controllo adattivo, server locale e riquadro (solo Windows)

**Controllo adattivo** (Impostazioni → Avvisi, sotto «Controlla ogni (minuti)»; spento di default): al posto
dell'intervallo fisso UsageAI sceglie da solo ogni quanto controllare, sempre fra 2 e 30 minuti. Vale la prima riga
che corrisponde (tabella di CodexBar, `docs/refresh-loop.md`):

| Situazione | Prossimo controllo |
|---|---|
| PC a batteria, o senza tastiera né mouse da più di un'ora | 30 min |
| Clic sull'icona, «Aggiorna ora» o Impostazioni salvate da al massimo 5 minuti | 2 min |
| …da al massimo un'ora | 5 min |
| Claude Code o Codex hanno scritto un log negli ultimi 5 minuti | 5 min |
| …da 1 a 4 ore | 15 min |
| Altrimenti | 30 min |

Dei log di Claude Code e Codex si guardano solo i nomi e le date dei file di oggi e di ieri (al massimo 200 voci
per Claude Code e 200 per Codex; i progetti di Claude Code dal più attivo), mai il contenuto. Il menu dell'icona non segnala quando si apre: conta il clic sull'icona (che fa «Aggiorna ora»).
Con l'avviso di reset acceso vale sempre il controllo più vicino fra i due. Ogni scelta finisce in
`%APPDATA%\UsageAI\usageai.log` («controllo adattivo: prossimo controllo fra 2 min»).

**Server locale** (Impostazioni → Avvisi; spento di default; porta 8787, da 1024 a 65535): per una barra di stato,
uno script o Rainmeter. Risponde solo a `GET`:

```
curl http://127.0.0.1:8787/usage
{"app": "UsageAI", "updated_at": "2026-11-30T10:15:00Z", "windows": [{"service": "claude",
 "service_name": "Claude", "key": "claude:five_hour", "label": "Sessione 5 ore", "percent": 82.0,
 "resets_at": "2026-11-30T11:20:00Z", "info": null}, …], "errors": {"codex": "…"}}
```

`/health` risponde `{"status":"ok"}`; tutto il resto 404, gli altri metodi 405. Le righe informative (saldi,
crediti) hanno `percent` vuoto e il testo in `info`. **Perché solo questo PC**: il server è legato a `127.0.0.1`
(mai alla rete), accetta solo le richieste con `Host: 127.0.0.1:<porta>` o `localhost:<porta>` (così una pagina web
non può leggerlo con un trucco DNS), non manda intestazioni CORS e non contiene credenziali: solo percentuali,
reset ed errori come nel menu. Per questo non serve un token. Una connessione che non manda niente si chiude dopo 10
secondi. Al massimo 8 connessioni insieme: le altre si chiudono subito. Se la porta è occupata arriva una notifica (se le notifiche sono accese) e una riga nel registro: cambiala
nelle Impostazioni.

**Riquadro sempre in primo piano** (menu dell'icona → «Riquadro sempre in primo piano»; spento di default; idea di
Token View): un piccolo riquadro scuro, senza bordi e trasparente al 90%, che resta sopra alle altre finestre con le
3 finestre più critiche (lo stesso ordine dell'icona), per esempio «Claude 5 h · 82% · 1 h 05» e
«ChatGPT/Codex sett. · 63% · ven 09:00»; senza dati «UsageAI · nessun dato». Si aggiorna ogni 5 secondi, si
trascina con il mouse (la posizione resta anche dopo un riavvio) e un doppio clic su una riga apre la pagina del
consumo di quel servizio. Se tkinter dà un errore il riquadro si spegne da solo, con una riga nel registro.

**Prezzi del costo stimato** (idea di Token View): i prezzi stanno anche in `pricing.json` in cima a questa repo,
con gli stessi valori di `windows/usageai/prezzi.py`. L'app lo scarica da
`raw.githubusercontent.com/lorenzomp7/UsageAI/main/pricing.json` all'avvio e ogni 6 ore (solo HTTPS, anche dopo i
redirect, al massimo 256 KB, solo numeri convalidati: 4 numeri fra 0 e 10000 per modello, al massimo 500 modelli) e
ne tiene una copia in `%APPDATA%\UsageAI\prezzi.json`; un file non valido si scarta e restano i prezzi di prima. Così
un prezzo nuovo arriva senza aggiornare l'app. **Prezzi tuoi**: Impostazioni → Avvisi → «Prezzi personalizzati…»
crea e apre `%APPDATA%\UsageAI\prezzi_personali.json` (stessa forma, con una nota e un esempio); valgono prima di
quelli della repo, che valgono prima dei predefiniti. Una voce scritta male (non 4 numeri fra 0 e 10000) si scarta da
sola e le altre valgono; il registro lo dice una volta sola, finché il file non cambia. Per tornare ai predefiniti
cancella il file. La finestra «Costo stimato» dice da dove vengono: «Prezzi: dalla repo, aggiornati al 30/11/2026
(+ 2 personali); cambio 1 $ = 0,92 €».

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
- Gemini è il più fragile: usa una query interna con una firma che Google può cambiare in qualsiasi momento. **Su Android** c'è una riserva: se la query non va perché la risposta ha un formato nuovo o la firma è rifiutata (non per «troppe richieste», errori del servizio, mancanza di rete o un account che non riporta limiti), l'app carica gemini.google.com/usage in una WebView invisibile con i cookie che hai incollato, ne legge il testo (parti «Current usage» e «Weekly limit», percentuali e ora del reset) e sotto Gemini compare «Fonte: letto dalla pagina». Le finestre sono le stesse, quindi gli avvisi continuano. Se la lettura dalla pagina non riesce, l'app non la riprova prima di un'ora e mostra l'errore della query. I cookie restano nella WebView solo in memoria per quei secondi (al massimo 25) e poi si cancellano con la cache e i dati del sito; nel registro diagnostico finisce solo la lunghezza del testo, mai il testo. I titoli e le frasi del reset sono stati scritti senza una pagina vera e vanno confermati con il testo copiato dalla pagina (Ctrl+A, Ctrl+C, in italiano e in inglese, senza nome né email); se la pagina dice l'ora del reset con una data che l'app non capisce, il reset resta vuoto. **Su Windows** la riserva non c'è: manca una WebView.
- Mistral legge i budget dalla pagina web dell'abbonamento (non da un'API): è la seconda più fragile dopo Gemini.
- OpenRouter usa l'API ufficiale e documentata. Gli orari di reset dei limiti della chiave sono calcolati (mezzanotte UTC, lunedì per i settimanali, il primo del mese per i mensili).
- z.ai e DeepSeek usano le chiavi API ufficiali; per z.ai i limiti arrivano da un indirizzo non documentato (lo stesso di CodexBar), il saldo di DeepSeek dall'API documentata. DeepSeek ha solo la riga informativa del saldo, senza percentuale: se lo scegli in un widget mostra «nessun dato». Il reset della sessione di 5 ore viene scartato se z.ai lo dà più lontano di 5 ore.
- Moonshot (API), xAI (API), DeepInfra e fal usano le API documentate dei saldi, una chiamata per controllo; come DeepSeek hanno solo la riga informativa «Saldo» (valgono la soglia del saldo basso, nella valuta del saldo). xAI legge il saldo «registrato», che a metà del ciclo di fatturazione può essere più alto di quello che vedi nella console. Le risposte d'esempio dei test sono costruite: vanno confermate con una registrazione vera. Il saldo delle API di Anthropic e OpenAI non si può leggere con una chiave API: per questo non ci sono.
- Gemini CLI (solo Windows) usa gli indirizzi interni della CLI (`cloudcode-pa.googleapis.com`, `loadCodeAssist` e `retrieveUserQuota`), gli stessi di CodexBar. **Dal 18/06/2026 Google non dà più queste quote agli account personali, AI Pro e Ultra**: con questi account compare «Google non dà più le quote di Gemini CLI…: usa la scheda «Gemini»». Funziona con gli account Standard, Enterprise e Workspace. Le durate dei periodi non arrivano (solo l'ora del reset) e le risposte d'esempio dei test sono costruite.
- Grok legge i crediti di SuperGrok con il login della CLI (o «Codice»), la quota usata dall'app Grok e da Grok Build, il saldo acquistato e i reset dei limiti (da grok.com, con lo stesso login, in sola lettura: UsageAI non riscatta mai un reset). Se i crediti non riportano la percentuale, la chiede a grok.com. Il limite settimanale a parte di **Grok Bot** non è ancora letto: serve una registrazione (vedi [docs/registrare-risposte.md](docs/registrare-risposte.md)).
- «Codice» per Codex e Grok usa gli identificativi client delle CLI ufficiali: i produttori potrebbero cambiarli o limitarli. Per questo restano anche gli altri modi di accesso.
- Le righe come «Crediti ChatGPT», «Reset dei limiti disponibili» o «Credito extra» sono solo informative: niente percentuale e niente avvisi. La riga dei reset di Codex e di Grok dice anche quando scade il primo («1 (il primo scade il 12/12)», su Android e su Windows) e, con «Crediti in scadenza» acceso, avvisa 3 giorni prima. UsageAI non riscatta mai un reset.
- Copilot: l'API `copilot_internal` non è garantito che accetti ogni tipo di token; il token di GitHub CLI è quello più probabile. Anche il token di «Accedi con GitHub» (permesso `read:user`) va ancora provato su un account vero. Se ricevi «token non accettato», dimmelo. GitHub concede al massimo 50 richieste di codice all'ora per app.
- OpenCode usa indirizzi non documentati (gli stessi di CodexBar): l'API di OpenCode Go con la chiave e la console con il cookie, che vuole l'id del workspace nell'intestazione `x-org-id` (l'app lo legge una volta e lo ricorda). Il saldo Zen compare solo per i conti prepagati a consumo. Il login della CLI di OpenCode non si legge.
- Amp legge un testo libero (lo stesso di `amp usage`, dall'indirizzo non documentato usato da CodexBar): se Amp cambia una frase, smette di leggersi quella riga e le altre restano. «Amp Free» in percentuale si azzera alle 20:00 di New York; in dollari la durata è quota ÷ ricarica oraria e il reset è quando torna piena. Le righe del piano a pagamento («Agent del piano …») vanno confermate con un testo vero.
- Windsurf usa un indirizzo non documentato (`GetPlanStatus`, lo stesso di CodexBar) con richiesta e risposta **binarie** (protobuf): i numeri dei campi vengono da CodexBar. Le durate «Giorno» (1 giorno) e «Settimana» (7 giorni) non le dà Windsurf: vanno confermate. Le risposte binarie non si salvano tra le risposte registrate e nel registro diagnostico compare solo «(binario, N byte)».
- Antigravity (solo Windows) legge il server locale dell'app desktop con il token che l'app stessa riceve all'avvio (lo stesso modo di CodexBar): indirizzo e risposta non documentati; il nome del processo su Windows e la porta locale sono da confermare con una prova (vedi [docs/registrare-risposte.md](docs/registrare-risposte.md), sezione 5). Non si usa `agy` (dalla 1.2.2 il suo server vuole un token che non si può leggere e `agy -p` può aprire il browser) e non c'è su Android (servirebbe l'accesso Google con il client di Antigravity).
- **Android, credenziale che non si legge più**: se una credenziale salvata non si può più decifrare (telefono nuovo o dati ripristinati) il servizio resta configurato, mostra l'errore e ricevi una volta l'avviso di accesso: rifai l'accesso o incolla di nuovo. Un errore passeggero del Keystore non la dà per persa: dopo 3 controlli di fila con errore e almeno 30 minuti dal primo, vale come non leggibile. Se un «Codice» viene rifatto mentre un controllo è in corso, Codex e Grok mostrano «Accesso cambiato durante il controllo» e si aggiornano al controllo dopo.
- Le credenziali danno accesso ai tuoi account: restano sul dispositivo e vengono mandate solo al sito del rispettivo servizio.

## Aggiungere un servizio

- Windows: un file in `windows/usageai/providers/` con `parse()` e una classe `Provider`, registrata in `providers/__init__.py`.
- Android: un `object` in `Services.kt`, la lettura della risposta in `Parsers.kt`, il nome in `PROVIDER_NAMES` (`UsageLogic.kt`).
- I test con risposte d'esempio stanno in `windows/tests/test_providers.py` e `android/app/src/test/.../UsageLogicTest.kt`.
- Le risposte d'esempio condivise dalle due app stanno in `fixtures/`. Per registrarne di vere dal browser (con Proxelar) e pulirle da token e cookie: [docs/registrare-risposte.md](docs/registrare-risposte.md).

Gli indirizzi e i formati delle risposte sono stati ricavati dal progetto open source [CodexBar](https://github.com/steipete/CodexBar) (licenza MIT), che fa la stessa cosa su macOS. I formati di Codex (limiti aggiuntivi, crediti, spesa, `app-server`, accesso con codice) vengono dal codice di [Codex CLI](https://github.com/openai/codex) (Apache-2.0), quelli di Kimi da [Kimi Code](https://github.com/MoonshotAI/kimi-code) (MIT), l'accesso con codice di Grok dalla CLI di Grok (Apache-2.0), i reset, la quota per prodotto e il ripiego su grok.com dal codice e dai test di CodexBar (numeri dei campi protobuf compresi), z.ai dalla documentazione e dal plugin di CodexBar, il saldo di DeepSeek dalla documentazione ufficiale di DeepSeek, OpenCode, Amp e Windsurf dal codice di CodexBar (indirizzi, nomi dei campi, frasi di Amp e, per Windsurf, numeri dei campi protobuf). Nessun codice copiato: solo i nomi dei campi e i passi delle chiamate.

Saldi di Moonshot, xAI, DeepInfra e fal e Gemini CLI: dai plugin e dalla documentazione di CodexBar; adattivo e server locale da CodexBar (`docs/refresh-loop.md`, `docs/cli.md`); `pricing.json` e riquadro dall'idea di Token View. Antigravity dalla documentazione e dal codice di CodexBar (`docs/antigravity.md`, `AntigravityStatusProbe.swift`, `AntigravityQuotaSummaryParser.swift`).

## Sviluppo

**Windows** (Python 3.12)
```
cd windows
pip install -r requirements.txt pytest tzdata
python -m pytest -q tests
python main.py
```

`tzdata`: i fusi orari per i test su Windows.

**Android** (JDK 17, Android SDK, Gradle 8.11.1 installato a mano: la repo non ha il wrapper; la stessa versione della CI)
```
cd android
gradle testDebugUnitTest assembleDebug
```

La logica (soglie, ritmo, lettura delle risposte) è la stessa nelle due app, con gli stessi test.
