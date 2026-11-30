import sys

if __name__ == "__main__":
    if "--statusline" in sys.argv[1:]:          # mod. 9: comando della barra di stato di Claude Code
        from usageai.statusline import main as statusline_main
        sys.exit(statusline_main())
    from usageai.app import run
    run()
