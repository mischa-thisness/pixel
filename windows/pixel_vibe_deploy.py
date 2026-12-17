#!/usr/bin/env python3
"""Compatibility shim delegating to ../scripts/pixel_vibe_deploy.py."""
from __future__ import annotations

import runpy
from pathlib import Path

TARGET = Path(__file__).resolve().parent.parent / "scripts" / "pixel_vibe_deploy.py"
if __name__ == "__main__":
    runpy.run_path(str(TARGET), run_name="__main__")
