import sys
from pathlib import Path

if not __package__:  # started as a folder, the way PocketDev installs it
    sys.path[0] = str(Path(__file__).resolve().parent.parent)

from nightshift.cli import main

sys.exit(main())
