"""Standalone console entry. Keep the legacy CLI and its gui command separate."""
import sys

from squigmatch.cli import main

if __name__ == "__main__":
    sys.exit(main(sys.argv[1:] or ["--help"]))
