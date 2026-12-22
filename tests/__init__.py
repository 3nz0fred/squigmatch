import os
import tempfile

# Keep tests away from the real ~/.squigmatch cache/config.
os.environ.setdefault("SQUIGMATCH_HOME", tempfile.mkdtemp(prefix="squigmatch-test-"))

# No test looks for, or reads, a device plugged into this PC.
os.environ.setdefault("SQUIGMATCH_NO_DEVICE_SCAN", "1")
