import os
import tempfile

# Keep tests away from the real ~/.squigmatch cache/config.
os.environ.setdefault("SQUIGMATCH_HOME", tempfile.mkdtemp(prefix="squigmatch-test-"))

# No test's MainWindow looks for real USB devices at start-up (a device plugged in here would change the Fit EQ card).
import os as _os
_os.environ.setdefault("SQUIGMATCH_NO_DEVICE_SCAN", "1")
