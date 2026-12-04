"""Sessioni HTTP separate per servizio e per account (rev. 6, S1).

Con una sola sessione curl_cffi i cookie ricevuti da un servizio (es. chatgpt.com che rinnova
`__Secure-next-auth.session-token`) finivano in un archivio comune e partivano prima del Cookie scritto a mano:
«Codex · Lavoro» mostrava i numeri del principale, e un cookie reincollato restava coperto da quello vecchio fino
al riavvio. Ora ogni servizio e ogni account («codex», «codex:@2») ha la sua sessione, e il suo archivio si svuota
all'inizio di ogni lettura: i cookie messi da una risposta valgono solo dentro la stessa lettura.
"""
from __future__ import annotations

import threading


class SessioniPerServizio:
    """Una sessione HTTP per servizio e per account («codex», «codex:@2»), con i cookie svuotati a ogni lettura."""

    def __init__(self, fabbrica):
        self._fabbrica = fabbrica   # fabbrica() → nuova sessione curl_cffi
        self._sessioni: dict[str, object] = {}
        self._lock = threading.Lock()

    def per(self, pid: str):
        """La sessione di pid (creata la prima volta), con l'archivio dei cookie vuoto."""
        with self._lock:
            s = self._sessioni.get(pid)
            if s is None:
                s = self._sessioni[pid] = self._fabbrica()
        try:
            s.cookies.clear()
        except Exception:   # un archivio strano non deve fermare la lettura
            pass
        return s


def per_servizio(http, pid: str):
    """La sessione per pid se http è SessioniPerServizio; altrimenti http com'è (test e client finti)."""
    if isinstance(http, SessioniPerServizio):
        return http.per(pid)
    return http
