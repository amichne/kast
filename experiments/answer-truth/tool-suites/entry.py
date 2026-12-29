"""The functions that Promptfoo calls for the tool suites.

Promptfoo runs a Python file without its name in `sys.modules`, and a dataclass needs that name. Thus this file defines none.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from tool_suites import call_control as control
from tool_suites import generate_tests, get_assert
from tool_suites_agent import call_session as session

__all__ = ["control", "generate_tests", "get_assert", "session"]
