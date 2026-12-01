"""Registro dei servizi. Per aggiungerne uno: un modulo con parse() e una classe Provider."""
from .base import ApiError, AuthError, Provider
from .claude import ClaudeProvider
from .codex import CodexProvider
from .copilot import CopilotProvider
from .cursor import CursorProvider
from .amp import AmpProvider
from .opencode import OpenCodeProvider
from .windsurf import WindsurfProvider
from .deepseek import DeepSeekProvider
from .gemini import GeminiProvider
from .gemini_cli import GeminiCliProvider   # mod. 10
from .antigravity import AntigravityProvider   # mod. 19 (solo Windows)
from .grok import GrokProvider
from .kimi import KimiProvider
from .mistral import MistralProvider
from .openrouter import OpenRouterProvider
from .perplexity import PerplexityProvider
from .saldi_api import DeepInfraProvider, FalProvider, MoonshotProvider, XaiProvider   # mod. 47
from .zai import ZaiProvider

PROVIDERS: list[Provider] = [
    ClaudeProvider(),
    CodexProvider(),
    GeminiProvider(),
    GeminiCliProvider(),   # mod. 10 (solo Windows)
    AntigravityProvider(),   # mod. 19 (solo Windows)
    CursorProvider(),
    CopilotProvider(),
    OpenCodeProvider(),
    AmpProvider(),
    WindsurfProvider(),
    PerplexityProvider(),
    GrokProvider(),
    MistralProvider(),
    OpenRouterProvider(),
    KimiProvider(),
    ZaiProvider(),
    DeepSeekProvider(),
    MoonshotProvider(),   # mod. 47
    XaiProvider(),
    DeepInfraProvider(),
    FalProvider(),
]
BY_ID = {p.id: p for p in PROVIDERS}

__all__ = ["PROVIDERS", "BY_ID", "Provider", "AuthError", "ApiError"]
