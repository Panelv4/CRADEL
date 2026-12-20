"""Real-device evaluation harness for CRADEL (PR #46).

Measures whether CRADEL's intelligence can actually operate an Android device:
task -> capture -> model -> contract validation -> policy -> execute -> capture ->
INDEPENDENT verification -> trace. Unverified results are never counted as success.

Platform layer is isolated (adb.py) so a Windows executor can be added later
without redesigning the system.
"""
DEVICE_VERSION = "1.0.0"
