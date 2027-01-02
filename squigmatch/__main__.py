"""`python -m squigmatch` opens the GUI; `python -m squigmatch <command> ...` runs the CLI."""
import sys


def wants_gui() -> bool:
    return len(sys.argv) == 1 or sys.argv[1] in ("gui", "--self-test")


def main() -> int:
    if not wants_gui():
        from .cli import main as cli_main
        return cli_main(sys.argv[1:])
    from .ui.app import main as gui_main
    return gui_main()


if __name__ == "__main__":
    sys.exit(main())
