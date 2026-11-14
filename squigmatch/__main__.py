"""`python -m squigmatch` opens the GUI; `python -m squigmatch <command> ...` runs the CLI."""
import sys


def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] not in ("gui", "--self-test"):  # --self-test: see ui/app.py
        from .cli import main as cli_main
        return cli_main(sys.argv[1:])
    from .ui.app import main as gui_main
    return gui_main()


if __name__ == "__main__":
    sys.exit(main())
