"""The functions that Promptfoo calls for the suite of `line_sets.py`.

Promptfoo runs a Python file without its name in `sys.modules`, and a dataclass needs that name. Thus this file defines none.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from line_sets import call_control as control
from line_sets import call_session as session
from line_sets import generate_tests, get_assert

__all__ = ["control", "generate_tests", "get_assert", "session"]
