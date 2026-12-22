"""Open the AIW Plane desktop."""

from pathlib import Path
import sys


if __name__ == "__main__":
    directory = Path(__file__).resolve().parent
    installed = (directory / "aiwde.py").is_file()
    root = directory if installed else directory.parent
    sys.path.insert(0, str(root / ("plane-runtime" if installed else "src/main/python")))
    from platform_adapters.desktop_launcher import main

    sys.exit(main(directory=root))
