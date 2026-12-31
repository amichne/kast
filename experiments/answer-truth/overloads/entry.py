"""The functions that Promptfoo calls for the suite of `overloads.py`.

Promptfoo runs a Python file without its name in `sys.modules`, and a dataclass needs that name. Thus this file defines none.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from overloads import call_control as control
from overloads import call_session as session
from overloads import generate_tests, get_assert

__all__ = ["control", "generate_tests", "get_assert", "session"]
