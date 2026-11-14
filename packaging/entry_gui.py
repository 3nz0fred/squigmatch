"""PyInstaller entry point for SquigMatch.exe (windowed: always opens the app)."""
import sys

from squigmatch.ui.app import main

if __name__ == "__main__":
    sys.exit(main())
