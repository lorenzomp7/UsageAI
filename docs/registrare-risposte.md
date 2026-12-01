# Registrare risposte vere dei servizi (Proxelar)

Diversi campi che UsageAI vuole leggere non sono documentati: la previsione («pace») e i reset di Claude,
i crediti AI di Copilot, la quota di Perplexity, Grok Bot e i limiti di grok.com (gRPC-web). Prima di scrivere un parser
serve una risposta vera. Questa procedura la registra dal browser del PC e la trasforma in una fixture
pulita per i test di Android e Windows.

**Di solito non serve far niente**: l'app Windows salva da sola, già pulita, ogni risposta con campi nuovi in
`%APPDATA%\UsageAI\registrazioni` (menu dell'icona → «Cartella delle risposte salvate»). Per aggiungerle ai
test basta copiare quei file in `fixtures/<servizio>/registrate/` ed eseguire `python tools\controlla_fixture.py`.
La procedura con Proxelar qui sotto serve solo per ciò che l'app non chiama (per esempio Grok Bot su grok.com).

Strumento: [Proxelar](https://github.com/emanuele-em/proxelar) (licenza MIT, gratis), un proxy locale che
mostra e salva il traffico HTTPS. Tutto resta sul PC.

## 1. Installare Proxelar (una volta)

```
winget install --id EmanueleMicheletti.Proxelar --exact
```

## 2. Registrare

```
proxelar -i gui --launch-browser --export-har %USERPROFILE%\Desktop\usageai.har
```

- `--launch-browser` apre un profilo di Chrome/Edge **separato**, già impostato sul proxy: il browser di tutti
  i giorni non viene toccato.
- Nel profilo separato apri `http://proxel.ar` e installa il certificato **solo lì** (serve per vedere l'HTTPS).
- Accedi e apri le pagine dei consumi che servono:
  - Claude: `https://claude.ai/settings/usage`
  - Copilot: `https://github.com/settings/copilot`
  - Perplexity: `https://www.perplexity.ai/account/usage`
  - Grok: `https://grok.com` (apri il menu dei limiti e, se lo usi, Grok Bot)
  - Codex: `https://chatgpt.com/codex/settings/usage`
- Torna sulla finestra di Proxelar e premi `Ctrl+C`: il file `.har` viene scritto sul Desktop.

## 3. Pulire e salvare come fixture

Dalla cartella della repo:

```
python tools\sanifica_registrazione.py %USERPROFILE%\Desktop\usageai.har --prova
python tools\sanifica_registrazione.py %USERPROFILE%\Desktop\usageai.har
```

Il primo comando mostra solo cosa verrebbe salvato; il secondo scrive in `fixtures/<servizio>/registrate/`.
Lo script:

- tiene solo le risposte 200 degli indirizzi di consumo (tabella `SERVIZI` nello script);
- toglie token, cookie, email, telefoni e chiavi; sostituisce gli identificativi (uuid, id di account,
  organizzazione) con segnaposto stabili, così i riferimenti tra risposte restano coerenti;
- lascia numeri, date e nomi dei campi, che sono i dati che servono ai test;
- salva le risposte binarie di grok.com (gRPC-web) come base64 in un `.grpc.json`, insieme al corpo della
  richiesta (anche lui in base64) e ai soli **nomi** delle intestazioni e dei cookie, mai i valori;
- alla fine esegue `tools/controlla_fixture.py` e avvisa se è rimasto qualcosa di sospetto.

Poi **cancella il file .har**: contiene cookie e token veri.

Per guardare dentro una risposta binaria (mod. 53):

```
python tools\decodifica_grpc.py fixtures\grok\registrate\2026-12-01-GetRateLimits.grpc.json
```

Stampa ogni frame come albero di campi protobuf (numero del campo: valore), il trailer (`grpc-status`) e la
richiesta. Reset dei limiti, uso per prodotto e percentuale di grok.com si leggono già (campi da CodexBar); restano
da registrare il limite settimanale di **Grok Bot** e `GetRateLimits`: senza una registrazione UsageAI non li legge.

### Codex: pagina Analytics (mod. 45)

Per la schermata «Codex: dove consumi» (consumo per superficie: CLI, Desktop, VS Code, GitHub Code Review) serve
una risposta vera della pagina Analytics di Codex: i nomi dei campi non sono documentati da nessuna fonte che si
possa leggere.

1. Nel profilo separato di Proxelar (passo 2) accedi a chatgpt.com, apri
   `https://chatgpt.com/codex/cloud/settings/analytics#usage` (o Impostazioni di Codex → Analytics) e scorri fino al
   grafico «Usage breakdown»: così si caricano tutti i grafici.
2. Chiudi Proxelar con `Ctrl+C` e pulisci il `.har` con `tools/sanifica_registrazione.py` (passo 3): lo script
   riconosce già `wham/analytics/daily-token-usage-breakdown` e `wham/analytics/daily-workspace-usage-counts` e li
   salva in `fixtures/codex/registrate/` come `…-analytics-token-breakdown.json` e `…-analytics-usage-counts.json`.
3. Controlla i due file (`python tools\controlla_fixture.py`), cancella il `.har` e mandami i due file.
   Queste risposte possono avere una riga per ogni persona del workspace: la pulizia sostituisce nomi, nomi
   visibili (`display_name`, `user_display_name`) ed email con segnaposto («persona-1»), ma **controlla i nomi a
   mano** prima di mandarli (un nome può stare anche in un campo con un altro nome).

Cosa ci aspettiamo (dal codice di CodexBar): il grafico «Usage breakdown» degli ultimi 30 giorni diviso per
**superficie** (CLI, Desktop, VS Code, GitHub Code Review), non per modello. Se le due risposte contengono per ogni
giorno un oggetto con questi nomi e dei numeri, la schermata «Codex: dove consumi» si farà per superficie, su Android
e su Windows, senza WebView.

L'app non chiama ancora questi indirizzi: li leggerà una volta al giorno solo quando ci sarà una registrazione vera.

## 4. Controllo prima del commit

```
python tools\controlla_fixture.py
```

Lo stesso controllo gira nei test di Windows (`windows/tests/test_integrazioni.py`) a ogni push: se una fixture
contiene un JWT, una chiave (`sk-…`, `ghp_…`, `xai-…`), un cookie di sessione, un header `Bearer` o un'email
che non sia `@example.com`, la build fallisce.

I test leggono da soli ogni fixture in `fixtures/codex|kimi|grok/registrate/` con il parser del servizio.
Per gli altri servizi, il test del nuovo parser va scritto insieme al parser (modifiche del Piano collegate:
UsageAI 34, 50, 52, 53, 56, 65).

## 5. Antigravity: una prova da fare (mod. 19, rinviata)

UsageAI non legge ancora Antigravity: il server locale dell'app (dalla versione 1.2.2 di `agy`) rifiuta le
richieste senza un token CSRF che non è esposto, e `agy -p` può aprire il browser se l'accesso è scaduto e
avviare server MCP che restano accesi. Per valutare un lettore solo per Windows, avviato a mano (pulsante «Leggi
ora»), con le quote per modello, serve l'uscita vera di un comando.

Se usi Antigravity, esegui **una volta** in un terminale, con l'accesso già fatto:

```
agy -p /usage --output-format json
```

e mandami l'uscita **dopo aver tolto email e nome dell'account** (le quote, i nomi dei modelli e gli orari di
reset vanno bene). Dalle fonti di CodexBar ci si aspettano campi come `buckets[].remainingFraction` e
`resetTime`: con un'uscita vera si confermano prima di scrivere il lettore.
