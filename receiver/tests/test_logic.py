import sys, types, json
import os; sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import protocol, autostart, resources

assert json.loads(protocol.build_command("switch_camera")) == {"cmd": "switch_camera"}
assert json.loads(protocol.build_command("set_resolution", "1080p")) == {"cmd": "set_resolution", "value": "1080p"}
for bad in (("nope", None), ("set_resolution", "4k"), ("set_resolution", None)):
    try: protocol.build_command(*bad); raise SystemExit("should fail %r" % (bad,))
    except ValueError: pass
good = json.dumps({"type":"status","activeCamera":"rear","flashOn":True,"flashAvailable":True,"audioMuted":False,"resolution":"720p","fps":30,"batteryLevel":87,"charging":False,"latencyMs":12,"bitrateKbps":3400})
s = protocol.parse_status(good); assert s["activeCamera"]=="rear" and s["flashOn"] and s["batteryLevel"]==87 and s["latencyMs"]==12, s
assert protocol.parse_status("nope") is None
assert protocol.parse_status(json.dumps({"type":"other"})) is None
assert protocol.parse_status("x"*3000) is None
s = protocol.parse_status(json.dumps({"type":"status","activeCamera":"evil","batteryLevel":9999,"flashOn":"yes","resolution":"8k"}))
assert s["activeCamera"] is None and s["batteryLevel"]==100 and s["flashOn"] is False and s["resolution"] is None, s
assert protocol.parse_status(json.dumps({"type":"status","batteryLevel":True}))["batteryLevel"] == -1

assert autostart.launch_command(True, r"C:\A B\SecureCamReceiver.exe") == '"C:\\A B\\SecureCamReceiver.exe" --minimized'
assert autostart.launch_command(False, "/usr/bin/python3", "/x/main.py") == '"/usr/bin/python3" "/x/main.py" --minimized'
if autostart.winreg is None:  # Linux/macOS: feature degrades gracefully
    assert autostart.is_enabled() is False and autostart.set_enabled(True) is False
real_winreg = autostart.winreg

# fake winreg to exercise the registry path
store = {}
fake = types.SimpleNamespace(HKEY_CURRENT_USER=1, KEY_READ=1, KEY_SET_VALUE=2, REG_SZ=1)
class K:
    def __enter__(s): return s
    def __exit__(s,*a): return False
def OpenKey(root, path, res, acc):
    assert root == 1 and path == autostart.RUN_KEY
    return K()
fake.OpenKey = OpenKey
fake.CreateKeyEx = lambda root, path, res, acc: (_ for _ in ()).throw(AssertionError) if path != autostart.RUN_KEY else K()
def QueryValueEx(k, name):
    if name not in store: raise FileNotFoundError
    return store[name], 1
fake.QueryValueEx = QueryValueEx
fake.SetValueEx = lambda k, name, r, t, v: store.__setitem__(name, v)
def DeleteValue(k, name):
    if name not in store: raise FileNotFoundError
    del store[name]
fake.DeleteValue = DeleteValue
autostart.winreg = fake
assert not autostart.is_enabled()
assert autostart.set_enabled(True) and autostart.is_enabled()
assert store["SecureCamReceiver"].endswith("--minimized"), store
assert autostart.set_enabled(False) and not autostart.is_enabled()
assert autostart.set_enabled(False)  # idempotent
autostart.winreg = real_winreg
print("missing assets:", resources.missing_assets())
print("ALL LOGIC TESTS PASSED")
