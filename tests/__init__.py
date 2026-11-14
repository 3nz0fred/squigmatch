import os
import tempfile

# Keep tests away from the real ~/.squigmatch cache/config.
os.environ.setdefault("SQUIGMATCH_HOME", tempfile.mkdtemp(prefix="squigmatch-test-"))
