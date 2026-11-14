"""PyInstaller entry point for squigmatch-cli.exe (console: runs the command line; `gui` opens the app)."""
import sys

if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "gui":
        from squigmatch.ui.app import main as gui_main
        sys.exit(gui_main())
    from squigmatch.cli import main
    sys.exit(main(sys.argv[1:] or ["--help"]))
