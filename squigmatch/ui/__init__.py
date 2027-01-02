"""Legacy Qt user interface."""
import os as _os

# Select the binding before any UI module imports pyqtgraph.
_os.environ.setdefault("PYQTGRAPH_QT_LIB", "PyQt6")
