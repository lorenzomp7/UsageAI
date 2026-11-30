"""Exe piccolo solo per la barra di stato di Claude Code (mod. 9): usageai-barra.exe.

Niente interfaccia, pystray, PIL o curl_cffi: parte in pochi decimi di secondo, perché Claude Code lo
lancia a ogni messaggio e annulla la barra se ne arriva un altro mentre gira ancora.
"""
import sys

from usageai.statusline import main

if __name__ == "__main__":
    sys.exit(main())
